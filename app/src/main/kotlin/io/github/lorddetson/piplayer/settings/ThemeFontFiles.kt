package io.github.lorddetson.piplayer.settings

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import io.github.lorddetson.piplayer.ProcessRole
import io.github.lorddetson.piplayer.R
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal sealed interface ThemeFontFileImport {
    data class Saved(val font: ThemeFontSelection.Imported) : ThemeFontFileImport
    data object InvalidFont : ThemeFontFileImport
    data object TooLarge : ThemeFontFileImport
    data object Unreadable : ThemeFontFileImport
}

/** Keeps user-picked fonts on this installation, independently of the source document or backed-up preferences. */
internal class ThemeFontFiles(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val store by lazy {
        ThemeFontStore(File(app.noBackupFilesDir, "theme-fonts"), supportsFont = { file ->
            Font.Builder(file).build()
            true
        })
    }

    suspend fun recoverDrafts() = withContext(Dispatchers.IO) {
        ProcessRole.current(app).requireMain("Theme font recovery")
        startupLock.withLock {
            if (recoveryComplete) return@withLock
            savedFontReferences()?.let(store::recoverDrafts)
            recoveryComplete = true
        }
    }

    private suspend fun savedFontReferences(): Set<String>? {
        val themes = try {
            val stored = SettingsFiles.settings(app).data.first()[CustomThemesSettings.THEMES] ?: return emptySet()
            Json.parseToJsonElement(stored) as? JsonObject ?: return null
        } catch (_: IOException) {
            return null
        } catch (_: SerializationException) {
            return null
        }
        // Keep references even when another field of the stored theme is unavailable in this version.
        return themes.values.mapNotNullTo(mutableSetOf()) { entry ->
            val font = (entry as? JsonObject)?.get("font") as? JsonObject
            (font?.get("fileName") as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
    }

    suspend fun import(uri: Uri): ThemeFontFileImport {
        recoverDrafts()
        var stagedName: String? = null
        try {
            return withContext(Dispatchers.IO) {
                val result = copyDocument(uri) { stagedName = it }
                if (result == ThemeFontFileImport.Unreadable) stagedName?.let(store::discard)
                result
            }
        } catch (cancelled: CancellationException) {
            // The worker can finish copying just as the caller is cancelled, before it receives ownership.
            withContext(NonCancellable + Dispatchers.IO) { stagedName?.let(store::discard) }
            throw cancelled
        }
    }

    private suspend fun copyDocument(uri: Uri, onStaged: (String) -> Unit): ThemeFontFileImport =
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            val openDocument = AtomicReference<AssetFileDescriptor?>()
            continuation.invokeOnCancellation {
                // Closing the read end also unblocks a pipe whose provider has stopped producing bytes.
                Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable {
                    runCatching { openDocument.getAndSet(null)?.close() }
                    runCatching { cancellation.cancel() }
                })
            }
            // A provider can stall resolving metadata. Resolve it before creating any private draft copy.
            val name = displayName(uri, cancellation)
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val copied = readProvider {
                resolver.openAssetFileDescriptor(uri, "r", cancellation)?.use { descriptor ->
                    openDocument.set(descriptor)
                    if (!continuation.isActive) return@use null
                    descriptor.createInputStream().use { input ->
                        store.importFrom(input).also { result ->
                            if (result is ThemeFontImport.Saved) onStaged(result.fileName)
                        }
                    }
                }
            }
            openDocument.set(null)
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val result = when (copied) {
                is ThemeFontImport.Saved -> ThemeFontFileImport.Saved(
                    ThemeFontSelection.Imported(copied.fileName, name),
                )
                ThemeFontImport.InvalidFont -> ThemeFontFileImport.InvalidFont
                ThemeFontImport.TooLarge -> ThemeFontFileImport.TooLarge
                ThemeFontImport.Unreadable, null -> ThemeFontFileImport.Unreadable
            }
            continuation.resume(result)
        }

    suspend fun adopt(fileName: String) = withContext(Dispatchers.IO) { store.adopt(fileName) }

    suspend fun discard(fileName: String) = withContext(Dispatchers.IO) { store.discard(fileName) }

    suspend fun load(fileName: String): Typeface? = withContext(Dispatchers.IO) {
        val file = store.resolve(fileName) ?: return@withContext null
        try {
            Typeface.Builder(file).build()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun displayName(uri: Uri, cancellation: CancellationSignal): String {
        val name = if (uri.scheme == "file") uri.lastPathSegment else readProvider {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancellation)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }
        return name?.filterNot(Char::isISOControl)?.trim()?.take(120)?.takeIf(String::isNotBlank)
            ?: app.getString(R.string.theme_font_imported_default)
    }

    private inline fun <T> readProvider(read: () -> T): T? = try {
        read()
    } catch (_: IOException) {
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        // A provider may remove the grant or throw when opening or describing its document.
        null
    }

    private companion object {
        val startupLock = Mutex()
        var recoveryComplete = false
    }
}
