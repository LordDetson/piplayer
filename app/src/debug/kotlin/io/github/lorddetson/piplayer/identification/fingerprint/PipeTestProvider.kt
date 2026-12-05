package io.github.lorddetson.piplayer.identification.fingerprint

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Debug builds only: a document provider in a process of its own that hands out a WAV file through a reliable pipe
 * (`ParcelFileDescriptor.createReliablePipe`), as USB or MTP storage does, for the fingerprint cache's tests (TI §3.2,
 * §11.2). [Mode.COMPLETE] writes the whole file and closes the pipe; [Mode.FAILS] writes half of it and then closes the
 * pipe with [ERROR], as a provider whose device was unplugged does.
 */
class PipeTestProvider : ContentProvider() {

    enum class Mode { COMPLETE, FAILS }
    private val stalledFontPipes = ConcurrentHashMap<String, ParcelFileDescriptor>()
    private val queriedFontNames = ConcurrentHashMap.newKeySet<String>()
    private val stalledOpens = ConcurrentHashMap<String, CountDownLatch>()

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        uri.getQueryParameter(STALLED_OPEN_TOKEN)?.let { token ->
            val release = CountDownLatch(1)
            stalledOpens[token] = release
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw FileNotFoundException("The test did not release this open")
                val (read, write) = ParcelFileDescriptor.createPipe()
                write.close()
                return read
            } finally {
                stalledOpens.remove(token)
            }
        }
        uri.getQueryParameter(FONT_NAME_TOKEN)?.let { token ->
            if (!queriedFontNames.remove(token)) throw FileNotFoundException("Font metadata must be queried before opening")
            return ParcelFileDescriptor.open(fontFixture(requireNotNull(context), token), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        uri.getQueryParameter(FONT_TOKEN)?.let { token ->
            val (read, write) = ParcelFileDescriptor.createPipe()
            // Leave the pipe open after the signature so import blocks while copying the body.
            Os.write(write.fileDescriptor, OPEN_TYPE_SIGNATURE, 0, OPEN_TYPE_SIGNATURE.size)
            stalledFontPipes.put(token, write)?.close()
            return read
        }
        val pipeMode = Mode.valueOf(uri.lastPathSegment.orEmpty())
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        Thread({
            try {
                // Not owning the descriptor, the stream leaves the end to close or closeWithError.
                FileOutputStream(write.fileDescriptor).apply {
                    write(if (pipeMode == Mode.COMPLETE) WAV else WAV.copyOf(WAV.size / 2))
                    flush()
                }
                if (pipeMode == Mode.COMPLETE) write.close() else write.closeWithError(ERROR)
            } catch (_: IOException) {
                // The reader gave up and closed its end.
                runCatching { write.close() }
            }
        }, "pipe-test-writer").apply { isDaemon = true; start() }
        return read
    }

    override fun getType(uri: Uri): String = when {
        uri.getQueryParameter(FONT_NAME_TOKEN) != null -> "application/octet-stream"
        uri.getQueryParameter(FONT_TOKEN) != null -> "font/otf"
        else -> "audio/wav"
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = when (method) {
        IS_OPEN_STALLED -> Bundle().apply { putBoolean(IS_OPEN_STALLED, arg != null && stalledOpens.containsKey(arg)) }
        RELEASE_OPEN -> {
            arg?.let(stalledOpens::get)?.countDown()
            Bundle.EMPTY
        }
        FONT_READER_CLOSED -> {
            val write = arg?.let(stalledFontPipes::get)
            val closed = if (write == null) false else {
                val state = StructPollfd().apply {
                    fd = write.fileDescriptor
                    events = OsConstants.POLLERR.toShort()
                }
                Os.poll(arrayOf(state), 0) > 0 && state.revents.toInt() and OsConstants.POLLERR != 0
            }
            Bundle().apply { putBoolean(FONT_READER_CLOSED, closed) }
        }
        CLOSE_FONT_PIPE -> {
            arg?.let(stalledFontPipes::remove)?.close()
            Bundle.EMPTY
        }
        else -> super.call(method, arg, extras)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (uri.getQueryParameter("unavailableMetadata") == "1") throw UnsupportedOperationException("No metadata query")
        val token = uri.getQueryParameter(FONT_NAME_TOKEN) ?: return null
        queriedFontNames.add(token)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(FONT_NAME)) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val ERROR = "The device was unplugged"
        const val FONT_NAME = "Provider font.bin"
        private const val FONT_NAME_TOKEN = "fontNameToken"
        private const val FONT_TOKEN = "fontToken"
        private const val FONT_READER_CLOSED = "fontReaderClosed"
        private const val CLOSE_FONT_PIPE = "closeFontPipe"
        private const val STALLED_OPEN_TOKEN = "stalledOpenToken"
        private const val IS_OPEN_STALLED = "isOpenStalled"
        private const val RELEASE_OPEN = "releaseOpen"
        private val OPEN_TYPE_SIGNATURE = "OTTO".toByteArray(Charsets.US_ASCII)

        fun uri(context: Context, mode: Mode): Uri =
            Uri.parse("content://${context.packageName}.pipetest/${mode.name}")

        fun stalledOpen(context: Context): Uri =
            Uri.parse("content://${context.packageName}.pipetest/stalled.mp3").buildUpon()
                .appendQueryParameter(STALLED_OPEN_TOKEN, UUID.randomUUID().toString()).build()

        fun isOpenStalled(context: Context, uri: Uri): Boolean =
            context.contentResolver.call(uri, IS_OPEN_STALLED, uri.getQueryParameter(STALLED_OPEN_TOKEN), null)
                ?.getBoolean(IS_OPEN_STALLED) == true

        fun releaseOpen(context: Context, uri: Uri) {
            context.contentResolver.call(uri, RELEASE_OPEN, uri.getQueryParameter(STALLED_OPEN_TOKEN), null)
        }

        fun stalledFont(context: Context): Uri =
            Uri.parse("content://${context.packageName}.pipetest/stalled.otf").buildUpon()
                .appendQueryParameter(FONT_TOKEN, UUID.randomUUID().toString()).build()

        fun metadataFirstFont(context: Context, bytes: ByteArray): Pair<Uri, File> {
            val token = UUID.randomUUID().toString()
            val fixture = fontFixture(context, token).apply { writeBytes(bytes) }
            val uri = Uri.parse("content://${context.packageName}.pipetest/ordered-font").buildUpon()
                .appendQueryParameter(FONT_NAME_TOKEN, token).build()
            return uri to fixture
        }

        private fun fontFixture(context: Context, token: String) = File(context.cacheDir, "font-order-$token.bin")

        fun isFontReaderClosed(context: Context, uri: Uri): Boolean =
            context.contentResolver.call(uri, FONT_READER_CLOSED, uri.getQueryParameter(FONT_TOKEN), null)
                ?.getBoolean(FONT_READER_CLOSED) == true

        fun closeFontPipe(context: Context, uri: Uri) {
            context.contentResolver.call(uri, CLOSE_FONT_PIPE, uri.getQueryParameter(FONT_TOKEN), null)
        }

        /** 12 s of a tune, a new random note every quarter second, mono 16-bit at 22 050 Hz. */
        private val WAV: ByteArray by lazy {
            val rate = 22_050
            val random = Random(5)
            val data = ByteBuffer.allocate(rate * 12 * 2).order(ByteOrder.LITTLE_ENDIAN)
            var frequency = 440.0
            for (i in 0 until rate * 12) {
                if (i % (rate / 4) == 0) frequency = 200.0 + random.nextInt(1_800)
                data.putShort((sin(2 * PI * frequency * i / rate) * 12_000).toInt().toShort())
            }
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data.capacity()); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
                putShort(2); putShort(16)
                put("data".toByteArray()); putInt(data.capacity())
            }
            header.array() + data.array()
        }
    }
}
