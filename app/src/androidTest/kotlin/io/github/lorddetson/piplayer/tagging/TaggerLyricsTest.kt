package io.github.lorddetson.piplayer.tagging

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.identification.fingerprint.PipeTestProvider
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.nativelib.taglib.TagReadError
import io.github.lorddetson.piplayer.playback.PlaybackTesting.SHORT_FIXTURE
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import io.github.lorddetson.piplayer.playback.lyrics.EmbeddedLyricsSource
import io.github.lorddetson.piplayer.playback.lyrics.LyricLine
import io.github.lorddetson.piplayer.playback.lyrics.LyricsContent
import io.github.lorddetson.piplayer.tagging.TaggerTesting.readFile
import io.github.lorddetson.piplayer.userdata.TrackIdentityEntity
import io.github.lorddetson.piplayer.userdata.TrackLegacyEncoding
import io.github.lorddetson.piplayer.userdata.UserData
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaggerLyricsTest {

    private val context = TestFiles.targetContext
    private val database = TaggerTesting.freshDatabase("tagger-lyrics-test.db").first
    private val client = TaggerTesting.client(database, 3.seconds)

    @After
    fun close() {
        client.close()
        database.close()
    }

    @Test
    fun id3SynchronizedLyricsArriveAsMillisecondTimedRows() {
        val file = mp3("synchronized-lyrics.mp3", "SYLT" to sylt(listOf(1234 to " First  ", 1876 to "\nSecond")))
        val original = file.readBytes()

        val read = readLyrics(file)

        assertThat(read.report.error).isNull()
        assertThat(read.report.synchronizedLyrics).containsExactly(
            TagReport.SynchronizedLyricLine(1234, " First  "),
            TagReport.SynchronizedLyricLine(1876, "\nSecond"),
        )
        assertThat((client.readFile(file) as TaggerResult.Replied).value.report.synchronizedLyrics).isNull()
        assertThat(file.readBytes()).isEqualTo(original)
    }

    @Test
    fun usesTheFirstUsableLyricsFrameAndSortsItsRowsForPlayback() = runBlocking<Unit> {
        val file = mp3(
            "several-synchronized-lyrics.mp3",
            "SYLT" to sylt(listOf(0 to "A movement"), contentType = 3),
            "SYLT" to sylt(listOf(0 to "Unknown time base"), timeBase = 0),
            "SYLT" to sylt(listOf(0 to "\t\n")),
            "SYLT" to sylt(listOf(1100 to "\nSecond", 50 to " First ", 1100 to " end")),
            "SYLT" to sylt(listOf(500 to "Alternate lyrics")),
            "USLT" to uslt("Plain lyrics"),
        )

        val lyrics = EmbeddedLyricsSource(context).read(Uri.fromFile(file), file.name)?.content

        assertThat(lyrics).isEqualTo(LyricsContent.Timed(listOf(
            LyricLine(50, " First "), LyricLine(1100, "\nSecond"), LyricLine(1100, " end"),
        )))
    }

    @Test
    fun mpegFrameTimestampsUseTheActualStreamSampleRate() {
        val file = mp3("mpeg-frame-lyrics.mp3", "SYLT" to sylt(listOf(10 to "First"), timeBase = 1))

        assertThat(readLyrics(file).report.synchronizedLyrics).containsExactly(TagReport.SynchronizedLyricLine(261, "First"))
    }

    @Test
    fun fallsBackToDescribedLegacyUsltAndPreservesItsText() = runBlocking<Unit> {
        val text = " Ёжик\n\nв тумане  "
        val file = mp3(
            "described-legacy-lyrics.mp3",
            "SYLT" to sylt(listOf(0 to "A movement"), contentType = 3),
            "USLT" to uslt(" \n"),
            // Some files store UTF-8 bytes under the Latin-1 encoding flag.
            "USLT" to uslt(text, description = "verse", encoding = 0),
        )

        val lyrics = EmbeddedLyricsSource(context).read(Uri.fromFile(file), file.name)?.content

        assertThat(lyrics).isEqualTo(LyricsContent.Plain(text))
        assertThat((client.readFile(file) as TaggerResult.Replied).value.report.properties).containsKey("LYRICS:VERSE")
    }

    @Test
    fun describedLrcTakesPrecedenceOverAnEarlierPlainUslt() = runBlocking<Unit> {
        val file = mp3(
            "plain-and-lrc-lyrics.mp3",
            "USLT" to uslt("Plain lyrics"),
            "USLT" to uslt("[00:00.10]Timed lyrics", description = "LRC"),
        )

        val lyrics = EmbeddedLyricsSource(context).read(Uri.fromFile(file), file.name)?.content

        assertThat(lyrics).isEqualTo(LyricsContent.Timed(listOf(LyricLine(100, "Timed lyrics"))))
    }

    @Test
    fun lyricsUseTheTracksExplicitLegacyEncoding() = runBlocking<Unit> {
        val file = mp3("legacy-lyrics-choice.mp3", "USLT" to uslt("é", encoding = 0), audioAsset = "decoding/mp3-44100-320k-stereo.mp3")
        val report = (client.readFile(file) as TaggerResult.Replied).value.report
        val key = Hex.bytes(checkNotNull(report.content).key)
        client.close()
        val user = UserData.database(context)
        val identity = user.identities().add(TrackIdentityEntity(
            contentKey = key, durationMs = null, recordingMbid = null, hintVolumeName = null,
            hintRelativePath = null, hintDisplayName = null, hintSize = null, createdAt = 0, missingSince = null,
        ))
        try {
            user.trackLegacyEncodings().save(TrackLegacyEncoding(identity, "windows-1251", pending = false))

            val lyrics = EmbeddedLyricsSource(context).read(Uri.fromFile(file), file.name)?.content

            // The explicit choice decodes the bytes C3 A9 as Windows-1251 even though they are valid UTF-8.
            assertThat(lyrics).isEqualTo(LyricsContent.Plain("Г©"))
        } finally {
            user.identities().delete(listOf(identity))
        }
    }

    @Test
    fun aStalledProviderOpenCanBeAbandonedWhileTheNextTrackLoads() = runBlocking<Unit> {
        val stalled = PipeTestProvider.stalledOpen(context)
        val next = mp3("lyrics-after-stalled-open.mp3", "USLT" to uslt("Ready"))
        val source = EmbeddedLyricsSource(context)
        val abandoned = async(Dispatchers.IO) { source.read(stalled, "stalled.mp3") }
        try {
            eventually("the provider blocked opening the file") { PipeTestProvider.isOpenStalled(context, stalled) }
            abandoned.cancel()

            assertThat(withTimeoutOrNull(2.seconds) { abandoned.join(); true }).isTrue()
            assertThat(source.read(Uri.fromFile(next), next.name)?.content).isEqualTo(LyricsContent.Plain("Ready"))
            assertThat(PipeTestProvider.isOpenStalled(context, stalled)).isTrue()
        } finally {
            PipeTestProvider.releaseOpen(context, stalled)
        }
    }

    @Test
    fun readsLyricsFromMp4FlacAndVorbisTags() = runBlocking<Unit> {
        val source = EmbeddedLyricsSource(context)
        for ((asset, key) in listOf(
            "decoding/aac-44100-stereo.m4a" to "LYRICS",
            "replaygain/short-plain.flac" to "UNSYNCEDLYRICS",
            "decoding/vorbis-48000-mono.ogg" to "LYRICS",
        )) {
            val file = TestFiles.copy(asset)
            val text = "First line\nSecond line"
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                assertThat(client.writeWorkingCopy(outsideTarget(TaggerTesting.uri(file), fd), fd, mapOf(key to listOf(text))))
                    .isEqualTo(TaggerResult.Replied(true))
            }
            client.close()
            assertThat(source.read(Uri.fromFile(file), file.name)?.content).describedAs(asset).isEqualTo(LyricsContent.Plain(text))
        }
    }

    @Test
    fun largeSynchronizedTextSpillsAndTheReplyFileIsDeleted() {
        val text = "ё".repeat(10_000)
        val file = mp3("spilled-synchronized-lyrics.mp3", "SYLT" to sylt(listOf(100 to text)))

        val read = readLyrics(file)

        assertThat(read.viaFile).isTrue()
        assertThat(read.report.synchronizedLyrics).containsExactly(TagReport.SynchronizedLyricLine(100, text))
        assertThat(TaggerClient.spillDir(context).listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun fallsBackToSmallPlainLyricsWhenSynchronizedTextExceedsTheLimit() {
        val file = mp3(
            "oversized-synchronized-lyrics.mp3",
            "SYLT" to sylt(listOf(100 to "x".repeat(300_000))),
            "USLT" to uslt("Plain lyrics"),
        )

        val read = readLyrics(file)

        assertThat(read.viaFile).isFalse()
        assertThat(read.report.synchronizedLyrics).isNull()
        assertThat(read.report.embeddedLyrics).containsExactly("Plain lyrics")
    }

    @Test
    fun unreadableAndMissingFilesHaveNoLyrics() = runBlocking<Unit> {
        val source = EmbeddedLyricsSource(context)
        val unreadable = TaggerTesting.garbage("unreadable-lyrics.mp3")
        val absent = File(context.cacheDir, "absent-lyrics.mp3")

        assertThat(source.read(Uri.fromFile(unreadable), unreadable.name)?.content).isNull()
        assertThat(source.read(Uri.fromFile(absent), absent.name)).isNull()
    }

    @Test
    fun audioWithOnlySidecarLyricsHasTheSameKeyAfterRenamingOrRetagging() = runBlocking<Unit> {
        val original = mp3("no-lyrics.mp3")
        val retagged = mp3("new-lyrics-name.mp3", "USLT" to uslt("New text"))
        val source = EmbeddedLyricsSource(context)
        val untaggedRead = checkNotNull(source.read(Uri.fromFile(original), original.name))
        val taggedRead = checkNotNull(source.read(Uri.fromFile(retagged), retagged.name))

        assertThat(untaggedRead.content).isNull()
        assertThat(untaggedRead.contentKey).isNotBlank().isEqualTo(taggedRead.contentKey)
        assertThat(taggedRead.content).isEqualTo(LyricsContent.Plain("New text"))
    }

    @Test
    fun unsupportedEmbeddedTagsStillReportThePlayableFileKeyForSidecarLyrics() = runBlocking<Unit> {
        val file = TestFiles.copy("playback/amr-nb-8000-mono.amr")
        val normal = (client.readFile(file) as TaggerResult.Replied).value.report
        assertThat(normal.error).isEqualTo(TagReadError.UNSUPPORTED_FORMAT)
        val content = checkNotNull(normal.content)

        val lyricsReport = readLyrics(file).report
        assertThat(lyricsReport.error).isEqualTo(TagReadError.UNSUPPORTED_FORMAT)
        assertThat(lyricsReport.content).isEqualTo(content)

        val embedded = checkNotNull(EmbeddedLyricsSource(context).read(Uri.fromFile(file), file.name))
        assertThat(embedded.contentKey).isEqualTo(content.key)
        assertThat(embedded.content).isNull()
    }

    @Test
    fun theTaggerRejectsLyricsReadsForAnAlreadyUnsafeFile() = runBlocking<Unit> {
        val file = mp3("unsafe-lyrics.mp3", "USLT" to uslt("Plain lyrics"))
        TestFiles.open(file).use { fd ->
            val target = outsideTarget(TaggerTesting.uri(file), fd)
            val counts = LibraryUnsafeCounts(database)
            repeat(TagReadGuard.UNSAFE_COUNT) { counts.raise(target) }

            assertThat(client.read(target, fd, file.name, lyricsData = true)).isEqualTo(TaggerResult.Unsafe)
            assertThat(client.isBound).isFalse()
        }
    }

    private fun readLyrics(file: File): TagRead = TestFiles.open(file).use { fd ->
        runBlocking {
            (client.read(outsideTarget(TaggerTesting.uri(file), fd), fd, file.name, lyricsData = true) as TaggerResult.Replied).value
        }
    }

    private fun uslt(text: String, description: String = "", encoding: Int = 3): ByteArray = bytes {
        writeByte(encoding)
        writeBytes("eng")
        write(description.encodeToByteArray())
        writeByte(0)
        write(text.encodeToByteArray())
    }

    private fun sylt(rows: List<Pair<Int, String>>, timeBase: Int = 2, contentType: Int = 1): ByteArray =
        bytes {
            writeByte(3) // UTF-8
            writeBytes("eng")
            writeByte(timeBase)
            writeByte(contentType)
            writeByte(0) // Empty description.
            for ((time, text) in rows) {
                write(text.encodeToByteArray())
                writeByte(0)
                writeInt(time)
            }
        }

    private fun mp3(name: String, vararg frames: Pair<String, ByteArray>, audioAsset: String = SHORT_FIXTURE): File {
        val tag = bytes {
            for ((id, body) in frames) {
                writeBytes(id)
                write(syncSafe(body.size))
                writeShort(0) // Frame flags.
                write(body)
            }
        }
        val audio = TestFiles.assets.open(audioAsset).use { it.readBytes() }
        val audioStart = 10 + audio.sliceArray(6..9).fold(0) { size, next -> (size shl 7) or (next.toInt() and 0x7f) }
        return File(context.cacheDir, name).apply {
            writeBytes(bytes {
                writeBytes("ID3")
                write(byteArrayOf(4, 0, 0))
                write(syncSafe(tag.size))
                write(tag)
                write(audio, audioStart, audio.size - audioStart)
            })
        }
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use(write)
        return output.toByteArray()
    }

    private fun syncSafe(size: Int) = ByteArray(4) { (size shr ((3 - it) * 7) and 0x7f).toByte() }
}
