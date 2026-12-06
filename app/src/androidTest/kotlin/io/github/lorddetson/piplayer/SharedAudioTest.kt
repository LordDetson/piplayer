package io.github.lorddetson.piplayer

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedAudioTest {

    private val first = Uri.parse("content://com.example.files/first.mp3")
    private val second = Uri.parse("content://com.example.files/second.ogg")

    @Test
    fun acceptsOneAudioStreamAcrossAndroidTransports() {
        val stream = share("audio/mpeg").setDataAndType(first, "audio/mpeg")
            .putExtra(Intent.EXTRA_STREAM, first)
            .apply { clipData = ClipData.newRawUri("same song", first) }
        val clip = share("application/ogg").apply { clipData = ClipData.newRawUri("song", second) }
        val migratedStream = share("audio/mpeg").putExtra(Intent.EXTRA_STREAM, first)
            .apply { clipData = ClipData.newRawUri("framework stream", first) }
        val data = share("audio/mpeg").putExtra(Intent.EXTRA_STREAM, first).setDataAndType(first, "audio/mpeg")
            .apply { clipData = ClipData.newPlainText("share label", "song") }

        assertThat(SharedAudio.uri(stream)).isEqualTo(first)
        assertThat(SharedAudio.uri(clip)).isEqualTo(second)
        assertThat(SharedAudio.uri(migratedStream)).isEqualTo(first)
        assertThat(SharedAudio.uri(data)).isEqualTo(first)
    }

    @Test
    fun aDeliveredExtraOnlyShareCannotReuseAnExistingGrant() {
        val delivered = share("audio/mpeg").putExtra(Intent.EXTRA_STREAM, first)

        assertThat(SharedAudio.uri(delivered)).isNull()
    }

    @Test
    fun rejectsMissingGrantWrongTypeMultipleUrisAndMalformedStreams() {
        val valid = share("audio/mpeg").setDataAndType(first, "audio/mpeg").putExtra(Intent.EXTRA_STREAM, first)
        val rejected = listOf(
            Intent(valid).apply { flags = 0 },
            Intent(valid).setType("text/plain"),
            Intent(valid).setType(null),
            Intent(valid).apply { clipData = ClipData.newRawUri("different song", second) },
            Intent(valid).setDataAndType(null, "audio/mpeg")
                .apply { clipData = ClipData.newPlainText("unrelated clip", "song") },
            share("audio/mpeg").setDataAndType(Uri.parse("file:///sdcard/song.mp3"), "audio/mpeg"),
            share("audio/mpeg").setDataAndType(Uri.parse("content:///missing-authority"), "audio/mpeg"),
            Intent(valid).putExtra(Intent.EXTRA_STREAM, "content://com.example.files/malformed"),
            Intent(valid).putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(first, second)),
        )
        for (intent in rejected) {
            assertThat(SharedAudio.uri(intent)).describedAs(intent.toString()).isNull()
        }
    }

    @Test
    fun providerAudioAndUnspecifiedMimeTypesAreAllowedAfterCheckingTheGrant() {
        for (type in listOf("audio/mpeg", "application/ogg", "application/octet-stream", null)) {
            assertThat(SharedAudio.validate(first, { it == first }) { type }).isEqualTo(first)
        }
    }

    @Test
    fun knownNonAudioProviderFailuresAndUnusableGrantsAreRejected() {
        assertThat(SharedAudio.validate(first, { true }) { "text/plain" }).isNull()
        assertThat(SharedAudio.validate(first, { true }) { throw SecurityException() }).isNull()

        var typeWasQueried = false
        assertThat(SharedAudio.validate(first, { false }) { typeWasQueried = true; "audio/mpeg" }).isNull()
        assertThat(typeWasQueried).isFalse()
        assertThat(SharedAudio.validate(Uri.parse("content:///missing-authority"), { true }) { "audio/mpeg" }).isNull()
    }

    private fun share(type: String) = Intent(Intent.ACTION_SEND).setType(type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
