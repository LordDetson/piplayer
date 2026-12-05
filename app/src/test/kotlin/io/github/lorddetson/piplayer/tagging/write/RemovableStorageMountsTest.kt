package io.github.lorddetson.piplayer.tagging.write

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RemovableStorageMountsTest {
    @Test
    fun `the exact removable FUSE and vold mounts share an inode in both directions`() {
        val mounts = mounts()
        assertThat(mounts.sameFile(LOWER, INODE, UPPER, INODE)).isTrue()
        assertThat(mounts.sameFile(UPPER, INODE, LOWER, INODE)).isTrue()
        assertThat(mounts.otherDevice(LOWER)).isEqualTo(UPPER)
        assertThat(mounts.otherDevice(UPPER)).isEqualTo(LOWER)
        val mixedCase = MOUNTS.replace("/storage/0000-0000", "/storage/ABCD-1234")
            .replace("/mnt/media_rw/0000-0000", "/mnt/media_rw/abcd-1234")
        assertThat(RemovableStorageMounts("ABCD-1234", mixedCase).otherDevice(LOWER)).isEqualTo(UPPER)
    }

    @Test
    fun `same device still requires the exact inode without consulting alternate mounts`() {
        val mounts = mounts("")
        assertThat(mounts.sameFile(LOWER, INODE, LOWER, INODE)).isTrue()
        assertThat(mounts.sameFile(LOWER, INODE, LOWER, INODE + 1)).isFalse()
    }

    @Test
    fun `a matching inode on an unproven device or volume is rejected`() {
        val mounts = mounts()
        assertThat(mounts.sameFile(LOWER, INODE, UPPER, INODE + 1)).isFalse()
        assertThat(mounts.sameFile(LOWER, INODE, 113, INODE)).isFalse()
        assertThat(mounts.sameFile(113, INODE, UPPER, INODE)).isFalse()
        assertThat(mounts.otherDevice(113)).isNull()
        assertThat(RemovableStorageMounts("1111-2222", MOUNTS).sameFile(LOWER, INODE, UPPER, INODE)).isFalse()
    }

    @Test
    fun `bind subroots lookalike mountpoints stacked entries and unsuitable sources cannot prove equivalence`() {
        val invalid = listOf(
            MOUNTS.replace("/ /storage/0000-0000", "/subset /storage/0000-0000"),
            MOUNTS.replace("/ /mnt/media_rw/0000-0000", "/subset /mnt/media_rw/0000-0000"),
            MOUNTS.replace("/storage/0000-0000 ", "/storage/0000-0000-extra "),
            MOUNTS.replace("/mnt/media_rw/0000-0000 ", "/mnt/media_rw/0000-0000/child "),
            MOUNTS.replace("/mnt/media_rw/0000-0000 ", "/mnt/pass_through/0/0000-0000 "),
            MOUNTS.replace("fuse /dev/fuse", "tmpfs tmpfs"),
            MOUNTS.replace("fuse /dev/fuse", "fuse /dev/not-fuse"),
            MOUNTS.replace("vfat /dev/block", "fuse /dev/block"),
            MOUNTS.replace("vfat /dev/block", "ntfs3 /dev/block"),
            MOUNTS.replace("public:253,80", "public:253,81"),
            MOUNTS.replace("253:80", "4294967549:80"),
            MOUNTS.replace("0:109", "0:4294967405"),
            MOUNTS + "\n503 73 0:209 / /storage/0000-0000 rw - fuse /dev/fuse rw",
            MOUNTS + "\n504 73 253:81 / /mnt/media_rw/0000-0000 rw - vfat /dev/block/vold/public:253,81 rw",
        )
        for (contents in invalid) {
            assertThat(mounts(contents).sameFile(LOWER, INODE, UPPER, INODE)).isFalse()
        }
    }

    private fun mounts(contents: String = MOUNTS) = RemovableStorageMounts("0000-0000", contents)

    private companion object {
        const val UPPER = 109L
        const val LOWER = 64848L
        const val INODE = 1048829L
        val MOUNTS = """
            488 77 0:109 / /storage/0000-0000 rw,nosuid,nodev,noexec,noatime master:48 - fuse /dev/fuse rw
            489 73 253:80 / /mnt/media_rw/0000-0000 rw,nosuid,nodev,noexec,relatime shared:18 - vfat /dev/block/vold/public:253,80 rw
            500 73 0:113 / /storage/1111-2222 rw,nosuid,nodev,noexec - fuse /dev/fuse rw
            501 73 253:81 / /mnt/media_rw/1111-2222 rw,nosuid,nodev,noexec - vfat /dev/block/vold/public:253,81 rw
            502 73 0:109 / /mnt/user/0/0000-0000 rw - fuse /dev/fuse rw
            503 73 253:80 / /mnt/pass_through/0/0000-0000 rw - vfat /dev/block/vold/public:253,80 rw
        """.trimIndent()
    }
}
