package app.stikling

import android.content.Intent
import android.os.Looper
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.reminders.BeforeSettingsPull
import app.stikling.reminders.RescheduleReceiver
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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

    /** Lets what the receiver started finish, with the main looper running so nothing it needs is left waiting. */
    private fun settled(receiver: RescheduleReceiver) = runBlocking {
        val work = receiver.lastWork
        assertNotNull("The receiver did not start any work", work)
        val end = System.nanoTime() + 10_000_000_000
        while (!work!!.isCompleted && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(5)
        }
        assertTrue("The receiver's work did not finish", work.isCompleted)
    }

    @Test
    fun anUpdateQueuesASyncJobAndARestartDoesNot() {
        val restart = RescheduleReceiver()
        restart.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        settled(restart)
        assertTrue(jobs().isEmpty())

        val update = RescheduleReceiver()
        update.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        settled(update)
        assertEquals(1, jobs().size)
    }
}
