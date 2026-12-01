package com.pup.seenior.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pup.seenior.database.dao.AlertDao
import com.pup.seenior.database.dao.BaselineDao
import com.pup.seenior.database.dao.BaselineHistoryDao
import com.pup.seenior.database.dao.ContactDao
import com.pup.seenior.database.dao.DailyAggregateDao
import com.pup.seenior.database.dao.FalsePositiveDao
import com.pup.seenior.database.dao.MlModelMetadataDao
import com.pup.seenior.database.dao.PendingAlertDao
import com.pup.seenior.database.dao.SeniorDao
import com.pup.seenior.database.dao.SeniorOnboardingDao
import com.pup.seenior.database.dao.SensorDataDao
import com.pup.seenior.database.entities.Alert
import com.pup.seenior.database.entities.Baseline
import com.pup.seenior.database.entities.BaselineHistory
import com.pup.seenior.database.entities.Contact
import com.pup.seenior.database.entities.DailyAggregate
import com.pup.seenior.database.entities.FalsePositive
import com.pup.seenior.database.entities.MlModelMetadata
import com.pup.seenior.database.entities.PendingAlert
import com.pup.seenior.database.entities.Senior
import com.pup.seenior.database.entities.SeniorOnboarding
import com.pup.seenior.database.entities.SensorData

@Database(
    entities = [
        Senior::class,
        Contact::class,
        SensorData::class,
        DailyAggregate::class,
        Baseline::class,
        Alert::class,
        PendingAlert::class,
        FalsePositive::class,
        MlModelMetadata::class,
        SeniorOnboarding::class,
        BaselineHistory::class
    ],
    version = 18,
    exportSchema = true
)
abstract class SeniorAppDatabase : RoomDatabase() {

    abstract fun seniorDao(): SeniorDao
    abstract fun contactDao(): ContactDao
    abstract fun sensorDataDao(): SensorDataDao
    abstract fun dailyAggregateDao(): DailyAggregateDao
    abstract fun baselineDao(): BaselineDao
    abstract fun baselineHistoryDao(): BaselineHistoryDao
    abstract fun alertDao(): AlertDao
    abstract fun pendingAlertDao(): PendingAlertDao
    abstract fun falsePositiveDao(): FalsePositiveDao
    abstract fun mlModelMetadataDao(): MlModelMetadataDao
    abstract fun seniorOnboardingDao(): SeniorOnboardingDao

