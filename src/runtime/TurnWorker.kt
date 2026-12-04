package com.pebblepile.android

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pebblepile.android.model.SourceRef

class TurnWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("record") ?: return Result.failure()
        val source = inputData.getString("source") ?: return Result.failure()
        val core = (applicationContext as PebblePileApplication).coreApi as AndroidCoreApi
        // An endpoint failure has a visible retry action. A storage interruption retries the checkpoint.
        return try {
            core.resumeTurn(id, SourceRef(source, inputData.getLong("version", 0)))
            Result.success()
        } catch (_: com.pebblepile.android.repository.RepositoryWriteException) {
            Result.retry()
        } catch (_: android.database.sqlite.SQLiteException) {
            Result.retry()
        }
    }

    companion object {
        fun enqueue(context: Context, id: String, source: SourceRef) {
            val work = OneTimeWorkRequestBuilder<TurnWorker>().setInputData(workDataOf(
                "record" to id, "source" to source.sourceId, "version" to source.sourceVersion)).build()
            try {
                WorkManager.getInstance(context).enqueueUniqueWork("pebble-turn-$id-${source.sourceVersion}", ExistingWorkPolicy.KEEP, work)
            } catch (error: IllegalStateException) {
                Log.w("PebblePileTasks", "WorkManager could not enqueue a committed turn", error)
            }
        }
    }
}
