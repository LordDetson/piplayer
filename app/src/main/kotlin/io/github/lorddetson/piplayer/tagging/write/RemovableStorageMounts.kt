package io.github.lorddetson.piplayer.tagging.write

/** Proves the two Android mounts of one public volume using this process's mount table. */
internal class RemovableStorageMounts(uuid: String, mountInfo: String) {
    private val devices = devicePair(uuid, mountInfo)

    fun sameFile(expectedDevice: Long, expectedInode: Long, device: Long, inode: Long): Boolean =
        expectedInode == inode && (expectedDevice == device || otherDevice(expectedDevice) == device)

    fun otherDevice(device: Long): Long? = devices?.let { (upper, lower) ->
        when (device) {
            upper -> lower
            lower -> upper
            else -> null
        }
    }

    private data class Mount(val major: Long, val minor: Long, val type: String, val source: String) {
        // Linux's st_dev encoding for the kernel's 12-bit major and 20-bit minor values.
        val device: Long get() = (major shl 8) or (minor and 0xff) or ((minor and 0xfff00) shl 12)
    }

    private companion object {
        val UUID = Regex("[0-9A-Fa-f]+(?:-[0-9A-Fa-f]+)+")
        val PUBLIC_FILESYSTEMS = setOf("vfat", "exfat")

        fun devicePair(uuid: String, mountInfo: String): Pair<Long, Long>? {
            if (!UUID.matches(uuid)) return null
            val rows = mountInfo.lineSequence().map { it.split(' ') }.filter {
                it.getOrNull(4)?.substringAfterLast('/')?.equals(uuid, ignoreCase = true) == true
            }.toList()
            val upper = rows.singleOrNull { it[4].substringBeforeLast('/') == "/storage" }?.let(::parse) ?: return null
            val lower = rows.singleOrNull { it[4].substringBeforeLast('/') == "/mnt/media_rw" }?.let(::parse) ?: return null
            if (upper.type != "fuse" || upper.source != "/dev/fuse" || upper.major != 0L) return null
            if (lower.type !in PUBLIC_FILESYSTEMS || lower.major == 0L ||
                lower.source != "/dev/block/vold/public:${lower.major},${lower.minor}"
            ) return null
            return upper.device to lower.device
        }

        fun parse(fields: List<String>): Mount? {
            if (fields[3] != "/") return null
            val separator = fields.indexOf("-")
            if (separator < 6 || fields.size != separator + 4) return null
            val pair = fields[2].split(':')
            if (pair.size != 2 || pair.any { it.isEmpty() || it.any { digit -> digit !in '0'..'9' } }) return null
            val major = pair[0].toLongOrNull()?.takeIf { it <= 0xfff } ?: return null
            val minor = pair[1].toLongOrNull()?.takeIf { it <= 0xfffff } ?: return null
            return Mount(major, minor, fields[separator + 1], fields[separator + 2])
        }
    }
}