    companion object {
        @Volatile
        private var INSTANCE: SeniorAppDatabase? = null

        /** Adds the cloud_sync_id column (real migration, so existing onboarded-senior data survives). */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Seniors ADD COLUMN cloud_sync_id TEXT")
            }
        }

        /**
         * Adds the relationship label to Contacts, so a cached family contact shows like the SOS
         * screen does ("Agatha A. / Daughter"). Adds a column rather than recreating the table,
         * so the migration can't lose data.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Contacts ADD COLUMN relationship_label TEXT")
            }
        }

        /**
         * Records how many raw readings each `Daily_Aggregates` row was built from. Raw
         * `Sensor_Data` is purged the night it is rolled up, so the count can only be taken then.
         *
         * Nullable and not backfilled: existing rows keep `null` for "unknown", since 0 or 52
         * would be a fabrication. See [com.pup.seenior.database.entities.DailyAggregate.sampleCount].
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Daily_Aggregates ADD COLUMN sample_count INTEGER")
            }
        }

        /**
         * Adds the fall-gate evidence to Alerts. Nullable and not backfilled: earlier falls
         * keep `null` for "not recorded".
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN fall_evidence TEXT")
            }
        }

        /**
         * Adds the fall tolerance note to Alerts. Nullable and not backfilled: earlier falls keep
         * `null` for "not recorded".
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN fall_tolerance TEXT")
            }
        }

        /**
         * 6 -> 7: the pook the senior lives in, a label for the barangay dashboard. Both
         * columns are null for "not chosen", which is also what every existing row gets.
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Seniors ADD COLUMN pook_id INTEGER")
                db.execSQL("ALTER TABLE Seniors ADD COLUMN pook_name TEXT")
            }
        }

        /**
         * 7 -> 8: the situation a fall was judged in (movement before the drop, night block).
         * Nullable and not backfilled: earlier falls keep `null` for "not recorded".
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN fall_context TEXT")
            }
        }

        /**
         * 8 -> 9: the per-reading movement series behind a fall's pre_dev. Nullable and not
         * backfilled: earlier falls keep `null` for "not recorded".
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN fall_trace TEXT")
            }
        }

        /**
         * 9 -> 10: a daily copy of the fingerprint, so the app can show how a routine was learned.
         * A new table only, so nothing existing can be lost. The rows are filled by
         * `BaselineHistoryRecorder` (backfill from the stored aggregates, then one copy a day).
         */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `Baseline_History` (
                        `history_id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `senior_id` INTEGER NOT NULL,
                        `date` TEXT NOT NULL,
                        `feature_name` TEXT NOT NULL,
                        `time_block` TEXT NOT NULL,
                        `median_value` REAL NOT NULL,
                        `mad_value` REAL NOT NULL,
                        `sample_count` INTEGER NOT NULL,
                        `is_seed` INTEGER NOT NULL,
                        `is_estimate` INTEGER NOT NULL,
                        FOREIGN KEY(`senior_id`) REFERENCES `Seniors`(`senior_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Baseline_History_senior_id` ON `Baseline_History` (`senior_id`)")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_Baseline_History_senior_id_date_feature_name_time_block` " +
                        "ON `Baseline_History` (`senior_id`, `date`, `feature_name`, `time_block`)"
                )
            }
        }

        /**
         * 10 -> 11: when the senior was first and last active inside each block, for the family
         * card's "usually first active about ..." line. Two nullable columns, not backfilled: the
         * raw readings behind earlier rows are already purged, so older rows keep `null` for
         * "not recorded".
         */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Daily_Aggregates ADD COLUMN first_active_minute INTEGER")
                db.execSQL("ALTER TABLE Daily_Aggregates ADD COLUMN last_active_minute INTEGER")
            }
        }

        /**
         * 11 -> 12: what the senior said happened after "I'm safe" (a fixed code). Nullable and
         * not backfilled: earlier alerts keep `null` for "not asked".
         */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN outcome_reason TEXT")
            }
        }

        /** 12 -> 13: the reason the senior typed after choosing "Others". Nullable, not backfilled. */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN outcome_detail TEXT")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN reading_value REAL")
                db.execSQL("ALTER TABLE Alerts ADD COLUMN usual_value REAL")
                db.execSQL("ALTER TABLE Alerts ADD COLUMN usual_spread REAL")
            }
        }

        /** 14 -> 15: stillness and screen-idle seconds at alert time, for "Last moved" / "Last used the phone". */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN still_seconds INTEGER")
                db.execSQL("ALTER TABLE Alerts ADD COLUMN idle_seconds INTEGER")
            }
        }

        /** 15 -> 16: the Isolation Forest's score and six figures on an `ml_flag` alert. Nullable; old flags are filled in later by the sync. */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN ml_evidence TEXT")
            }
        }

        /** 16 -> 17: the Layer 1 gate in force when a routine alert was raised. Nullable, not backfilled. */
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Alerts ADD COLUMN gate_value REAL")
            }
        }

        /** 17 -> 18: the Isolation Forest's six features, kept with its score so they can sync (cloud 0034). */
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Daily_Aggregates ADD COLUMN isolation_forest_features TEXT")
            }
        }

        fun getInstance(context: Context): SeniorAppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    SeniorAppDatabase::class.java,
                    "senior_app.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18)
                    .build().also { INSTANCE = it }
            }
        }
    }
}
