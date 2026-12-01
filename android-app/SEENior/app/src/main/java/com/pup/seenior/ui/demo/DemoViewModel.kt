package com.pup.seenior.ui.demo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pup.seenior.alerts.AlertResponder
import com.pup.seenior.database.SeniorAppDatabase
import com.pup.seenior.detection.AnomalySimulator
import com.pup.seenior.detection.FallSimulator
import com.pup.seenior.detection.IsolationForestDetector
import com.pup.seenior.detection.ScenarioCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Backs the Demo tab. Every button goes through the real detector for its layer (see
 * [AnomalySimulator], [FallSimulator]), so what it raises is what the live sensor stream would
 * raise from the same readings. The alerts are real rows and run the real escalation chain,
 * including the cloud sync and the family / barangay notifications.
 */
class DemoViewModel(application: Application) : AndroidViewModel(application) {

    private val db = SeniorAppDatabase.getInstance(application)

    var message by mutableStateOf<String?>(null)
        private set

    var running by mutableStateOf(false)
        private set

    fun simulateInactivity() = simulateSignal(AnomalySimulator.Signal.INACTIVITY)

    fun simulateScreenIdle() = simulateSignal(AnomalySimulator.Signal.SCREEN_IDLE)

    fun simulateLowMovement() = simulateSignal(AnomalySimulator.Signal.LOW_MOVEMENT)

    /** Both stillness and the untouched phone in one reading: should give ONE alert. */
    fun simulateQuietSpell() = launchDemo {
        when (val r = AnomalySimulator.simulateQuietSpell(db)) {
            is AnomalySimulator.QuietSpellResult.Done -> {
                r.created.forEach { AlertResponder.onAlertCreated(getApplication(), db, it) }
                val open = r.open
                val joined = open?.let { Regex("\"signal_joined\"").findAll(it.escalationSteps).count() } ?: 0
                when {
                    open == null -> "Both signals crossed, but Layer 3 judged them normal for this hour. Logged, nobody notified."
                    r.created.isEmpty() -> "A routine alert was already open (${open.triggerType}). Both signals joined it: still ONE alert, no new prompt. Joined steps: $joined."
                    else -> "Both signals crossed in one reading. Alerts created: ${r.created.size} (${r.created.joinToString { it.triggerType }}). " +
                        "Open alert: ${open.triggerType}, joined steps: $joined."
                }
            }
            AnomalySimulator.QuietSpellResult.NoBaseline -> "No baseline for this time block yet, so there is nothing to compare against."
            AnomalySimulator.QuietSpellResult.NoSenior -> "No senior profile found on this phone."
            AnomalySimulator.QuietSpellResult.SuppressedByNap -> "Inside the declared nap window, so detection is suppressed."
        }
    }

    private fun simulateSignal(signal: AnomalySimulator.Signal) = launchDemo {
        when (val result = AnomalySimulator.simulate(db, signal)) {
            is AnomalySimulator.Result.Triggered -> {
                result.alert?.let { AlertResponder.onAlertCreated(getApplication(), db, it) }
                "Detector flagged an anomaly (z = %.1f).".format(result.zScore)
            }
            AnomalySimulator.Result.AlreadyActive -> "An alert of this type is already open. Answer it first."
            AnomalySimulator.Result.NoBaseline ->
                "No baseline for this time block yet, so there is nothing to compare against."
            AnomalySimulator.Result.NoSenior -> "No senior profile found on this phone."
            is AnomalySimulator.Result.LoggedOnly ->
                "Deviation found (z = %.1f), judged normal for this hour. Logged, nobody notified."
                    .format(result.zScore)
            AnomalySimulator.Result.SuppressedByNap ->
                "Inside the declared nap window, so detection is suppressed."
        }
    }

    fun simulateFall() = launchDemo {
        when (FallSimulator.simulate(getApplication(), db)) {
            is FallSimulator.Result.Raised -> "Fall signature confirmed: free fall, impact, then no movement."
            FallSimulator.Result.NotConfirmed -> "The detector did not confirm a fall from that motion."
            FallSimulator.Result.AlreadyActive -> "A fall alert is already open. Answer it first."
            FallSimulator.Result.NoSenior -> "No senior profile found on this phone."
        }
    }

