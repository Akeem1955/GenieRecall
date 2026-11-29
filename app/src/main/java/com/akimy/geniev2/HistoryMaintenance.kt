package com.akimy.geniev2

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.*

class HistoryMaintenance : JobService() {
    private val scope = MainScope()
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            try {
                (application as GenieApp).history.cleanExpired()
                jobFinished(params, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                jobFinished(params, true)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    internal companion object {
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val id = 701
            if (scheduler.getPendingJob(id) == null) {
                scheduler.schedule(JobInfo.Builder(id, ComponentName(context, HistoryMaintenance::class.java))
                    .setPeriodic(6 * 60 * 60 * 1000L).setPersisted(true).build())
            }
        }
    }
}
