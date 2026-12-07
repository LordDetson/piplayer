package io.github.lorddetson.piplayer.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class ThemePackageShareProvider : FileProvider()

internal object ThemePackageShare {
    data class Prepared(val chooser: Intent, val snapshot: File)

    private const val TAG = "ThemePackageShare"
    private const val CACHE_DIRECTORY = "shared-themes"
    private const val MAX_SNAPSHOTS = 16
    private const val DISPLAY_NAME = "PiPlayer-theme.json"
    private val maxAgeMillis = TimeUnit.DAYS.toMillis(1)
    private val pendingSnapshots = mutableSetOf<File>()

    /** Prepares an immutable attachment on a worker thread. The receiver may open it after the chooser closes. */
    @Synchronized
    fun prepare(context: Context, bytes: ByteArray): Prepared {
        require(bytes.size in 1..ThemePackageCodec.MAX_BYTES)
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create theme share cache")
        pruneExpired(directory)

        val pending = File.createTempFile("theme-", ".part", directory)
        var published: File? = null
        try {
            pending.writeBytes(bytes)
            val snapshot = File(directory, pending.nameWithoutExtension + ".json")
            Files.move(pending.toPath(), snapshot.toPath())
            published = snapshot
            val uri = FileProvider.getUriForFile(context, context.packageName + ".theme-packages", snapshot, DISPLAY_NAME)
            val send = Intent(Intent.ACTION_SEND)
                .setType("application/json")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            val chooser = Intent.createChooser(send, null)
            pendingSnapshots.add(snapshot)
            return Prepared(chooser, snapshot)
        } catch (failure: Exception) {
            published?.delete()
            throw failure
        } finally {
            pending.delete()
        }
    }

    /** Only a successful chooser launch consumes one of the retained snapshots. */
    @Synchronized
    fun finish(prepared: Prepared, launched: Boolean) {
        val snapshot = prepared.snapshot
        pendingSnapshots.remove(snapshot)
        try {
            if (launched) {
                snapshot.setLastModified(System.currentTimeMillis())
                // Keep the file just dispatched, even when other entries have the same timestamp.
                // At the codec's per-file limit, the retained snapshots occupy at most 24 MiB.
                snapshots(checkNotNull(snapshot.parentFile))
                    .filter { it != snapshot && it !in pendingSnapshots }
                    .sortedByDescending(File::lastModified)
                    .drop(MAX_SNAPSHOTS - 1)
                    .forEach(::delete)
            } else {
                delete(snapshot)
            }
        } catch (failure: IOException) {
            Log.w(TAG, "Could not clean the theme share cache", failure)
        }
    }

    private fun pruneExpired(directory: File) {
        val expiredBefore = System.currentTimeMillis() - maxAgeMillis
        files(directory, "part").forEach(::delete)
        snapshots(directory).filter {
            it !in pendingSnapshots && (it.lastModified() < expiredBefore || it.length() > ThemePackageCodec.MAX_BYTES)
        }.forEach(::delete)
    }

    private fun snapshots(directory: File) = files(directory, "json")

    private fun files(directory: File, extension: String) = directory.listFiles().orEmpty().filter {
        it.isFile && it.name.startsWith("theme-") && it.extension == extension
    }

    private fun delete(file: File) {
        if (!file.delete() && file.exists()) throw IOException("Cannot prune theme share cache")
    }
}
