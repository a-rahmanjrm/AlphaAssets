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
        return if (wallet.session.value?.database == null || wallet.copyAll(PATHS)) Result.success() else if (runAttemptCount < 5) Result.retry() else Result.failure()
    }

    companion object {
        /** What the screens show without a connection. */
        val PATHS = listOf("/api/dashboard", "/api/alerts/unread", "/api/budget", "/api/spending", "/api/bank-sms", "/api/reports?kind=month", "/api/dashboard/cash", "/api/loans")

        fun plan(context: Context) {
            val work = PeriodicWorkRequestBuilder<CopyWork>(24, TimeUnit.HOURS).setConstraints(withNetwork).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("copy", ExistingPeriodicWorkPolicy.KEEP, work)
        }

        fun stop(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("copy") }
    }
}
