package io.github.lorddetson.piplayer.tagging.write

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.TagWritingOptions
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class BackgroundTagReview(
    val batch: String,
    val files: List<BackgroundTagFile>,
    val unavailable: Int,
    val mode: BackgroundTagReviewMode = BackgroundTagReviewMode.FRESH,
)

@Serializable
internal enum class BackgroundTagReviewMode {
    FRESH, RECOVERY;

    fun accepts(writeId: Long?, preparedApproval: String?): Boolean = when (this) {
        FRESH -> writeId == null
        RECOVERY -> writeId != null && preparedApproval != null
    }
}

@Serializable
internal enum class BackgroundTagFileState { QUEUED, SETTLED, UNAVAILABLE }

@Serializable
internal data class BackgroundTagFile(
    val fileId: Long,
    val decisionId: Long,
    val contentKey: String,
    val volume: String,
    val path: String,
    val name: String,
    val mediaUri: String,
    val documentUri: String,
    val treeUri: String,
    val grant: String,
    val revision: String,
    val device: Long,
    val inode: Long,
    val approvalId: String,
    val id3v1: Id3v1WritePolicy,
    val cover: TagCoverPreset,
    val state: BackgroundTagFileState = BackgroundTagFileState.QUEUED,
    val replacesPendingWriteId: Long? = null,
) {
    val options get() = TagWritingOptions(id3v1, cover)

    fun approval(batch: String): String {
        val data = listOf(batch, Json.encodeToString(copy(state = BackgroundTagFileState.QUEUED, replacesPendingWriteId = null)))
        return "$approvalId:${id3v1.name}:${cover.name}:${Hex.text(sha256(Json.encodeToString(data).byteInputStream()))}"
    }
}

@Serializable
internal enum class BackgroundTagRunState { ACTIVE, FINISHED, STOPPED }

@Serializable
internal data class BackgroundTagRun(
    val id: String,
    val batch: String,
    val files: List<BackgroundTagFile>,
    val unavailableAtReview: Int,
    val state: BackgroundTagRunState = BackgroundTagRunState.ACTIVE,
    val waitingForPlayback: Boolean = false,
    val waitingForVolume: Boolean = false,
    val mode: BackgroundTagReviewMode = BackgroundTagReviewMode.FRESH,
    private val version: Int = 1,
) {
    val pending get() = files.filter { it.state == BackgroundTagFileState.QUEUED }
    val unavailable get() = unavailableAtReview + files.count { it.state == BackgroundTagFileState.UNAVAILABLE }
    val settled get() = files.count { it.state == BackgroundTagFileState.SETTLED }

    fun supports(key: String) = version == 1 && key == KEY_PREFIX + batch && files.isNotEmpty()

    companion object {
        const val KEY_PREFIX = "background_tag_apply/"
    }
}

/** One device-local intent per batch. Only active generations can authorize a destructive operation. */
internal class BackgroundTagApplyStore(private val file: DataStore<Preferences>) {
    private val mutations = Mutex()
    private val settings = file.data.map<Preferences, Preferences?> { it }
        .catch { error -> if (error is IOException) emit(null) else throw error }

    fun observe(batch: String) = settings.map { it?.let { values -> current(values, batch) } }.distinctUntilChanged()

    suspend fun active(): List<BackgroundTagRun> = settings.first()?.asMap().orEmpty().mapNotNull { (key, value) ->
        if (!key.name.startsWith(BackgroundTagRun.KEY_PREFIX)) return@mapNotNull null
        decode(key.name, value as? String)?.takeIf { it.state == BackgroundTagRunState.ACTIVE }
    }

    suspend fun start(review: BackgroundTagReview): BackgroundTagRun? = mutations.withLock {
        if (review.files.isEmpty()) return@withLock null
        val run = BackgroundTagRun(
            UUID.randomUUID().toString(), review.batch, review.files, review.unavailable,
            mode = review.mode,
        )
        val written = update(review.batch) { previous ->
            run.takeUnless { previous?.state == BackgroundTagRunState.ACTIVE }
        }
        run.takeIf { written }
    }

    suspend fun stop(batch: String, runId: String): Boolean = mutations.withLock {
        update(batch) { it?.takeIf { run -> run.isActive(runId) }?.copy(
            state = BackgroundTagRunState.STOPPED, waitingForPlayback = false, waitingForVolume = false,
        ) }
    }

    suspend fun waiting(batch: String, runId: String, playback: Boolean, volume: Boolean) = mutations.withLock {
        update(batch) { previous ->
            val run = previous?.takeIf { it.isActive(runId) } ?: return@update null
            run.copy(waitingForPlayback = playback, waitingForVolume = volume).takeUnless { it == run }
        }
    }

    suspend fun settle(batch: String, runId: String, fileId: Long, state: BackgroundTagFileState): Boolean = mutations.withLock {
        require(state != BackgroundTagFileState.QUEUED)
        update(batch) { previous ->
            val run = previous?.takeIf { it.canWrite(runId, fileId) } ?: return@update null
            val files = run.files.map { if (it.fileId == fileId) it.copy(state = state) else it }
            val next = if (files.any { it.state == BackgroundTagFileState.QUEUED }) run.state else BackgroundTagRunState.FINISHED
            run.copy(
                files = files, state = next,
                waitingForPlayback = run.waitingForPlayback && next == BackgroundTagRunState.ACTIVE,
                waitingForVolume = run.waitingForVolume && next == BackgroundTagRunState.ACTIVE,
            )
        }
    }

    suspend fun authorize(batch: String, runId: String, fileId: Long, action: suspend () -> Unit): Boolean = mutations.withLock {
        if (observe(batch).first()?.canWrite(runId, fileId) != true) return@withLock false
        action()
        true
    }

    private suspend fun update(batch: String, transform: (BackgroundTagRun?) -> BackgroundTagRun?): Boolean {
        var changed = false
        val stored = SettingsFiles.edit(file) { values ->
            val next = transform(current(values, batch)) ?: return@edit
            values[key(batch)] = Json.encodeToString(next)
            changed = true
        }
        return stored != null && changed
    }

    private fun BackgroundTagRun.isActive(runId: String) = id == runId && state == BackgroundTagRunState.ACTIVE

    private fun BackgroundTagRun.canWrite(runId: String, fileId: Long) =
        isActive(runId) && files.any { it.fileId == fileId && it.state == BackgroundTagFileState.QUEUED }

    private fun current(values: Preferences, batch: String): BackgroundTagRun? = decode(key(batch).name, values[key(batch)])

    private fun decode(key: String, encoded: String?): BackgroundTagRun? = try {
        encoded?.let { Json.decodeFromString<BackgroundTagRun>(it).takeIf { run -> run.supports(key) } }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun key(batch: String) = stringPreferencesKey(BackgroundTagRun.KEY_PREFIX + batch)
}
