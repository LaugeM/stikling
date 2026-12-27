package app.stikling.reminders

import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.StiklingApplication
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The apps of many tests share a process, and one that left work running would make a later test wait for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BeforeSettingsPull::class)
class LeftWorkTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    @After
    fun tearDown() = runBlocking {
        app.account.signOut()
        app.records.close()
    }

    @Test
    fun anAppThatEndsWhileSignedInLeavesNothingRunning() = runBlocking {
        val work = reminderScope.coroutineContext[Job]!!
        withTimeout(10_000) { app.sync.state.first { it.signedIn } }

        app.onTerminate()

        withTimeout(10_000) { work.children.toList().forEach { it.join() } }
    }
}
