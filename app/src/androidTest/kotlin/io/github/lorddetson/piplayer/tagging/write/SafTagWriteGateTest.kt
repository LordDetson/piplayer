package io.github.lorddetson.piplayer.tagging.write

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderGrants
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafTagWriteGateTest {
    @Test
    fun currentAndNextBlockWritesThroughDifferentTreeUrisForTheSameFile() {
        val gate = TagWriteGate()
        val current = "primary:Documents/Album/current.mp3"
        val next = "0000-0000:Music/Album/next.mp3"
        gate.reservePlayback(document("primary:Documents", current), document("0000-0000:Music", next))

        val currentWrite = gate.tryWrite(document("home:Album", "home:Album/current.mp3"))
        val nextWrite = gate.tryWrite(document("0000-0000:Music/Album", next))
        try {
            assertThat(currentWrite).isNull()
            assertThat(nextWrite).isNull()
            requireNotNull(gate.tryWrite(document("0000-0000:Music/Album", "0000-0000:Music/Album/other.mp3"))).close()
        } finally {
            currentWrite?.close()
            nextWrite?.close()
        }
    }

    @Test
    fun aPinnedWriteChecksBothTheMediaStoreAndDocumentPlaybackAliases() {
        val gate = TagWriteGate()
        val media = "content://media/0000-0000/audio/media/18"
        val document = document("0000-0000:Music", "0000-0000:Music/Album/song.mp3")
        val next = document("0000-0000:Music/Album", "0000-0000:Music/Album/song.mp3")
        gate.reservePlayback("content://media/external/audio/media/18", null)
        assertThat(gate.tryWrite(media, document)).isNull()
        gate.reservePlayback(null, next)
        assertThat(gate.tryWrite(media, document)).isNull()
        gate.reservePlayback(null, null)
        val read = gate.beginRead(next)
        try {
            assertThat(gate.tryWrite(media, document)).isNull()
        } finally {
            read.close()
        }
        requireNotNull(gate.tryWrite(media, document)).close()
    }

    @Test
    fun aDocumentUsesOnlyTheExactDescendantOfTheSelectedVolume() {
        val tree = requireNotNull(LyricsFolderGrants.localTree(DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents", "0000-0000:Music/Test",
        )))
        val matching = requireNotNull(backgroundDocumentUri(tree, "0000-0000", "Music/Test/Sub/", "song + 1.mp3"))
        assertThat(DocumentsContract.getDocumentId(matching)).isEqualTo("0000-0000:Music/Test/Sub/song + 1.mp3")
        assertThat(backgroundDocumentUri(tree, "external_primary", "Music/Test/Sub/", "song.mp3")).isNull()
        assertThat(backgroundDocumentUri(tree, "0000-0000", "Music/Testing/", "song.mp3")).isNull()
        assertThat(backgroundDocumentUri(tree, "0000-0000", "Music/Test/", "../song.mp3")).isNull()
    }

    private fun document(tree: String, document: String): String {
        val uri = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", tree)
        return DocumentsContract.buildDocumentUriUsingTree(uri, document).toString()
    }
}
