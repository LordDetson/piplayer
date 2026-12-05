package io.github.lorddetson.piplayer.userdata

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import androidx.room3.withWriteTransaction
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.settings.LyricsOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Entity(
    tableName = "track_lyrics_offset",
    foreignKeys = [ForeignKey(
        entity = TrackIdentityEntity::class,
        parentColumns = ["id"],
        childColumns = ["identity_id"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class TrackLyricsOffset(
    @PrimaryKey @ColumnInfo(name = "identity_id") val identityId: Long,
    @ColumnInfo(name = "offset_ms") val offsetMs: Int,
)

@Dao
interface TrackLyricsOffsetDao {
    @Query(
        "SELECT o.offset_ms FROM track_lyrics_offset o JOIN track_identity i ON i.id = o.identity_id " +
            "WHERE i.content_key = :key AND i.start_ms = 0",
    )
    fun observe(key: ByteArray): Flow<Int?>

    @Query("SELECT offset_ms FROM track_lyrics_offset WHERE identity_id = :identityId")
    suspend fun offset(identityId: Long): Int?

    @Upsert
    suspend fun save(offset: TrackLyricsOffset)

    @Query("DELETE FROM track_lyrics_offset WHERE identity_id = :identityId")
    suspend fun remove(identityId: Long)
}

/** The offset follows the whole-file identity, even when the file has yet to be indexed. */
internal class TrackLyricsOffsets(
    private val database: UserDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val offsets = database.trackLyricsOffsets()

    fun observe(contentKey: String): Flow<Int> =
        offsets.observe(Hex.bytes(contentKey)).map(LyricsOffset::read).distinctUntilChanged()

    suspend fun adjust(contentKey: String, delta: Int?) = database.withWriteTransaction {
        val identities = database.identities()
        val key = Hex.bytes(contentKey)
        val id = identities.idOfKey(key)
        val current = id?.let { offsets.offset(it) }
        val updated = LyricsOffset.adjust(LyricsOffset.read(current), delta)
        if (updated == 0) {
            if (id == null || current == null) return@withWriteTransaction
            offsets.remove(id)
        } else {
            if (updated == current) return@withWriteTransaction
            val now = clock()
            val holder = id ?: identities.add(
                TrackIdentityEntity(
                    contentKey = key, durationMs = null, recordingMbid = null,
                    hintVolumeName = null, hintRelativePath = null, hintDisplayName = null, hintSize = null,
                    createdAt = now, missingSince = now,
                ),
            )
            offsets.save(TrackLyricsOffset(holder, updated))
        }
        database.user().countChange()
    }
}
