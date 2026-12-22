package app.stikling

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Sends what waits when there is a connection. [AppSync] does the work, so there is still only one sync at a time. */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val sync = (applicationContext as StiklingApplication).sync
        return if (sync.runJob()) Result.success() else Result.retry()
    }
}

/** At most one job at a time. It holds no ids, since [AppSync] cancels it when the sign-in changes. */
internal class SyncWork(private val context: Context) : SyncJobs {
    override fun queue() {
        val job = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            // The open app sends its own changes after a second. Then the job finds nothing to do.
            .setInitialDelay(DELAY_SECONDS, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, RETRY_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, job)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }

    private companion object {
        const val NAME = "sync"
        const val DELAY_SECONDS = 5L
        const val RETRY_SECONDS = 30L
    }
}
