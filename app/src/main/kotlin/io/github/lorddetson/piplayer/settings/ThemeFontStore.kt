package io.github.lorddetson.piplayer.settings

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

internal sealed interface ThemeFontImport {
    data class Saved(val fileName: String) : ThemeFontImport
    data object InvalidFont : ThemeFontImport
    data object TooLarge : ThemeFontImport
    data object Unreadable : ThemeFontImport
}

internal class ThemeFontStore(
    private val directory: File,
    private val supportsFont: (File) -> Boolean,
    private val sizeLimit: Long = 32L * 1024 * 1024,
) {
    init {
        require(sizeLimit >= SIGNATURE_SIZE)
    }

    /** Copies a supported font. The caller owns and closes [source]. */
    fun importFrom(source: InputStream): ThemeFontImport {
        val input = DataInputStream(source)
        var pending: File? = null
        var unpublishedMarker: File? = null
        try {
            val signature = ByteArray(SIGNATURE_SIZE)
            try {
                input.readFully(signature)
            } catch (_: EOFException) {
                return ThemeFontImport.InvalidFont
            }
            val extension = when {
                signature.contentEquals(TRUE_TYPE) || signature.contentEquals(APPLE_TRUE_TYPE) -> "ttf"
                signature.contentEquals(OPEN_TYPE) -> "otf"
                else -> return ThemeFontImport.InvalidFont
            }
            val target = Files.createDirectories(directory.toPath())
            val file = Files.createTempFile(target, "font-", ".$extension").toFile()
            pending = file
            file.outputStream().buffered().use { output ->
                output.write(signature)
                var remaining = sizeLimit - SIGNATURE_SIZE
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val size = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining + 1).toInt())
                    if (size == -1) break
                    if (size == 0) return ThemeFontImport.Unreadable
                    if (size > remaining) return ThemeFontImport.TooLarge
                    output.write(buffer, 0, size)
                    remaining -= size
                }
            }
            val supported = try {
                supportsFont(file)
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: IOException) {
                false
            }
            if (!supported) return ThemeFontImport.InvalidFont

            val name = "${UUID.randomUUID()}.$extension"
            unpublishedMarker = Files.createFile(target.resolve("$name$MARKER_SUFFIX")).toFile()
            Files.move(file.toPath(), target.resolve(name), StandardCopyOption.ATOMIC_MOVE)
            unpublishedMarker = null
            return ThemeFontImport.Saved(name)
        } catch (_: IOException) {
            return ThemeFontImport.Unreadable
        } finally {
            pending?.delete()
            unpublishedMarker?.delete()
        }
    }

    fun resolve(fileName: String): File? {
        if (!MANAGED_NAME.matches(fileName)) return null
        return File(directory, fileName).takeIf { Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) }
    }

    /** The caller passes only names for which it owns a draft copy. Committed copies have no marker. */
    fun discard(fileName: String) {
        val marker = marker(fileName) ?: return
        val copy = resolve(fileName)
        if (copy == null || copy.delete()) marker.delete()
    }

    fun adopt(fileName: String) {
        marker(fileName)?.delete()
    }

    /** Runs before this process starts copying any new font. */
    fun recoverDrafts(referencedFiles: Set<String>) {
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        directory.listFiles()?.forEach { entry ->
            when {
                TEMPORARY_NAME.matches(entry.name) && Files.isRegularFile(entry.toPath(), LinkOption.NOFOLLOW_LINKS) -> {
                    entry.delete()
                }
                entry.name.endsWith(MARKER_SUFFIX) -> {
                    val fileName = entry.name.removeSuffix(MARKER_SUFFIX)
                    if (fileName in referencedFiles) adopt(fileName) else discard(fileName)
                }
            }
        }
    }

    private fun marker(fileName: String): File? {
        if (!MANAGED_NAME.matches(fileName)) return null
        return File(directory, "$fileName$MARKER_SUFFIX").takeIf {
            Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    private companion object {
        const val SIGNATURE_SIZE = 4
        const val MARKER_SUFFIX = ".pending"
        val TRUE_TYPE = byteArrayOf(0, 1, 0, 0)
        val APPLE_TRUE_TYPE = "true".toByteArray(Charsets.US_ASCII)
        val OPEN_TYPE = "OTTO".toByteArray(Charsets.US_ASCII)
        val MANAGED_NAME = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(ttf|otf)")
        val TEMPORARY_NAME = Regex("font-[0-9]{1,20}\\.(ttf|otf)")
    }
}
