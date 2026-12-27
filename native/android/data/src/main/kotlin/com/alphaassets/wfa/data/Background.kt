package com.alphaassets.wfa.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alphaassets.core.Paths
import com.alphaassets.core.Reminders
import com.alphaassets.core.Wallet
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

/** The app's one wallet, for the work the phone does while no screen is open. */
interface HasWallet { val wallet: Wallet }

private val Context.wallet: Wallet get() = (applicationContext as HasWallet).wallet
private val withNetwork = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/** Sends the changes and the bank messages that wait, also when the app is closed or the phone was restarted. */
class SendWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val wallet = applicationContext.wallet
        wallet.ready.first { it }
        val (changes, texts) = wallet.send(atOnce = true) to wallet.bank.send(atOnce = true)
        return if (changes && texts) Result.success() else Result.retry()
    }

    companion object {
        fun plan(context: Context) {
            val work = OneTimeWorkRequestBuilder<SendWork>().setConstraints(withNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("send", ExistingWorkPolicy.KEEP, work)
        }
    }
}

/** Once a day: the full copy of this person's data, so that the phone has it even if the server is gone, and a look for bank messages that were missed. */
class CopyWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val wallet = applicationContext.wallet
        wallet.ready.first { it }
        wallet.bank.wake()
        return if (wallet.session.value?.database == null || wallet.copyAll(Paths.ALL)) Result.success() else if (runAttemptCount < 5) Result.retry() else Result.failure()
    }

    companion object {
        fun plan(context: Context) {
            val work = PeriodicWorkRequestBuilder<CopyWork>(24, TimeUnit.HOURS).setConstraints(withNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("copy", ExistingPeriodicWorkPolicy.KEEP, work)
        }

        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("copy") }
    }
}

/** About every six hours: did the server notice something new? */
class LookWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val wallet = applicationContext.wallet
        wallet.ready.first { it }
        return if (wallet.reminders.look()) Result.success() else if (runAttemptCount < 3) Result.retry() else Result.failure()
    }

    companion object {
        fun plan(context: Context) {
            val work = PeriodicWorkRequestBuilder<LookWork>(6, TimeUnit.HOURS).setConstraints(withNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("look", ExistingPeriodicWorkPolicy.KEEP, work)
        }

        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("look") }
    }
}

/** Every morning at nine: the bills of the day. It doesn't wait for a connection, because what the phone knows from before is good enough. */
class MorningWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val wallet = applicationContext.wallet
        wallet.ready.first { it }
        wallet.reminders.morning()
        // A debt that is due today is one of the server's alerts. Its day is the day to hear of it, not some hour in the next six.
        wallet.reminders.look()
        // Each morning plans the next one. A piece of work that repeats by itself would drift away from nine o'clock.
        next(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        fun plan(context: Context) = next(context, ExistingWorkPolicy.KEEP)

        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("morning") }

        private fun next(context: Context, policy: ExistingWorkPolicy) {
            WorkManager.getInstance(context).enqueueUniqueWork("morning", policy, OneTimeWorkRequestBuilder<MorningWork>().setInitialDelay(Reminders.untilMorning()).build())
        }
    }
}
