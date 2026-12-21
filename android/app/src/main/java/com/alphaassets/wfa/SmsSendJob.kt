package com.alphaassets.wfa

import android.app.job.JobParameters
import android.app.job.JobService

/** Sends the queued CIB SMS once there is a network again (scheduled by [SmsLink]). */
class SmsSendJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            SmsLink.flush(applicationContext)
            jobFinished(params, false)   // SmsLink schedules a new try if something is still waiting
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
