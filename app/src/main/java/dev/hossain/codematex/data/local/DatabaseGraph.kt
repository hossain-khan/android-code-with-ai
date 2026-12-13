package dev.hossain.codematex.data.local

import android.content.Context
import androidx.room.Room
import dev.hossain.codematex.BuildConfig
import dev.hossain.codematex.di.ApplicationContext
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

/**
 * Build-type-specific policy for Room migrations. Release builds must never silently destroy user
 * data, while debug builds may opt into destructive fallback to speed up active schema iteration.
 */
interface DatabaseMigrationPolicy {
    /**
     * When `true`, enables Room destructive fallback if no migration matches; `false` in production.
     */
    val allowDestructiveMigration: Boolean
}

@ContributesTo(AppScope::class)
@BindingContainer
object DatabaseGraph {
    @Provides
    @SingleIn(AppScope::class)
    fun provideMigrationPolicy(): DatabaseMigrationPolicy =
        object : DatabaseMigrationPolicy {
            override val allowDestructiveMigration: Boolean = BuildConfig.DEBUG
        }

    @Provides
    @SingleIn(AppScope::class)
    fun provideDatabase(
        @ApplicationContext context: Context,
        policy: DatabaseMigrationPolicy,
    ): SessionDatabase {
        val builder =
            Room
                .databaseBuilder(context, SessionDatabase::class.java, "sessions.db")
                .addMigrations(
                    SessionDatabase.MIGRATION_1_2,
                    SessionDatabase.MIGRATION_2_3,
                    SessionDatabase.MIGRATION_3_4,
                    SessionDatabase.MIGRATION_4_5,
                )
        if (policy.allowDestructiveMigration) {
            // Debug-only safety net: recreate the database when there is no matching migration.
            builder.fallbackToDestructiveMigration(true)
        }
        return builder.build()
    }

    @Provides
    fun provideSessionDao(db: SessionDatabase): SessionDao = db.sessionDao()

    /** Provides the DAO used to persist Guided Lessons progress. */
    @Provides
    fun provideLessonProgressDao(db: SessionDatabase): LessonProgressDao = db.lessonProgressDao()
}