    fun simulateSos() = launchDemo {
        if (AlertResponder.raise(getApplication(), db, "sos", "high") != null) {
            "SOS raised."
        } else {
            "An SOS is already open. Answer it first."
        }
    }

    /**
     * Fabricates nothing: the real [IsolationForestDetector] over the real `Daily_Aggregates`
     * already on this phone, the same call the nightly worker makes. So it only raises when the
     * stored days really contain an unusual one.
     */
    fun runIsolationForest() = launchDemo {
        val senior = db.seniorDao().getOnboardedSenior()
        val onboarding = senior?.let { db.seniorOnboardingDao().getBySeniorId(it.seniorId) }
        if (senior == null || onboarding == null) return@launchDemo "No senior profile on this phone."

        when (val outcome = IsolationForestDetector.run(
            senior.seniorId,
            onboarding,
            db.dailyAggregateDao(),
            db.baselineDao(),
            db.alertDao(),
            db.mlModelMetadataDao()
        )) {
            is IsolationForestDetector.Outcome.Raised -> {
                AlertResponder.onAlertCreated(getApplication(), db, outcome.alert)
                "Layer 2 flagged %s (score %.3f). Alert raised.".format(outcome.alert.timeBlock, outcome.score)
            }
            is IsolationForestDetector.Outcome.Logged ->
                "Flagged (score %.3f), judged quiet for this hour. Logged, nobody notified.".format(outcome.score)
            is IsolationForestDetector.Outcome.NothingFlagged ->
                "Scored ${outcome.scored} block-day(s); none crossed ${IsolationForestDetector.THRESHOLD}."
            is IsolationForestDetector.Outcome.NotEnoughData ->
                "Only ${outcome.usableRows} usable block-days. Needs ${IsolationForestDetector.MIN_TRAINING_ROWS}."
            IsolationForestDetector.Outcome.SuppressedByNap -> "Inside the declared nap window. Suppressed."
            IsolationForestDetector.Outcome.AlreadyActive -> "An ml_flag alert is already open."
        }
    }

    // ---- Scenario check: one row of the panel's scenario table against this phone's baseline ----

    var scenarioInput by mutableStateOf(ScenarioCheck.Input(minuteOfDay = 15 * 60, stillMinutes = 60, screenLastOnMinutesAgo = 60))
        private set

    var scenarioOutcome by mutableStateOf<ScenarioCheck.Outcome?>(null)
        private set

    private var scenarioJob: Job? = null

    /** Updates the scenario and re-checks it. Writes nothing. */
    fun setScenario(input: ScenarioCheck.Input) {
        scenarioInput = input.copy(
            minuteOfDay = ((input.minuteOfDay % 1440) + 1440) % 1440,
            stillMinutes = input.stillMinutes.coerceIn(0, 24 * 60),
            screenLastOnMinutesAgo = input.screenLastOnMinutesAgo.coerceIn(0, 24 * 60)
        )
        checkScenario()
    }

    fun checkScenario() {
        scenarioJob?.cancel()
        val input = scenarioInput
        scenarioJob = viewModelScope.launch {
            val outcome = withContext(Dispatchers.Default) { ScenarioCheck.check(db, input) }
            if (input == scenarioInput) scenarioOutcome = outcome
        }
    }

    /** Sends the scenario's reading through the live detector, which writes and escalates as usual. */
    fun raiseScenario() = launchDemo {
        val findings = ScenarioCheck.raise(db, scenarioInput) ?: return@launchDemo "No senior profile found on this phone."
        findings.created.forEach { AlertResponder.onAlertCreated(getApplication(), db, it) }
        checkScenario()
        when {
            findings.created.isNotEmpty() ->
                "Raised: " + findings.created.joinToString { "${it.triggerType} (${it.riskLevel}, z = %.2f)".format(it.deviationScore ?: 0.0) }
            findings.upgraded.isNotEmpty() -> "An open alert of this type was upgraded to a higher risk."
            else -> "Nothing raised. Anything past 2.5 was written as a logged note; see the working above."
        }
    }

    /** One button at a time, so a double tap can't race two injections into the same dedup check. */
    private fun launchDemo(block: suspend () -> String) {
        if (running) return
        running = true
        message = null
        viewModelScope.launch {
            message = try {
                block()
            } finally {
                running = false
            }
        }
    }
}
