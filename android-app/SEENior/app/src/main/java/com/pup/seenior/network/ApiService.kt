package com.pup.seenior.network

import com.pup.seenior.network.dto.AccountDeletionRequest
import com.pup.seenior.network.dto.AlertDispatchRequest
import com.pup.seenior.network.dto.AlertDto
import com.pup.seenior.network.dto.CancelAlertRequest
import com.pup.seenior.network.dto.ClosedAlertDto
import com.pup.seenior.network.dto.ChangePasswordRequest
import com.pup.seenior.network.dto.HeartbeatRequest
import com.pup.seenior.network.dto.ContactDto
import com.pup.seenior.network.dto.CreateAlertRequest
import com.pup.seenior.network.dto.CreateSeniorRequest
import com.pup.seenior.network.dto.DeviceKeyDto
import com.pup.seenior.network.dto.DeviceDto
import com.pup.seenior.network.dto.FamilyContactDto
import com.pup.seenior.network.dto.FirebaseSignInRequest
import com.pup.seenior.network.dto.GoogleSignInRequest
import com.pup.seenior.network.dto.InviteCodeDto
import com.pup.seenior.network.dto.LanguagePreferenceRequest
import com.pup.seenior.network.dto.PairRequest
import com.pup.seenior.network.dto.PairResponseDto
import com.pup.seenior.network.dto.OutcomeRecordDto
import com.pup.seenior.network.dto.RecordOutcomeRequest
import com.pup.seenior.network.dto.RegisterDeviceRequest
import com.pup.seenior.network.dto.RegisterRequest
import com.pup.seenior.network.dto.RoutineDto
import com.pup.seenior.network.dto.RoutineHistoryDto
import com.pup.seenior.network.dto.RoutineHistorySyncRequest
import com.pup.seenior.network.dto.RoutineSyncRequest
import com.pup.seenior.network.dto.DailyAggregateSyncRequest
import com.pup.seenior.network.dto.IsolationForestSyncRequest
import com.pup.seenior.network.dto.TrainingRunSyncRequest
import com.pup.seenior.network.dto.SamplingOutDto
import com.pup.seenior.network.dto.SamplingSyncRequest
import com.pup.seenior.network.dto.RoutineTimingDto
import com.pup.seenior.network.dto.SeniorDto
import com.pup.seenior.network.dto.PookDto
import com.pup.seenior.network.dto.SetPasswordRequest
import com.pup.seenior.network.dto.TokenDto
import com.pup.seenior.network.dto.UpdateLocationRequest
import com.pup.seenior.network.dto.UpdateMlEvidenceRequest
import com.pup.seenior.network.dto.UpdateRoutineEvidenceRequest
import com.pup.seenior.network.dto.UpdateOutcomeRequest
import com.pup.seenior.network.dto.UpdateProfileRequest
import com.pup.seenior.network.dto.UpdateSeniorRequest
import com.pup.seenior.network.dto.UpdateSeverityRequest
import com.pup.seenior.network.dto.UserDto
import com.pup.seenior.network.dto.VerifyCodeRequest
import com.pup.seenior.network.dto.VerifyCodeResponse
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface ApiService {

    // ---- Senior side (no login; the phone proves itself with its device key) ----

    // Who to call, and the hall's duty hours, for when the barangay hall is closed. Public.
    @GET("config/after-hours")
    suspend fun afterHours(): com.pup.seenior.afterhours.AfterHoursConfig

    // The pooks a senior can choose from in a barangay. Public reference data.
    @GET("seniors/pooks")
    suspend fun pooks(@Query("barangay") barangay: String): List<PookDto>

    @POST("seniors")
    suspend fun createSenior(@Body body: CreateSeniorRequest): SeniorDto

    // Issues a device key to a phone that registered before keys existed. Works once; 409 after.
    @POST("seniors/{syncId}/device-key")
    suspend fun claimDeviceKey(@Path("syncId") syncId: String): DeviceKeyDto

    @PATCH("seniors/{syncId}")
    suspend fun updateSenior(
        @Path("syncId") syncId: String,
        @Body body: UpdateSeniorRequest
    ): SeniorDto

    // Which of the senior's recent alerts a family contact or the barangay has closed; the
    // phone has no other way to learn that.
    @GET("seniors/{syncId}/closed-alerts")
    suspend fun getClosedAlerts(@Path("syncId") syncId: String): List<ClosedAlertDto>

    @PATCH("alerts/{syncId}/cancel")
    suspend fun cancelAlert(
        @Path("syncId") syncId: String,
        @Body body: CancelAlertRequest
    ): AlertDto

    // The answer for an alert the senior closed inside the window, which never reached `alerts`.
    // Idempotent per alert (the phone's own id), so a retry cannot double-count.
    @POST("alerts/outcomes")
    suspend fun recordAlertOutcome(@Body body: RecordOutcomeRequest): OutcomeRecordDto

    // The senior's "what happened" answer after "I'm safe". A fixed code; set once on the server,
    // so a retry can't overwrite it with a different one.
    // An ml_flag alert's Isolation Forest evidence, for a flag already in the cloud (as an alert
    // or a cancelled-alert record). Set once on the server, so a retry is harmless.
    @PATCH("alerts/{syncId}/ml-evidence")
    suspend fun updateMlEvidence(
        @Path("syncId") syncId: String,
        @Body body: UpdateMlEvidenceRequest
    )

    // A Layer 1 alert's score, gate and figures, for an alert already in the cloud. Set once.
    @PATCH("alerts/{syncId}/routine-evidence")
    suspend fun updateRoutineEvidence(
        @Path("syncId") syncId: String,
        @Body body: UpdateRoutineEvidenceRequest
    )

    @PATCH("alerts/{syncId}/outcome")
    suspend fun updateAlertOutcome(
        @Path("syncId") syncId: String,
        @Body body: UpdateOutcomeRequest
    ): AlertDto

    // Upgrade-only and idempotent on the server, so a retry can't talk a level back down.
    @PATCH("alerts/{syncId}/severity")
    suspend fun updateAlertSeverity(
        @Path("syncId") syncId: String,
        @Body body: UpdateSeverityRequest
    ): AlertDto

    // Set-once and idempotent on the server. The fix can land after the alert was posted (an
    // SOS posts at the end of a 10 s cancel window while GPS gets 20 s).
    @PATCH("alerts/{syncId}/location")
    suspend fun updateAlertLocation(
        @Path("syncId") syncId: String,
        @Body body: UpdateLocationRequest
    ): AlertDto

    // How many 5-minute readings the phone collected per day (counts only), so the team can
    // show the sampling cycle ran. Upserts per day on the server.
    @PUT("seniors/{syncId}/sampling")
    suspend fun syncSampling(
        @Path("syncId") syncId: String,
        @Body body: SamplingSyncRequest
    ): SamplingOutDto

    // Every scored block-day's Isolation Forest score and its six features, last 30 days.
    // Upserts per day and block on the server.
    @PUT("seniors/{syncId}/isolation-forest")
    suspend fun syncIsolationForest(
        @Path("syncId") syncId: String,
        @Body body: IsolationForestSyncRequest
    ): SamplingOutDto

    // The per-day summaries the fingerprint is learned from (local Daily_Aggregates), last 90
    // days. Upserts per day and block on the server.
    // Each nightly Isolation Forest training run's seed, row count and model version (migration 0036).
    @PUT("seniors/{syncId}/training-runs")
    suspend fun syncTrainingRuns(
        @Path("syncId") syncId: String,
        @Body body: TrainingRunSyncRequest
    ): SamplingOutDto

    @PUT("seniors/{syncId}/daily-aggregates")
    suspend fun syncDailyAggregates(
        @Path("syncId") syncId: String,
        @Body body: DailyAggregateSyncRequest
    ): SamplingOutDto

    @POST("seniors/{syncId}/heartbeat")
    suspend fun sendHeartbeat(
        @Path("syncId") syncId: String,
        @Body body: HeartbeatRequest
    ): SeniorDto

    // The Routine Fingerprint (20 median/MAD rows at most), overwritten in place. Never raw data.
    @PUT("seniors/{syncId}/routine")
    suspend fun syncRoutine(
        @Path("syncId") syncId: String,
        @Body body: RoutineSyncRequest
    ): RoutineDto

    // When each time block starts, and when the phone usually saw the senior first/last active.
    @PUT("seniors/{syncId}/routine/timing")
    suspend fun syncRoutineTiming(
        @Path("syncId") syncId: String,
        @Body body: RoutineTimingDto
    ): RoutineTimingDto

    // The last 30 days of daily fingerprint copies (same median/MAD figures, never raw data).
    @PUT("seniors/{syncId}/routine/history")
    suspend fun syncRoutineHistory(
        @Path("syncId") syncId: String,
        @Body body: RoutineHistorySyncRequest
    ): RoutineHistoryDto

    @POST("seniors/{syncId}/invite")
    suspend fun generateInvite(@Path("syncId") syncId: String): InviteCodeDto

    // Soft-deletes the senior's cloud record and unlinks their contacts. No auth; the sync_id is
    // the credential. The phone wipes its own database separately. Idempotent.
    @POST("seniors/{syncId}/delete")
    suspend fun deleteSenior(
        @Path("syncId") syncId: String,
        @Body body: AccountDeletionRequest
    )

    @GET("seniors/{syncId}/family-contacts")
    suspend fun getFamilyContacts(@Path("syncId") syncId: String): List<FamilyContactDto>

    @DELETE("seniors/{syncId}/family-contacts/{contactId}")
    suspend fun removeFamilyContact(
        @Path("syncId") syncId: String,
        @Path("contactId") contactId: Int
    )

    // No auth: the senior has no account and is identified by sync_id.
    @POST("alerts")
    suspend fun postAlert(@Body body: CreateAlertRequest): AlertDto

    // ---- Family side ----

    @POST("contacts/verify")
    suspend fun verifyCode(@Body body: VerifyCodeRequest): VerifyCodeResponse

    // Requires a logged-in caller; account creation always happens first.
    @POST("contacts/pair")
    suspend fun pairContact(
        @Body body: PairRequest,
        @Header("Authorization") auth: String
    ): PairResponseDto

    @GET("contacts/me")
    suspend fun getMyContacts(@Header("Authorization") auth: String): List<ContactDto>

    @DELETE("contacts/{contactId}")
    suspend fun unlinkContact(
        @Header("Authorization") auth: String,
        @Path("contactId") contactId: Int
    )

    // A paired senior's fingerprint, for the contact's Routine card.
    @GET("seniors/{syncId}/routine")
    suspend fun getRoutine(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): RoutineDto

    // How a paired senior's routine was learned: daily copies of the fingerprint, 30 days at most.
    @GET("seniors/{syncId}/routine/history")
    suspend fun getRoutineHistory(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): RoutineHistoryDto

    // ---- Account / profile (family side) ----

    // The backend expects form-encoded "username"/"password" fields; "username" holds the
    // email for family accounts or the pre-assigned username for barangay responders.
    @FormUrlEncoded
    @POST("auth/login")
    suspend fun login(
        @Field("username") emailOrUsername: String,
        @Field("password") password: String
    ): TokenDto

    @POST("auth/register")
    suspend fun register(@Body body: RegisterRequest): TokenDto

    @POST("auth/google")
    suspend fun googleSignIn(@Body body: GoogleSignInRequest): TokenDto

    @POST("auth/firebase")
    suspend fun firebaseSignIn(@Body body: FirebaseSignInRequest): TokenDto

    @GET("auth/me")
    suspend fun getMe(@Header("Authorization") auth: String): UserDto

    @PATCH("auth/me")
    suspend fun updateProfile(
        @Header("Authorization") auth: String,
        @Body body: UpdateProfileRequest
    ): UserDto

    // Family app's Language toggle. Saves immediately, as on the senior side.
    @PATCH("auth/me/language")
    suspend fun updateLanguage(
        @Header("Authorization") auth: String,
        @Body body: LanguagePreferenceRequest
    ): UserDto

    @POST("auth/change-password")
    suspend fun changePassword(
        @Header("Authorization") auth: String,
        @Body body: ChangePasswordRequest
    )

    // Adds a password to a Google-only account. 400 if it already has one.
    @POST("auth/set-password")
    suspend fun setPassword(
        @Header("Authorization") auth: String,
        @Body body: SetPasswordRequest
    )

    // Soft-deletes the caller's own family account: deactivates it, unlinks every pairing,
    // drops device tokens and frees the email/username.
    @POST("auth/me/delete")
    suspend fun deleteMyAccount(
        @Header("Authorization") auth: String,
        @Body body: AccountDeletionRequest
    )

    // ---- Push registration (family side) ----

    @POST("devices/register")
    suspend fun registerDevice(
        @Body body: RegisterDeviceRequest,
        @Header("Authorization") auth: String
    ): DeviceDto

    @DELETE("devices/{token}")
    suspend fun unregisterDevice(
        @Path("token") token: String,
        @Header("Authorization") auth: String
    )

    @GET("devices")
    suspend fun getMyDevices(@Header("Authorization") auth: String): List<DeviceDto>

    // ---- Alerts (family side) ----

    @GET("alerts")
    suspend fun getAlerts(
        @Query("senior_sync_id") seniorSyncId: String,
        @Header("Authorization") auth: String
    ): List<AlertDto>

    /** Tells the server this phone got the alert push, so it does not also send an SMS. */
    @POST("alerts/{syncId}/received")
    suspend fun confirmAlertPushReceived(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): AlertDto

    /** Family says the alert was raised in error. Closes it as `false_positive`, which the
     *  senior's phone reads as evidence for loosening that block's trigger. */
    @PATCH("alerts/{syncId}/false-positive")
    suspend fun markAlertFalsePositive(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): AlertDto

    @PATCH("alerts/{syncId}/acknowledge")
    suspend fun acknowledgeAlert(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): AlertDto

    @PATCH("alerts/{syncId}/dispatch")
    suspend fun dispatchAlert(
        @Path("syncId") syncId: String,
        @Body body: AlertDispatchRequest,
        @Header("Authorization") auth: String
    ): AlertDto

    @PATCH("alerts/{syncId}/resolve")
    suspend fun resolveAlert(
        @Path("syncId") syncId: String,
        @Header("Authorization") auth: String
    ): AlertDto
}
