package io.github.lorddetson.piplayer.playback

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderGrants
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsFolderUriTest {

    @Test
    fun aBareTreeAndItsDocumentsHaveDifferentGrantLifetimes() {
        val tree = DocumentsContract.buildTreeDocumentUri(STORAGE, "ABCD-1234:Music/Rock")
        val file = DocumentsContract.buildDocumentUriUsingTree(tree, "ABCD-1234:Music/Rock/Track.flac")
        val direct = DocumentsContract.buildDocumentUri(STORAGE, "ABCD-1234:Music/Rock/Track.flac")

        assertThat(tree.isBareDocumentTree()).isTrue()
        assertThat(file.isBareDocumentTree()).isFalse()
        assertThat(direct.isBareDocumentTree()).isFalse()
        val parsed = checkNotNull(LyricsFolderGrants.localTree(tree))
        assertThat(parsed.folder.volume).isEqualTo("abcd-1234")
        assertThat(parsed.folder.segments).containsExactly("Music", "Rock")
        assertThat(LyricsFolderGrants.localTree(file)).isNull()
    }

    @Test
    fun onlyLocalStorageProviderTreesWithValidPathsAreEligibleForLyrics() {
        val downloads = DocumentsContract.buildTreeDocumentUri("com.android.providers.downloads.documents", "raw:/Music")
        val traversal = DocumentsContract.buildTreeDocumentUri(STORAGE, "primary:Music/../Other")

        assertThat(downloads.isBareDocumentTree()).isTrue()
        assertThat(LyricsFolderGrants.localTree(downloads)).isNull()
        assertThat(LyricsFolderGrants.localTree(traversal)).isNull()
        assertThat(LyricsFolderGrants.localTree(Uri.parse("file:///tree/primary%3AMusic"))).isNull()
    }

    private companion object {
        const val STORAGE = "com.android.externalstorage.documents"
    }
}
