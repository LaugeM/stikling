package app.stikling

import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncWorkTest {
    private val context by lazy { RuntimeEnvironment.getApplication() }
    private val work by lazy { SyncWork(context) }

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    private fun jobs() = WorkManager.getInstance(context).getWorkInfosForUniqueWork("sync").get()

    @Test
    fun severalWritesLeaveOneJobThatWaitsForAConnectionAndHoldsNoIds() {
        repeat(3) { work.queue() }
        val job = jobs().single { !it.state.isFinished }
        assertEquals(WorkInfo.State.ENQUEUED, job.state)
        assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)
        assertEquals(setOf(SyncWorker::class.java.name), job.tags)
        assertTrue(job.progress.keyValueMap.isEmpty())
    }

    @Test
    fun cancellingLeavesNoJob() {
        work.queue()
        work.cancel()
        assertTrue(jobs().all { it.state.isFinished })
    }

    @Test
    fun theJobRunsInTheAppsOwnSyncAndEndsWhenNobodyIsSignedIn() {
        work.queue()
        val job = jobs().single { !it.state.isFinished }
        WorkManagerTestInitHelper.getTestDriver(context)!!.run {
            setAllConstraintsMet(job.id)
            setInitialDelayMet(job.id)
        }
        val end = System.nanoTime() + 5_000_000_000
        while (jobs().none { it.state == WorkInfo.State.SUCCEEDED } && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(WorkInfo.State.SUCCEEDED, jobs().single().state)
    }
}
