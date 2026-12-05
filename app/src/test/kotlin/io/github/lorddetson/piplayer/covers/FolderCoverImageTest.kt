package io.github.lorddetson.piplayer.covers

import java.io.File
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FolderCoverImageTest {
    @TempDir lateinit var dir: File

    @Test
    fun `export reloads a cached JPEG whose header is valid but whose image cannot be decoded`() = runBlocking<Unit> {
        val source = CoverStep.Caa(CoverRelease("11111111-1111-4111-8111-111111111111"))
        val size = CoverSizes.STEPS.last()
        val cache = CoverDiskCache(dir)
        val header = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)
        val jpeg = header + byteArrayOf(30, 42, 0xff.toByte(), 0xd9.toByte())
        cache.write("${source.key}@$size", header)
        var loads = 0
        val codec = object : ImageCodec<String> {
            override fun encode(image: String) = jpeg
            override fun decode(bytes: ByteArray, size: Int) = if (bytes.contentEquals(jpeg)) "cover" else null
            override fun weight(image: String) = 1L
            override fun isEncoded(bytes: ByteArray) = bytes.take(3) == header.take(3)
        }
        val loader = CoverLoader(
            plan = { listOf(source) },
            sources = CoverSources { _, _ -> loads++; "cover" },
            codec = codec,
            disk = cache,
            memoryWeight = 1_000,
        )

        assertThat(loader.encodedForExport(CoverRequest.Album("a"), size)).isEqualTo(jpeg)
        assertThat(loads).isEqualTo(1)
    }
}
