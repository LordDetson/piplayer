package io.github.lorddetson.piplayer.tagging.write

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.lorddetson.piplayer.PiPlayerApplication
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.notifications.TagWriteNotifications
import io.github.lorddetson.piplayer.settings.SettingsFiles
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class BackgroundTagApply(private val app: PiPlayerApplication) {
    private val store = BackgroundTagApplyStore(SettingsFiles.deviceState(app))

    fun observe(batch: String) = store.observe(batch)

    suspend fun start(review: BackgroundTagReview): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val run = store.start(review) ?: return@withContext false
        enqueue(run)
        true
    }

    suspend fun stop(run: BackgroundTagRun): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        if (!store.stop(run.batch, run.id)) return@withContext false
        WorkManager.getInstance(app).cancelUniqueWork(name(run.id)).result.get()
        refreshRecoveryNotification()
        true
    }

    suspend fun reconcile() = withContext(Dispatchers.IO) {
        store.active().forEach { enqueue(it) }
    }

    /** A run attempt is finite. Files protected by playback stay active, while unavailable files need new review. */
    suspend fun attempt(batch: String, runId: String): Boolean {
        var run = active(batch, runId)
            ?: return true
        if (!Library.mayRead(app)) {
            for (file in run.pending) store.settle(batch, runId, file.fileId, BackgroundTagFileState.UNAVAILABLE)
            return true
        }
        if (withTimeoutOrNull(10_000) { Library.status(app).first { it.ready } } == null) return false
        while (true) {
            val blocked = ArrayList<BackgroundTagFile>()
            var missingVolume = false
            for (file in run.pending) {
                if (!store.authorize(batch, runId, file.fileId) {}) return true
                val result = app.batchTagWriter.applyBackground(run, file) { mutation ->
                    store.authorize(batch, runId, file.fileId, mutation)
                }
                val state = when (result) {
                    BackgroundTagAttempt.SETTLED -> BackgroundTagFileState.SETTLED
                    BackgroundTagAttempt.UNAVAILABLE -> BackgroundTagFileState.UNAVAILABLE
                    BackgroundTagAttempt.PLAYBACK -> {
                        blocked += file
                        continue
                    }
                    BackgroundTagAttempt.VOLUME -> {
                        missingVolume = true
                        continue
                    }
                }
                if (!store.settle(batch, runId, file.fileId, state)) return false
            }
            store.waiting(batch, runId, playback = blocked.isNotEmpty(), volume = missingVolume)
            if (blocked.isEmpty()) return active(batch, runId) == null
            val aliases = blocked.map { it.mediaUri to it.documentUri }
            if (withTimeoutOrNull(25_000) { playbackTagWriteGate.awaitAnyDocumentWritable(aliases) } == null) return false
            run = active(batch, runId) ?: return true
            store.waiting(batch, runId, playback = false, volume = missingVolume)
        }
    }

    private suspend fun active(batch: String, runId: String) =
        store.observe(batch).first()?.takeIf { it.id == runId && it.state == BackgroundTagRunState.ACTIVE }

    suspend fun refreshRecoveryNotification() =
        TagWriteNotifications.showBatchRecovery(app, app.batchTagWriter.hasStartedApplyRemaining())

    private fun enqueue(run: BackgroundTagRun) {
        val request = OneTimeWorkRequestBuilder<BackgroundTagWorker>()
            .setInputData(workDataOf(BATCH to run.batch, RUN to run.id))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(name(run.id), ExistingWorkPolicy.KEEP, request).result.get()
    }

    private fun name(runId: String) = "background-tag-apply-$runId"

    companion object {
        const val BATCH = "batch"
        const val RUN = "run"
    }
}

class BackgroundTagWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val batch = inputData.getString(BackgroundTagApply.BATCH) ?: return@withContext Result.failure()
        val run = inputData.getString(BackgroundTagApply.RUN) ?: return@withContext Result.failure()
        val app = applicationContext as PiPlayerApplication
        try {
            val finished = withTimeoutOrNull(TimeUnit.MINUTES.toMillis(7)) { app.backgroundTagApply.attempt(batch, run) }
            if (finished == true) {
                app.backgroundTagApply.refreshRecoveryNotification()
                Result.success()
            } else Result.retry()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w("BackgroundTagWorker", "Could not continue the approved batch", error)
            Result.retry()
        }
    }
}
