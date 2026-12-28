package com.github.shekohex.whisperpp.wear

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper

/** Záloha za okamžité odeslání: pošle poznámky, až bude síť, i po restartu hodinek. */
class UploadJob : JobService() {

    private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val main = Handler(Looper.getMainLooper())
        NoteUploader.uploadFromJob(this) { done ->
            main.post { if (!stopped) jobFinished(params, !done) }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return NoteFiles.of(this).pending().isNotEmpty()
    }

    companion object {
        private const val JOB_ID = 1
        private const val DELAY_MS = 60_000L
        private const val BACKOFF_MS = 60_000L

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, UploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(DELAY_MS)
                .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }

        fun cancel(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
    }
}
