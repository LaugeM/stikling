package app.stikling

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale
import androidx.core.content.edit
import app.stikling.account.Accounts
import app.stikling.account.RemoveFromPhone
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.timeline.HistoryText
import app.stikling.edits.SheetCopy
import app.stikling.reminders.DailyReminderScheduler
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.ReminderPreferences
import app.stikling.storage.AndroidRecordStorage
import app.stikling.transfer.PhoneTransfer
import app.stikling.widget.TodayWidgetReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Owns what lives as long as the process: the record store, opened when first asked for. */
open class StiklingApplication : Application() {
    /** Where work goes on when no screen waits for it, so a receiver can return before its work ends. */
    private val appJob = SupervisorJob()
    internal val appScope = CoroutineScope(appJob + Dispatchers.Default)
    internal open val account by lazy { Accounts.session(this) }
    internal val records by lazy {
        val transfer = PhoneTransfer(filesDir, getDatabasePath(AndroidRecordStorage.DATABASE_NAME))
        AndroidRecordStorage(this, prepare = transfer::adopt, recover = { store ->
            media.recoverRestores(store)
            // A removal the last process didn't finish, before a sync can begin. Whatever goes wrong
            // with it must not close the app off, and it is tried again at the next start.
            try {
                LocalRemoval(store, media, ::forget).finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        })
    }

    /** The records of the open collection as Today, the rounds and the widget last read them. */
    internal val readRecords = ReadRecords()
    internal open val todayClock: kotlin.time.Clock get() = kotlin.time.Clock.System
    internal val hiddenYears by lazy { app.stikling.today.DeviceYearChoices(this) }
    internal val photoCache = PhotoBitmapCache()
    internal val media by lazy { app.stikling.storage.FileMediaStore(filesDir.toPath().resolve("media"), Dispatchers.IO) }
    internal val collectionView = kotlinx.coroutines.flow.MutableStateFlow(CollectionView())
    internal val photos by lazy {
        app.stikling.photos.Photos(
            appScope, app.stikling.photos.PhotoInbox(this), records::open, { media },
            active = { sync.state.value.active }, saved = { sync.localWrite(it) }, signInRead = { sync.cachedActive() },
        )
    }
    internal val names by lazy { BundledNames(appScope, assets::open).apply {
        preferredLanguage = {
            when (look.state.value.everydayNames) {
                app.stikling.core.settings.EverydayNameLanguage.English -> "en"
                app.stikling.core.settings.EverydayNameLanguage.Danish -> "da"
                null -> null
            }
        }
    } }
    internal val texts by lazy { app.stikling.guides.AppTexts(assets::open) }
    internal val look by lazy { PersonalLook(this) }
    internal val pickedCopies by lazy { PickedCopies(noBackupFilesDir) }
    internal val backupDays by lazy { BackupDays(this) }
    private val times by lazy { getSharedPreferences("sync", MODE_PRIVATE) }
    private val choices by lazy { getSharedPreferences("open-collection", MODE_PRIVATE) }
    internal val removal by lazy { RemoveFromPhone(appScope, account, sync::onPhone, sync::removeFromPhone) }
    internal val pageRenames by lazy { app.stikling.sharing.PageRenames(noBackupFilesDir) }
    internal open fun syncApi(login: app.stikling.account.Login) = Accounts.api(account, login)
    internal open suspend fun checkCalendarAddress(address: app.stikling.core.calendar.CalendarAddress) =
        app.stikling.calendar.checkIssuedCalendarAddress(address)
    internal val calendarClipboard by lazy { app.stikling.calendar.CalendarClipboard(this) }
    private val calendarDevice by lazy { app.stikling.calendar.CalendarDevice(noBackupFilesDir, calendarClipboard::retire) }
    private val calendarService = lazy { app.stikling.calendar.calendarService(this, calendarDevice) }
    internal val calendar by calendarService
    internal val sync: AppSync by lazy {
        AppSync(
            appScope, account, records::open, { media }, ::syncApi, collectionView,
            readLast = { times.getLong(it, 0).takeIf { time -> time > 0 } },
            saveLast = { person, time -> times.edit { putLong(person, time) } },
            readFormerMains = { person -> choices.getStringSet("former-main:$person", emptySet()).orEmpty().toSet() },
            saveFormerMains = { person, ids ->
                val key = "former-main:$person"
                val edit = choices.edit()
                if (ids.isEmpty()) edit.remove(key) else edit.putStringSet(key, ids)
                check(edit.commit()) { "Could not remember the former main collection" }
            },
            readChoice = { choices.getString(it, null) },
            saveChoice = { person, id -> choices.edit { putString(person, id) } },
            clearNotification = { ReminderNotification.clear(this) },
            reschedule = { if (ReminderPreferences(this).on) DailyReminderScheduler.rescheduleOrRetry(this) },
            jobs = SyncWork(this),
            sendCalendar = { calendar.afterSync(it) },
            forgetCalendar = {
                if (calendarService.isInitialized()) calendar.forgetSession()
                calendarDevice.clear()
            },
            sendPageRenames = { login, person, collection ->
                pageRenames.send(collectionSpace(person, collection)) { data ->
                    app.stikling.sharing.sharingApi(account, login, collection) { true }.rename(data)
                }
            },
            pageRenames = { space -> withContext(Dispatchers.IO) { pageRenames.waiting(space) } },
            refreshWidgets = { clear -> TodayWidgetReceiver.refresh(this, clear) },
            forget = ::forget,
            clearViewerCopies = {
                val changed = System.currentTimeMillis()
                appScope.launch(Dispatchers.IO) {
                    app.stikling.orders.cleanOrderCopies(cacheDir, changed)
                    app.stikling.labels.cleanLabelCopies(cacheDir, changed)
                    app.stikling.identify.cleanIdentificationFiles(cacheDir, changed)
                    // A save still waiting for the document picker has a copy of its own, and is left alone.
                    app.stikling.numbers.cleanYearCopies(cacheDir, changed)
                }
            },
        )
    }
    internal val comparisonDrafts by lazy { app.stikling.compare.CompareDrafts(noBackupFilesDir.resolve("compare-drafts")) }
    private val started = System.currentTimeMillis()

    /** The part of a removal that isn't in the database or the media folder. */
    internal fun forget(space: RecordSpace) {
        comparisonDrafts.forget(space)
        readRecords.clear()
        photoCache.evictAll()
        backupDays.forget(space)
        app.stikling.imports.forgetImportFiles(java.io.File(noBackupFilesDir, "transfer-drafts"), space)
        app.stikling.orders.cleanOrderCopies(cacheDir, Long.MAX_VALUE)
        app.stikling.labels.cleanLabelCopies(cacheDir, Long.MAX_VALUE)
        app.stikling.identify.cleanIdentificationFiles(cacheDir, Long.MAX_VALUE)
        app.stikling.numbers.cleanYearCopies(cacheDir, Long.MAX_VALUE)
        app.stikling.numbers.cleanYearSaves(noBackupFilesDir, Long.MAX_VALUE)
        if (space.owner == RecordOwner.Collection) {
            BackupChoices(this, space.id).folder(null)
            pageRenames.forget(space)
            check(app.stikling.sitter.SitterNotes.folder(noBackupFilesDir, space).deleteRecursively())
        }
        if (space.owner == RecordOwner.Person) {
            hiddenYears.forget(space)
            look.forget(space)
            app.stikling.search.RecentSearchPreferences(this).clear(space.id)
            check(SheetCopy.folder(noBackupFilesDir, space).deleteRecursively())
            times.edit(commit = true) { remove(space.id) }
            choices.edit(commit = true) { remove(space.id); remove("former-main:${space.id}") }
        }
        // A backup being made when the last process stopped can still hold a whole collection.
        cacheDir.listFiles { file -> file.name.startsWith("backup-") && file.lastModified() < started }
            ?.forEach { it.deleteRecursively() }
    }

    /** For a start with no saved screen: no camera can still be answering about a photo an earlier process asked for. */
    internal fun clearLeftIdentificationPhotos() {
        appScope.launch(Dispatchers.IO) { app.stikling.identify.cleanIdentificationFiles(cacheDir, started) }
    }

    private var fontScale = 0f

    // Background work and view models read the application's strings, outside an activity.
    @Volatile private var translated: android.content.Context? = null

    /** The person's chosen language, or null when the app follows the phone. */
    @Volatile internal var language: String? = null
        private set

    override fun getResources(): Resources = translated?.resources ?: super.getResources()

    /** A receiver may run before any screen has seen a change synced on another device. */
    internal fun displayContext(language: String?): android.content.Context = language?.let {
        baseContext.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(it)) })
    } ?: baseContext

    internal fun useLanguage(code: String?) {
        translated = code?.let(::displayContext)
        language = code
    }

    override fun onCreate() {
        super.onCreate()
        useLanguage(look.state.value.language)
        look.state.value.applyFormats()
        fontScale = resources.configuration.fontScale
        ReminderNotification.createChannel(this)
        sync
        val started = System.currentTimeMillis()
        appScope.launch(Dispatchers.IO) { app.stikling.identify.cleanIdentificationCopies(cacheDir, started) }
        appScope.launch(Dispatchers.IO) { SheetCopy.clean(noBackupFilesDir) }
        appScope.launch(Dispatchers.IO) { app.stikling.orders.cleanOrderCopies(cacheDir) }
        appScope.launch(Dispatchers.IO) { app.stikling.labels.cleanLabelCopies(cacheDir) }
        appScope.launch(Dispatchers.IO) { app.stikling.numbers.cleanYearCopies(cacheDir) }
        appScope.launch(Dispatchers.IO) { app.stikling.numbers.cleanYearSaves(noBackupFilesDir) }
        appScope.launch(Dispatchers.IO) { clearOldBackupWork(cacheDir, started) }
        appScope.launch(Dispatchers.IO) {
            // Downloads left before the receipt was started belong to the previous process.
            cacheDir.resolve("received").listFiles()?.filter { it.lastModified() < started }
                ?.forEach { it.deleteRecursively() }
        }
        // Ahead of the first history that needs them, so no screen waits for it
        appScope.launch(Dispatchers.Default) { HistoryText.prepare() }
    }

    /** A phone never calls this. A test's process has one app after another, and none may leave work for the next. */
    override fun onTerminate() {
        super.onTerminate()
        runBlocking { withTimeout(10_000) { appJob.cancelAndJoin() } }
    }

    // Android 14 and later only send TRIM_MEMORY_UI_HIDDEN and TRIM_MEMORY_BACKGROUND. Records and bundled
    // names stay warm while the screen is only hidden, and are freed once the app is in the background.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                photoCache.trimToHalf()
            }
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                photoCache.trimToHalf()
                readRecords.clear()
                names.clear()
                texts.clear()
            }
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                photoCache.evictAll()
                readRecords.clear()
                names.clear()
                texts.clear()
            }
            else -> if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                photoCache.evictAll()
                readRecords.clear()
                names.clear()
                texts.clear()
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        photoCache.evictAll()
        readRecords.clear()
        names.clear()
        texts.clear()
    }

    // The widget is laid out for one text size. No broadcast tells a stopped app about a new one.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.fontScale == fontScale) return
        fontScale = newConfig.fontScale
        TodayWidgetReceiver.refresh(this, clear = false)
    }
}
