package app.stikling.core.today

import app.stikling.core.care.AwaySpan
import app.stikling.core.care.AwayTime
import kotlinx.datetime.LocalDate

/** The plants and cuttings the example family is made of, which are there to look at and not to lose. */
internal object ExampleFamily {
    private val ids = setOf(
        "7db60cf3-d06e-457c-a97c-ff19251aa1a5", "12144010-7f4f-46b1-a1d8-375e6e9f8b84", // the plants
        "dcb06f2f-8458-4ffe-bcb0-98dcecfaa774", "3a2b6072-d59d-48ef-a2b8-9a0509697dd4", // the cuttings
    )

    fun isExample(id: String) = id in ids
}

/** Why Today asks for a backup. */
sealed interface BackupDue {
    /** There has never been one. */
    data object Never : BackupDue

    /** The last one was this many days ago, which is at least [TodayReminders.BACKUP_AFTER_DAYS]. */
    data class DaysAgo(val days: Int) : BackupDue
}

/** The reminders above the sections on Today. */
object TodayReminders {
    /** Nagging once a month is enough. */
    const val BACKUP_AFTER_DAYS = 30

    /**
     * Whether to remind about a backup, and how. Only when there is something to lose: any plant or cutting
     * that isn't the example family, also one that is gone. Someone signed in has a copy on the server. The last
     * backup and whether someone was signed in are on the device, so they are given.
     */
    fun backup(data: TodayData, lastBackup: LocalDate?, signedIn: Boolean, day: LocalDate): BackupDue? {
        if (data.plants.isEmpty() && data.propagations.isEmpty()) return null
        if (data.plants.all { ExampleFamily.isExample(it.id) } && data.propagations.all { ExampleFamily.isExample(it.id) }) return null
        if (signedIn) return null
        val days = TodayBoard.daysSinceBackup(lastBackup, day) ?: return BackupDue.Never
        return if (days >= BACKUP_AFTER_DAYS) BackupDue.DaysAgo(days) else null
    }

    fun backupText(due: BackupDue, language: String) = when (due) {
        BackupDue.Never -> TodayStrings.format(language, "TodayNoBackup")
        is BackupDue.DaysAgo -> TodayStrings.format(language, "TodayLastBackup", daysAgo(due.days, language))
    }

    /** "today", "yesterday" or "12 days ago". */
    fun daysAgo(days: Int, language: String) = when {
        days <= 0 -> TodayStrings.format(language, "DaysAgoToday")
        days == 1 -> TodayStrings.format(language, "DaysAgoYesterday")
        else -> TodayStrings.format(language, "DaysAgoMany", days)
    }

    /** The trip that starts within the coming week, unless someone is away or in quiet time already. */
    fun upcomingAway(data: TodayData, day: LocalDate): AwaySpan? =
        if (AwayTime.current(data.stretches, day) != null) null else AwayTime.upcoming(data.stretches, day)
}
