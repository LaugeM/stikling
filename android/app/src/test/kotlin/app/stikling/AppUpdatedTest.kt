package app.stikling

import android.content.Intent
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.reminders.BeforeSettingsPull
import app.stikling.reminders.RescheduleReceiver
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Someone is signed in here. After an update what waits is sent without the app being opened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BeforeSettingsPull::class)
class AppUpdatedTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    // A signed in app keeps its sync loop in the reminder scope. Left there, it would make a later
    // test that waits for the receivers wait for ever.
    @After
    fun tearDown() = runBlocking {
        val signedIn = app as BeforeSettingsPull
        signedIn.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        signedIn.records.close()
    }

    private fun jobs() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("sync").get()

    private fun waitFor(what: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!what() && System.nanoTime() < end) Thread.sleep(20)
    }

    @Test
    fun anUpdateQueuesASyncJobAndARestartDoesNot() {
        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        Thread.sleep(500)
        assertTrue(jobs().isEmpty())

        RescheduleReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        waitFor { jobs().isNotEmpty() }
        assertEquals(1, jobs().size)
    }
}
