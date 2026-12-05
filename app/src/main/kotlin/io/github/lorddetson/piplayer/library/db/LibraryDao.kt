package io.github.lorddetson.piplayer.library.db

import androidx.room3.Dao
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.Transaction
import androidx.room3.Upsert
import io.github.lorddetson.piplayer.library.sync.StoredFile
import io.github.lorddetson.piplayer.library.tagpass.DurationSource
import io.github.lorddetson.piplayer.library.tagpass.PassFile
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.tagging.contentkey.DurationCheck
import io.github.lorddetson.piplayer.tagging.contentkey.DurationPlan
import java.util.UUID

internal const val INDEXED_GAIN_COLUMNS = "rg.track_gain_db AS gain_trackGainDb, rg.track_peak AS gain_trackPeak, " +
    "rg.album_gain_db AS gain_albumGainDb, rg.album_peak AS gain_albumPeak"
internal const val INDEXED_GAIN_JOIN = " LEFT JOIN track rg ON rg.file_id = f.id AND rg.start_ms = 0"

/** A song as lists show it, with the file ID of PiPlayer and the ID of the media index. */
data class SongRow(
    val fileId: Long,
    val mediaStoreId: Long,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val albumKey: String? = null,
    @Embedded(prefix = "gain_") val indexedGain: IndexedReplayGain? = null,
)

data class IndexedReplayGainRow(
    val fileId: Long,
    @Embedded(prefix = "gain_") val indexedGain: IndexedReplayGain?,
)

@Dao
interface LibraryDao {

    @Query("SELECT * FROM volume_sync_state")
    suspend fun volumes(): List<VolumeSyncStateEntity>

    @Upsert
    suspend fun saveVolume(state: VolumeSyncStateEntity)

    @Query("DELETE FROM volume_sync_state WHERE volume_name = :volume")
    suspend fun forgetVolume(volume: String)

    @Query(
        "SELECT id AS fileId, media_store_id AS mediaStoreId, relative_path AS relativePath, " +
            "display_name AS displayName FROM audio_file WHERE volume_name = :volume",
    )
    suspend fun storedFiles(volume: String): List<StoredFile>

    /** The highest row ID in use, or 0; new files take the next ones, which bulk inserts need to know up front. */
    @Query("SELECT COALESCE(MAX(id), 0) FROM audio_file")
    suspend fun lastFileId(): Long

    /** Whether the library holds any file; a first sync, or the first after a rebuild, finds it empty. */
    @Query("SELECT EXISTS (SELECT 1 FROM audio_file)")
    suspend fun hasFiles(): Boolean

    @Query("DELETE FROM audio_file WHERE id IN (:fileIds)")
    suspend fun deleteFiles(fileIds: List<Long>)

    @Query("DELETE FROM media_index_entry WHERE file_id IN (:fileIds)")
    suspend fun deleteEntries(fileIds: List<Long>)

    @Query("DELETE FROM track_display WHERE file_id IN (:fileIds)")
    suspend fun deleteDisplays(fileIds: List<Long>)

    @Query("DELETE FROM display_artist WHERE file_id IN (:fileIds)")
    suspend fun deleteDisplayArtists(fileIds: List<Long>)

    @Query("DELETE FROM display_genre WHERE file_id IN (:fileIds)")
    suspend fun deleteDisplayGenres(fileIds: List<Long>)

    /** Every folder that holds a file, with its volume. */
    @Query("SELECT DISTINCT volume_name AS volume, relative_path AS relativePath FROM audio_file")
    suspend fun folders(): List<FolderKey>

    /** Every folder with each rule its files carry; a folder whose files differ comes once per rule. */
    @Query("SELECT DISTINCT volume_name AS volume, relative_path AS relativePath, folder_rule AS rule FROM audio_file")
    suspend fun folderRules(): List<FolderRuleRow>

    @Query("UPDATE audio_file SET folder_rule = :rule WHERE volume_name = :volume AND relative_path = :relativePath")
    suspend fun setFolderRule(volume: String, relativePath: String, rule: Int)

    /** The user database's `rules_counter` the folder rules were last applied at (docs/library.md §3.1). */
    @Query("SELECT COALESCE((SELECT mirrored_rules_counter FROM library_meta WHERE id = 1), 0)")
    suspend fun mirroredRulesCounter(): Long

    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter) VALUES (1, :counter) " +
            "ON CONFLICT(id) DO UPDATE SET mirrored_rules_counter = :counter",
    )
    suspend fun setMirroredRulesCounter(counter: Long)

    /** The user database's `change_counter` at which the decided values were last mirrored (TI §10.3); 0 before. */
    @Query("SELECT COALESCE((SELECT mirrored_change_counter FROM library_meta WHERE id = 1), 0)")
    suspend fun mirroredChangeCounter(): Long

    @Query(
        "INSERT INTO library_meta (id, mirrored_change_counter) VALUES (1, :counter) " +
            "ON CONFLICT(id) DO UPDATE SET mirrored_change_counter = :counter",
    )
    suspend fun setMirroredChangeCounter(counter: Long)

    @Query("SELECT * FROM audio_file")
    suspend fun files(): List<AudioFileEntity>

    /** One file, for its details (docs/library.md §18); null when there is no such file. */
    @Query("SELECT * FROM audio_file WHERE id = :fileId")
    suspend fun file(fileId: Long): AudioFileEntity?

    /** The media index's values of one file (docs/library.md §18.2). */
    @Query("SELECT * FROM media_index_entry WHERE file_id = :fileId")
    suspend fun entry(fileId: Long): MediaIndexEntryEntity?

    /** The metadata badge of one file's display row (TI §6, §10.1); null without a display row. */
    @Query("SELECT badge_state FROM track_display WHERE file_id = :fileId")
    suspend fun badgeState(fileId: Long): Int?

    /** The first track of one file, as the tag pass read it (docs/library.md §18.2). */
    @Query("SELECT * FROM track WHERE file_id = :fileId ORDER BY start_ms LIMIT 1")
    suspend fun trackOf(fileId: Long): TrackEntity?

    /** The tracks of [fileIds] (at most `MirrorDao.CHUNK` at once), each file's by their start. */
    @Query("SELECT * FROM track WHERE file_id IN (:fileIds) ORDER BY file_id, start_ms")
    suspend fun tracksOf(fileIds: List<Long>): List<TrackEntity>

    /** Null when there is no such file. */
    @Query("SELECT unsafe_count FROM audio_file WHERE id = :fileId")
    suspend fun unsafeCount(fileId: Long): Int?

    @Query("UPDATE audio_file SET unsafe_count = :count WHERE id = :fileId")
    suspend fun setUnsafeCount(fileId: Long, count: Int)

    @Query("SELECT * FROM outside_file WHERE uri = :uri")
    suspend fun outsideFile(uri: String): OutsideFileEntity?

    @Upsert
    suspend fun saveOutsideFile(file: OutsideFileEntity)

    @Query("DELETE FROM outside_file WHERE uri = :uri")
    suspend fun forgetOutsideFile(uri: String)

    @Query("SELECT * FROM media_index_entry")
    suspend fun entries(): List<MediaIndexEntryEntity>

    @Query("SELECT * FROM track_display")
    suspend fun displays(): List<TrackDisplayEntity>

    @Insert
    suspend fun addTrack(track: TrackEntity): Long

    @Query("SELECT * FROM track")
    suspend fun tracks(): List<TrackEntity>

    @Query("SELECT COALESCE((SELECT display_version FROM library_meta WHERE id = 1), 0)")
    suspend fun displayVersion(): Int

    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter, display_version) VALUES (1, 0, :version) " +
            "ON CONFLICT(id) DO UPDATE SET display_version = :version",
    )
    suspend fun setDisplayVersion(version: Int)

    /** The collation the sort keys were made by (docs/library.md §11.1), or null before the first sync. */
    @Query("SELECT collation FROM library_meta WHERE id = 1")
    suspend fun collation(): String?

    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter, collation) VALUES (1, 0, :collation) " +
            "ON CONFLICT(id) DO UPDATE SET collation = :collation",
    )
    suspend fun setCollation(collation: String)

    /** What the tag pass found in a file. */
    @Query(
        "UPDATE audio_file SET tag_pass_at = :at, reader_version = :readerVersion, tag_failure = NULL, format = :format, " +
            "codec = :codec, sample_rate = :sampleRate, bit_depth = :bitDepth, channels = :channels, bitrate = :bitrate, " +
            "tag_encoding = :tagEncoding, embedded_cover_present = :coverPresent, embedded_cover_bytes = :coverBytes, " +
            "tag_length_ms = :tagLengthMs WHERE id = :fileId",
    )
    suspend fun markRead(
        fileId: Long,
        at: Long,
        readerVersion: Int,
        format: String?,
        codec: String?,
        sampleRate: Int?,
        bitDepth: Int?,
        channels: Int?,
        bitrate: Int?,
        tagEncoding: String?,
        coverPresent: Boolean,
        coverBytes: Long?,
        tagLengthMs: Long?,
    )

    /** The read files whose legacy fields hold text above ASCII: those a change of the legacy encoding may change. */
    @Query("SELECT id FROM audio_file WHERE tag_encoding IS NOT NULL AND tag_pass_at IS NOT NULL ORDER BY id")
    suspend fun legacyFileIds(): List<Long>

    @Query("SELECT id FROM audio_file WHERE content_key IN (:keys) AND tag_encoding IS NOT NULL AND tag_pass_at IS NOT NULL ORDER BY id")
    suspend fun legacyFileIdsOf(keys: List<String>): List<Long>

    /** What decoding [fileIds] again needs: their raw tags as read, their track key and their place (docs/library.md §5.7). */
    @Query(
        "SELECT f.id AS fileId, f.tag_encoding AS tagEncoding, f.volume_name AS volume, f.relative_path AS relativePath, " +
            "t.raw_tags_json AS rawTagsJson, t.track_key AS trackKey, f.content_key AS contentKey " +
            "FROM audio_file f JOIN track t ON t.file_id = f.id AND t.start_ms = 0 " +
            "WHERE f.id IN (:fileIds) AND f.tag_encoding IS NOT NULL AND f.tag_pass_at IS NOT NULL",
    )
    suspend fun legacyTracksOf(fileIds: List<Long>): List<LegacyTrackRow>

    @Query("UPDATE audio_file SET tag_encoding = :tagEncoding WHERE id = :fileId")
    suspend fun setTagEncoding(fileId: Long, tagEncoding: String?)

    /** The tracks the pass has read in [volume], with what the display needs of their files. */
    @Query("$READ_FILES WHERE f.volume_name = :volume AND f.tag_pass_at IS NOT NULL")
    suspend fun readFilesIn(volume: String): List<ReadFileRow>

    @Query("$READ_FILES WHERE f.tag_pass_at IS NOT NULL")
    suspend fun readFiles(): List<ReadFileRow>

    @Query("$READ_FILES WHERE f.tag_pass_at IS NOT NULL AND f.id IN (:fileIds)")
    suspend fun readFilesOf(fileIds: List<Long>): List<ReadFileRow>

    @Query(INDEX_INPUTS)
    suspend fun indexInputs(): List<IndexInputRow>

    @Query("$INDEX_INPUTS WHERE f.id IN (:fileIds)")
    suspend fun indexInputsOf(fileIds: List<Long>): List<IndexInputRow>

    @Query("DELETE FROM track_artist WHERE track_id IN (SELECT id FROM track WHERE file_id IN (:fileIds))")
    suspend fun deleteTrackArtists(fileIds: List<Long>)

    @Query("DELETE FROM track_genre WHERE track_id IN (SELECT id FROM track WHERE file_id IN (:fileIds))")
    suspend fun deleteTrackGenres(fileIds: List<Long>)

    @Query("DELETE FROM track WHERE file_id IN (:fileIds)")
    suspend fun deleteTracks(fileIds: List<Long>)

    /**
     * What the tag pass still has to read: the files of a lower reader version, those no version has settled yet, in list
     * order with the kinds that lists hide last; not those in excluded folders or marked unsafe (docs/library.md §5).
     */
    @Query(
        "SELECT f.id AS fileId, f.media_store_id AS mediaStoreId, f.volume_name AS volume, f.display_name AS displayName, " +
            "f.size, f.mtime, f.tag_pass_at AS tagPassAt FROM audio_file f LEFT JOIN track_display d ON d.file_id = f.id " +
            "WHERE (f.reader_version IS NULL OR f.reader_version < :readerVersion) AND f.unsafe_count < :unsafeCount " +
            "AND f.folder_rule != 2 " +
            "ORDER BY (f.is_ringtone OR f.is_notification OR f.is_alarm OR f.recording), d.title_sort, f.id",
    )
    suspend fun unreadFiles(readerVersion: Int, unsafeCount: Int): List<PassFile>

    /** The current size and modification time and place of [fileIds]. */
    @Query("SELECT id, size, mtime, volume_name AS volume, relative_path AS relativePath, duration_ms AS durationMs, duration_source AS durationSource, tag_pass_at AS tagPassAt FROM audio_file WHERE id IN (:fileIds)")
    suspend fun fileStates(fileIds: List<Long>): List<FileState>

    @Query("UPDATE audio_file SET size = :size, mtime = :mtime WHERE id = :fileId")
    suspend fun setVerifiedWriteStamp(fileId: Long, size: Long, mtime: Long)

    /** The content key of a file a read has just measured, and what is stored of its length (docs/library.md §7.1). */
    @Query("UPDATE audio_file SET content_key = :key, duration_ms = :durationMs, duration_source = :source WHERE id = :fileId")
    suspend fun setContent(fileId: Long, key: String, durationMs: Long?, source: String)

    @Query("UPDATE audio_file SET duration_ms = :durationMs, duration_source = :source WHERE id = :fileId")
    suspend fun setDuration(fileId: Long, durationMs: Long?, source: String)

    /** The lengths the walks have still to settle, in the order of the tag pass (docs/library.md §7.2). */
    @Query(
        "SELECT f.id AS fileId, f.media_store_id AS mediaStoreId, f.volume_name AS volume, f.display_name AS displayName, " +
            "f.size, f.mtime, f.duration_ms AS durationMs, f.duration_source AS durationSource " +
            "FROM audio_file f LEFT JOIN track_display d ON d.file_id = f.id " +
            "WHERE f.duration_source IN ('${DurationSource.PENDING_WALK}', '${DurationSource.PENDING_FLAC_END}') " +
            "AND f.unsafe_count < :unsafeCount AND f.folder_rule != 2 " +
            "ORDER BY (f.is_ringtone OR f.is_notification OR f.is_alarm OR f.recording), d.title_sort, f.id",
    )
    suspend fun pendingDurations(unsafeCount: Int): List<PendingDuration>

    /** The files of [volume] the tag pass tried and could not read, with the size and time they had then. */
    @Query("SELECT id AS fileId, size, mtime FROM audio_file WHERE volume_name = :volume AND tag_failure IS NOT NULL AND tag_pass_at IS NULL")
    suspend fun failedFilesIn(volume: String): List<FailedFileRow>

    @Query("UPDATE audio_file SET tag_failure = :failure, reader_version = :readerVersion WHERE id = :fileId")
    suspend fun markFailed(fileId: Long, failure: String, readerVersion: Int?)

    /** Leaves what was read in place, and has the next pass read every file again. */
    @Query("UPDATE audio_file SET reader_version = 0")
    suspend fun forgetReaderVersions()

    /** Leaves what was read in place, and has the next pass read the file again. */
    @Query("UPDATE audio_file SET reader_version = NULL WHERE id IN (:fileIds)")
    suspend fun readAgain(fileIds: List<Long>)

    @Query(
        "SELECT f.id AS fileId, f.media_store_id AS mediaStoreId, d.title, d.artist, d.album, d.duration_ms AS durationMs, " +
            "d.album_key AS albumKey, $INDEXED_GAIN_COLUMNS FROM track_display d JOIN audio_file f ON f.id = d.file_id" +
            "$INDEXED_GAIN_JOIN WHERE d.file_id IN (:fileIds)",
    )
    suspend fun songRowsOf(fileIds: List<Long>): List<SongRow>

    @Query(
        "SELECT f.id AS fileId, $INDEXED_GAIN_COLUMNS FROM audio_file f$INDEXED_GAIN_JOIN " +
            "WHERE f.media_store_id = :mediaStoreId " +
            "AND (f.volume_name = :volume OR (:volume = 'external' AND f.volume_name != 'internal')) LIMIT 2",
    )
    suspend fun indexedReplayGain(volume: String, mediaStoreId: Long): List<IndexedReplayGainRow>

    /** The songs of a list (docs/library.md §6.3), built by `LibraryLists`. */
    @RawQuery
    suspend fun listSongs(query: RoomRawQuery): List<ListSongRow>

    @RawQuery
    suspend fun albumGroups(query: RoomRawQuery): List<AlbumGroupRow>

    /** The outline of a song list for the controller tree (docs/playback.md §10.5). */
    @RawQuery
    suspend fun outlineRows(query: RoomRawQuery): List<OutlineRow>

    /** How many rows a list's query gives (docs/library.md §17.2). */
    @RawQuery
    suspend fun count(query: RoomRawQuery): Int

    /** The steps of `EXPLAIN QUERY PLAN` for a list's query (docs/library.md §17.4). */
    @RawQuery
    suspend fun queryPlan(query: RoomRawQuery): List<QueryPlanRow>

    @RawQuery
    suspend fun artistGroups(query: RoomRawQuery): List<ArtistGroupRow>

    @RawQuery
    suspend fun folderCounts(query: RoomRawQuery): List<FolderCountRow>

    /** Files with their display values, as playlists resolve and add them (docs/library.md §16), built by `PlaylistLibrary`. */
    @RawQuery
    suspend fun playlistFiles(query: RoomRawQuery): List<PlaylistFileRow>

    @Query(
        "SELECT d.file_id AS fileId, d.album_key AS albumKey, f.volume_name AS volume, f.relative_path AS relativePath " +
            "FROM track_display d JOIN audio_file f ON f.id = d.file_id WHERE d.file_id = :fileId",
    )
    suspend fun songPlace(fileId: Long): SongPlaceRow?

    @Query("SELECT * FROM display_artist WHERE file_id = :fileId ORDER BY position")
    suspend fun displayArtists(fileId: Long): List<DisplayArtistEntity>

    @Query("SELECT * FROM display_genre WHERE file_id = :fileId ORDER BY position")
    suspend fun displayGenres(fileId: Long): List<DisplayGenreEntity>

    @Query("SELECT * FROM display_genre")
    suspend fun allDisplayGenres(): List<DisplayGenreEntity>

    @Query(
        "SELECT d.file_id AS fileId, d.year, " +
            "(SELECT json_group_array(name) FROM display_artist WHERE file_id = d.file_id) AS artists, " +
            "(SELECT json_group_array(name) FROM display_genre WHERE file_id = d.file_id) AS genres, " +
            "t.file_id IS NOT NULL AS tagsRead, t.composers AS tagComposers, e.composer AS indexComposer, " +
            "m.value AS manualTags FROM track_display d JOIN audio_file f ON f.id = d.file_id " +
            "LEFT JOIN track t ON t.file_id = f.id AND t.start_ms = 0 AND f.tag_pass_at IS NOT NULL " +
            "LEFT JOIN media_index_entry e ON e.file_id = f.id " +
            "LEFT JOIN decided_mirror m ON m.file_id = f.id AND m.field = 'manual_tags' " +
            "WHERE d.file_id IN (SELECT value FROM json_each(:ids))",
    )
    suspend fun customTabTags(ids: String): List<CustomTabTagRow>

    @RawQuery
    suspend fun genreGroups(query: RoomRawQuery): List<GenreGroupRow>

    @Query("SELECT * FROM album")
    suspend fun albums(): List<AlbumEntity>

    @Query("SELECT * FROM artist")
    suspend fun artists(): List<ArtistEntity>

    @Query("SELECT * FROM genre")
    suspend fun genres(): List<GenreEntity>

    @Query("SELECT library_id FROM library_meta WHERE id = 1")
    suspend fun storedLibraryId(): String?

    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter, library_id) VALUES (1, 0, :libraryId) " +
            "ON CONFLICT(id) DO UPDATE SET library_id = COALESCE(library_id, :libraryId)",
    )
    suspend fun keepLibraryId(libraryId: String)

    /** Gives the library [libraryId]: a rebuild keeps the one it had (docs/library.md §8.5). */
    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter, library_id) VALUES (1, 0, :libraryId) " +
            "ON CONFLICT(id) DO UPDATE SET library_id = :libraryId",
    )
    suspend fun setLibraryId(libraryId: String)

    /** The ID of the library, made the first time it is asked for (docs/library.md §8.4). */
    suspend fun libraryId(): String {
        storedLibraryId()?.let { return it }
        keepLibraryId(UUID.randomUUID().toString())
        return checkNotNull(storedLibraryId())
    }

    /** The highest file ID ever given (docs/library.md §8.4). */
    @Query("SELECT COALESCE((SELECT last_file_id FROM library_meta WHERE id = 1), 0)")
    suspend fun lastGivenFileId(): Long

    @Query(
        "INSERT INTO library_meta (id, mirrored_rules_counter, last_file_id) VALUES (1, 0, :fileId) " +
            "ON CONFLICT(id) DO UPDATE SET last_file_id = MAX(last_file_id, :fileId)",
    )
    suspend fun raiseLastFileId(fileId: Long)

    /** Every file with its place: what a rebuild keeps (docs/library.md §8.5). */
    @Query(
        "SELECT id AS fileId, volume_name AS volume, relative_path AS relativePath, display_name AS displayName " +
            "FROM audio_file",
    )
    suspend fun places(): List<StoredPlace>

    /** The files whose content key is known, as the attach pass needs them (docs/library.md §8.2). */
    @Query(
        "SELECT f.id AS fileId, f.content_key AS contentKey, f.volume_name AS volume, f.relative_path AS relativePath, " +
            "f.display_name AS displayName, f.size, f.duration_ms AS durationMs, f.duration_source AS durationSource, " +
            "t.recording_mbid AS recordingMbid, f.format, t.file_id IS NOT NULL AS tagsRead FROM audio_file f " +
            "LEFT JOIN track t ON t.file_id = f.id AND t.start_ms = 0 WHERE f.content_key IS NOT NULL",
    )
    suspend fun keyedFiles(): List<KeyedFileRow>

    /**
     * The places of the files the tag pass has not read yet and will still read, at which a missing identity waits for
     * that read (TI §10.2 "An identity at Apply", docs/library.md §8.2): not tried yet, or tried with a failure that a
     * later process tries again (an empty reader version) or that a reader newer than its [readerVersion] reads again,
     * below [unsafeCount] failures and outside excluded folders, as [unreadFiles] picks them; each says whether the tag
     * pass has tried it.
     */
    @Query(
        "SELECT volume_name AS volume, relative_path AS relativePath, display_name AS displayName, " +
            "tag_failure IS NOT NULL AS tried FROM audio_file WHERE tag_pass_at IS NULL " +
            "AND (tag_failure IS NULL OR reader_version IS NULL OR reader_version < :readerVersion) " +
            "AND unsafe_count < :unsafeCount AND folder_rule != 2",
    )
    suspend fun unreadPlaces(readerVersion: Int, unsafeCount: Int): List<UnreadPlace>

    /**
     * The file [fileId] as Apply gives it an identity (TI §10.2 "An identity at Apply"), also before the tag pass has
     * read it: its place and size, its exact length or else the index's, and no tags. Its content key is the stored one,
     * empty when none is stored; Apply takes stage 0's.
     */
    @Query(
        "SELECT f.id AS fileId, COALESCE(f.content_key, '') AS contentKey, f.volume_name AS volume, " +
            "f.relative_path AS relativePath, f.display_name AS displayName, f.size, " +
            "COALESCE(f.duration_ms, e.duration_ms) AS durationMs, f.duration_source AS durationSource, " +
            "NULL AS recordingMbid, f.format, 0 AS tagsRead FROM audio_file f " +
            "LEFT JOIN media_index_entry e ON e.file_id = f.id WHERE f.id = :fileId",
    )
    suspend fun applyFile(fileId: Long): KeyedFileRow?

    @Query("$FOUND_FILES WHERE f.id = :fileId")
    suspend fun foundFile(fileId: Long): FoundFileRow?

    /** The files of [fileIds] (at most 500 at once), for track references read in chunks (docs/library.md §20.3). */
    @Query("$FOUND_FILES WHERE f.id IN (:fileIds)")
    suspend fun foundFiles(fileIds: List<Long>): List<FoundFileRow>

    @Query("$FOUND_FILES WHERE f.content_key = :contentKey")
    suspend fun foundFilesWithKey(contentKey: String): List<FoundFileRow>

    @Query("$FOUND_FILES WHERE f.volume_name = :volume AND f.relative_path = :relativePath AND f.display_name = :displayName")
    suspend fun foundFilesAt(volume: String, relativePath: String, displayName: String): List<FoundFileRow>

    @Query("SELECT media_store_id FROM audio_file WHERE id = :fileId")
    suspend fun mediaStoreIdOf(fileId: Long): Long?

    /** The file of a media index ID, for a saved queue of schema 2 (docs/playback.md §4.8). */
    @Query("SELECT id FROM audio_file WHERE media_store_id = :mediaStoreId ORDER BY id LIMIT 1")
    suspend fun fileIdOfMediaStoreId(mediaStoreId: Long): Long?

    @Query("SELECT * FROM fingerprint WHERE content_key = :contentKey")
    suspend fun fingerprint(contentKey: String): FingerprintEntity?

    @Upsert
    suspend fun saveFingerprint(fingerprint: FingerprintEntity)

    /**
     * Caches a newly [computed] fingerprint, keeping the AcoustID track ID that its content key already has (TI §3.2):
     * the key names the same audio, and a computation (re-attachment's, or one after a decoder update) does not look
     * the fingerprint up again.
     */
    @Transaction
    suspend fun saveComputedFingerprint(computed: FingerprintEntity) {
        saveFingerprint(computed.copy(acoustIdId = fingerprint(computed.contentKey)?.acoustIdId))
    }

    @Query("SELECT content_key FROM fingerprint")
    suspend fun fingerprintKeys(): List<String>

    /** Cached fingerprints older than [before] whose key no file holds; the caller keeps those of identities. */
    @Query(
        "SELECT content_key FROM fingerprint WHERE computed_at < :before " +
            "AND content_key NOT IN (SELECT content_key FROM audio_file WHERE content_key IS NOT NULL)",
    )
    suspend fun staleFingerprints(before: Long): List<String>

    @Query("DELETE FROM fingerprint WHERE content_key IN (:keys)")
    suspend fun deleteFingerprints(keys: List<String>)

    @Query("SELECT * FROM track_artist")
    suspend fun trackArtists(): List<TrackArtistEntity>

    @Query("SELECT * FROM track_genre")
    suspend fun trackGenres(): List<TrackGenreEntity>

    @Query(
        "INSERT OR IGNORE INTO album (album_key, title, album_artist, release_mbid, compilation) " +
            "VALUES (:key, :title, :albumArtist, :releaseMbid, :compilation)",
    )
    suspend fun addAlbum(key: String, title: String, albumArtist: String?, releaseMbid: String?, compilation: Boolean)

    @Query(
        "UPDATE album SET title = :title, album_artist = :albumArtist, compilation = :compilation " +
            "WHERE album_key = :key AND (title != :title OR album_artist IS NOT :albumArtist OR compilation != :compilation)",
    )
    suspend fun updateAlbum(key: String, title: String, albumArtist: String?, compilation: Boolean)

    @Query("SELECT id FROM album WHERE album_key = :key")
    suspend fun albumId(key: String): Long

    @Query("INSERT OR IGNORE INTO artist (artist_key, name, sort_name, mbid) VALUES (:key, :name, :sortName, :mbid)")
    suspend fun addArtist(key: String, name: String, sortName: String?, mbid: String?)

    @Query(
        "UPDATE artist SET name = :name, sort_name = COALESCE(:sortName, sort_name) " +
            "WHERE artist_key = :key AND (name != :name OR (:sortName IS NOT NULL AND sort_name IS NOT :sortName))",
    )
    suspend fun updateArtist(key: String, name: String, sortName: String?)

    @Query("SELECT id FROM artist WHERE artist_key = :key")
    suspend fun artistId(key: String): Long

    @Query("INSERT OR IGNORE INTO genre (genre_key, name) VALUES (:key, :name)")
    suspend fun addGenre(key: String, name: String)

    @Query("SELECT id FROM genre WHERE genre_key = :key")
    suspend fun genreId(key: String): Long

    @Insert
    suspend fun addTrackArtists(rows: List<TrackArtistEntity>)

    @Insert
    suspend fun addTrackGenres(rows: List<TrackGenreEntity>)

    @Query("DELETE FROM album WHERE id NOT IN (SELECT album_id FROM track WHERE album_id IS NOT NULL)")
    suspend fun deleteAlbumsWithoutTracks()

    @Query("DELETE FROM artist WHERE id NOT IN (SELECT artist_id FROM track_artist)")
    suspend fun deleteArtistsWithoutTracks()

    @Query("DELETE FROM genre WHERE id NOT IN (SELECT genre_id FROM track_genre)")
    suspend fun deleteGenresWithoutTracks()

    /** A file as covers need it (docs/library.md §13.1). */
    @Query("$COVER_FILES FROM audio_file f LEFT JOIN track_display d ON d.file_id = f.id WHERE f.id = :fileId")
    suspend fun coverFile(fileId: Long): CoverFileRow?

    /**
     * The song that stands for an album: the first by disc, track and file name among those with an embedded picture,
     * then the unread ones, then the rest (docs/library.md §13.1).
     */
    @Query(
        "$COVER_FILES FROM track_display d JOIN audio_file f ON f.id = d.file_id WHERE d.album_key = :albumKey " +
            "ORDER BY $BY_PICTURE, d.disc_number IS NULL, d.disc_number, d.track_number IS NULL, d.track_number, " +
            "d.file_sort, f.id LIMIT 1",
    )
    suspend fun albumCoverFile(albumKey: String): CoverFileRow?

    @Query(
        "SELECT f.volume_name AS volume, f.relative_path AS relativePath, f.display_name AS displayName, f.media_store_id AS mediaStoreId " +
            "FROM track_display d JOIN audio_file f ON f.id = d.file_id WHERE d.album_key = :albumKey ORDER BY $BY_POSITION",
    )
    suspend fun albumCoverMembers(albumKey: String): List<CoverMemberRow>

    /** Which of the albums [albumKeys] have a song whose embedded picture the tag pass found. */
    @Query(
        "SELECT DISTINCT d.album_key FROM track_display d JOIN audio_file f ON f.id = d.file_id " +
            "WHERE d.album_key IN (:albumKeys) AND f.embedded_cover_present = 1",
    )
    suspend fun albumsWithPictures(albumKeys: List<String>): List<String>

    /** An artist's first song by title, for an artist without albums. */
    @Query(
        "$COVER_FILES FROM display_artist a JOIN track_display d ON d.file_id = a.file_id JOIN audio_file f ON f.id = d.file_id " +
            "WHERE a.artist_key = :artistKey ORDER BY $BY_PICTURE, d.title_sort, f.id LIMIT 1",
    )
    suspend fun artistCoverFile(artistKey: String): CoverFileRow?

    /**
     * The decided covers of an album (TI §7.1): those of its songs by disc, track and file name that are not empty
     * (docs/library.md §13.1), as `saved_cover` IDs in decimal digits, one per song.
     */
    @Query(
        "SELECT m.value FROM track_display d JOIN audio_file f ON f.id = d.file_id " +
            "JOIN decided_mirror m ON m.file_id = d.file_id AND m.field = 'cover' " +
            "WHERE d.album_key = :albumKey AND m.value IS NOT NULL AND m.value <> '' " +
            "ORDER BY $BY_POSITION",
    )
    suspend fun albumDecidedCovers(albumKey: String): List<String>

    /** The releases of an album: those of its songs by disc, track and file name that have one (docs/library.md §13.1). */
    @Query(
        "SELECT releaseMbid, releaseGroupMbid FROM (SELECT $RELEASE AS releaseMbid, $RELEASE_GROUP AS releaseGroupMbid, " +
            "d.disc_number AS disc_number, d.track_number AS track_number, d.file_sort AS file_sort, f.id AS id " +
            "FROM track_display d JOIN audio_file f ON f.id = d.file_id WHERE d.album_key = :albumKey) " +
            "WHERE releaseMbid IS NOT NULL AND releaseMbid <> '' " +
            "ORDER BY disc_number IS NULL, disc_number, track_number IS NULL, track_number, file_sort, id",
    )
    suspend fun albumReleases(albumKey: String): List<CoverReleaseRow>

    /** Which of the albums [albumKeys] have a song with a decided cover that is not empty. */
    @Query(
        "SELECT DISTINCT d.album_key FROM track_display d JOIN decided_mirror m ON m.file_id = d.file_id AND m.field = 'cover' " +
            "WHERE d.album_key IN (:albumKeys) AND m.value IS NOT NULL AND m.value <> ''",
    )
    suspend fun albumsWithDecidedCovers(albumKeys: List<String>): List<String>

    /** Which of the albums [albumKeys] have a song with a release MBID, decided or from the tags. */
    @Query(
        "SELECT DISTINCT album_key FROM (SELECT d.album_key AS album_key, $RELEASE AS rel FROM track_display d " +
            "JOIN audio_file f ON f.id = d.file_id WHERE d.album_key IN (:albumKeys)) WHERE rel IS NOT NULL AND rel <> ''",
    )
    suspend fun albumsWithReleases(albumKeys: List<String>): List<String>
}

// A file's decided values by the stored names of DecidedField.COVER, RELEASE_MBID and RELEASE_GROUP_MBID.
private const val DECIDED_COVER = "(SELECT value FROM decided_mirror WHERE file_id = f.id AND field = 'cover')"

/** Whether the file's MusicBrainz IDs are decided: they are decided as a whole, so the tags' release no longer counts. */
private const val DECIDED_IDS = "EXISTS(SELECT 1 FROM decided_mirror WHERE file_id = f.id AND field = 'release_mbid')"

/** A file's release MBID (docs/library.md §13.1): the decided one when the IDs are decided, else the tags' of a read file. */
private const val RELEASE = "(CASE WHEN $DECIDED_IDS THEN " +
    "(SELECT value FROM decided_mirror WHERE file_id = f.id AND field = 'release_mbid') " +
    "WHEN f.tag_pass_at IS NOT NULL THEN (SELECT release_mbid FROM track WHERE file_id = f.id AND start_ms = 0) END)"

/** The release group MBID that goes with [RELEASE]. */
private const val RELEASE_GROUP = "(CASE WHEN $DECIDED_IDS THEN " +
    "(SELECT value FROM decided_mirror WHERE file_id = f.id AND field = 'release_group_mbid') " +
    "WHEN f.tag_pass_at IS NOT NULL THEN (SELECT release_group_mbid FROM track WHERE file_id = f.id AND start_ms = 0) END)"

private const val COVER_FILES = "SELECT f.id AS fileId, f.media_store_id AS mediaStoreId, f.size, f.mtime, " +
    "f.embedded_cover_present AS embedded, f.content_key AS contentKey, d.album_key AS albumKey, " +
    "f.volume_name AS volume, f.relative_path AS relativePath, f.display_name AS displayName, " +
    "$DECIDED_COVER AS decidedCover, $RELEASE AS releaseMbid, $RELEASE_GROUP AS releaseGroupMbid"

/** An album's songs by disc, track and file name. */
private const val BY_POSITION = "d.disc_number IS NULL, d.disc_number, d.track_number IS NULL, d.track_number, d.file_sort, f.id"

/** Songs whose picture the tag pass found first, then the unread ones, then those without. */
private const val BY_PICTURE =
    "CASE WHEN f.embedded_cover_present = 1 THEN 0 WHEN f.embedded_cover_present IS NULL THEN 1 ELSE 2 END"

/** A file as covers need it (docs/library.md §13.1). */
data class CoverFileRow(
    val fileId: Long,
    val mediaStoreId: Long,
    val size: Long,
    val mtime: Long,
    val embedded: Boolean?,
    val contentKey: String?,
    val albumKey: String?,
    val volume: String,
    val relativePath: String,
    val displayName: String,
    /** The `saved_cover` ID of the decided cover in decimal digits; null without one or for an empty one. */
    val decidedCover: String? = null,
    val releaseMbid: String? = null,
    val releaseGroupMbid: String? = null,
)

/** An audio file's actual volume, parent folder and name for a folder cover. */
data class CoverMemberRow(val volume: String, val relativePath: String, val displayName: String, val mediaStoreId: Long)

/** A release and its release group, as covers need them (docs/library.md §13.1). */
data class CoverReleaseRow(val releaseMbid: String, val releaseGroupMbid: String?)


/** A step of a query's plan, as `EXPLAIN QUERY PLAN` describes it. */
data class QueryPlanRow(val detail: String)

/** A row of a song list's outline: what the controller tree splits the list by (docs/playback.md §10.5). */
data class OutlineRow(
    val fileId: Long,
    val sectionKey: ByteArray? = null,
    val sectionNumber: Long? = null,
    val titleBytes: Int? = null,
    val artistBytes: Int? = null,
    val albumBytes: Int? = null,
)

/** A song of a list, with what the list groups it by. */
data class CustomTabTagRow(
    val fileId: Long,
    val year: Int?,
    val artists: String?,
    val genres: String?,
    val tagsRead: Boolean,
    val tagComposers: String?,
    val indexComposer: String?,
    val manualTags: String?,
)

data class ListSongRow(
    val fileId: Long,
    val mediaStoreId: Long,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val discNumber: Int?,
    val relativePath: String,
    /** What the row's section is found from, by the list's order (docs/library.md §11.2): a sort key or a number. */
    val sectionKey: ByteArray? = null,
    val sectionNumber: Long? = null,
    /** In Songs missing information, the chosen reasons the song has (docs/library.md §17.1); other lists select none. */
    val reasons: Int? = null,
    /** In Songs missing information, whether the song carries the Skip mark (TI §1); other lists select none. */
    val skipped: Boolean = false,
    val albumKey: String? = null,
    @Embedded(prefix = "gain_") val indexedGain: IndexedReplayGain? = null,
)

/** An album key with what its visible songs say of it. */
data class AlbumGroupRow(
    val albumKey: String,
    val title: String,
    val albumArtist: String?,
    val compilation: Boolean,
    val artist: String?,
    val oneArtist: Boolean,
    val year: Int?,
    val songs: Int,
    val titleSort: ByteArray?,
    /** The album artist's key, else the lowest artist key of the songs (docs/library.md §11.1). */
    val artistSort: ByteArray?,
)

data class ArtistGroupRow(val artistKey: String, val name: String, val songs: Int, val albums: Int, val sortKey: ByteArray?)

/** A genre with its number of visible songs and the lowest sort key of its spellings (docs/library.md §19.5). */
data class GenreGroupRow(val genreKey: String, val name: String, val songs: Int, val sortKey: ByteArray?)

data class FolderCountRow(val volume: String, val relativePath: String, val songs: Int)

data class SongPlaceRow(val fileId: Long, val albumKey: String?, val volume: String, val relativePath: String)

/** A file with its ID and place, as a rebuild keeps it (docs/library.md §8.5). */
data class StoredPlace(val fileId: Long, val volume: String, val relativePath: String, val displayName: String)

/** The place of a file the tag pass will still read, and whether it has tried the file (TI §10.2 "An identity at Apply"). */
data class UnreadPlace(val volume: String, val relativePath: String, val displayName: String, val tried: Boolean)

/** A file with its place, key, stored length and display values, as a playlist entry finds it (docs/library.md §16.2). */
data class PlaylistFileRow(
    val fileId: Long,
    val mediaStoreId: Long,
    val volume: String,
    val relativePath: String,
    val displayName: String,
    val contentKey: String?,
    val fileDurationMs: Long?,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val discNumber: Int?,
    val albumKey: String? = null,
    @Embedded(prefix = "gain_") val indexedGain: IndexedReplayGain? = null,
)

/** A file with its content key, as the attach pass reads it. */
data class KeyedFileRow(
    val fileId: Long,
    val contentKey: String,
    val volume: String,
    val relativePath: String,
    val displayName: String,
    val size: Long,
    val durationMs: Long?,
    val durationSource: String?,
    val recordingMbid: String?,
    val format: String?,
    val tagsRead: Boolean,
)

/** A file as a saved track reference is looked up: its place, key and the length lists show. */
data class FoundFileRow(
    val fileId: Long,
    val volume: String,
    val relativePath: String,
    val displayName: String,
    val contentKey: String?,
    val durationMs: Long?,
)

/** A read file with legacy text, as decoding it again needs it (docs/library.md §5.7). */
data class LegacyTrackRow(
    val fileId: Long,
    val tagEncoding: String?,
    val volume: String,
    val relativePath: String,
    val rawTagsJson: String?,
    val trackKey: String?,
    val contentKey: String?,
)

/** A file's size, modification time and place as the database holds them now. */
data class FileState(
    val id: Long,
    val size: Long,
    val mtime: Long,
    val volume: String,
    val relativePath: String,
    val durationMs: Long?,
    val durationSource: String?,
    val tagPassAt: Long? = null,
)

/** A file the tag pass could not read, by the size and modification time it kept its failure for. */
data class FailedFileRow(val fileId: Long, val size: Long, val mtime: Long)

/** A read track as the display needs it; no raw tags, because a sync may read this for every file. */
data class ReadFileRow(
    val fileId: Long,
    val title: String?,
    val artist: String?,
    val artists: String?,
    val album: String?,
    val composers: String?,
    val genres: String?,
    val recordingMbid: String?,
    val size: Long,
    val mtime: Long,
    val displayName: String,
    val relativePath: String,
    val embeddedCover: Boolean?,
    val tagLengthMs: Long?,
    val exactDurationMs: Long?,
    val albumArtist: String?,
    val releaseMbid: String?,
    val compilation: Boolean,
    val date: String?,
    val originalDate: String?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val volume: String,
    /** The sort tags, which make the sort keys (docs/library.md §11.1). */
    val titleSort: String? = null,
    val artistSort: String? = null,
    val albumSort: String? = null,
    val albumArtistSort: String? = null,
)

/** What the display needs of a file's index values. */
data class IndexInputRow(
    val fileId: Long,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val composer: String?,
    val genre: String?,
    val durationMs: Long?,
    val exactDurationMs: Long?,
    val albumArtist: String?,
    val year: Int?,
    val trackNumber: Int?,
    val volume: String,
    val relativePath: String,
    /** Whether the tag pass tried the file and could not read it. */
    val failed: Boolean,
)

/** A folder of a volume, as the media index gives its path. */
data class FolderKey(val volume: String, val relativePath: String) {
    /** The volume, `/` and the path: what routes and queue requests name the folder by (docs/library.md §6.5). */
    val key: String get() = "$volume/$relativePath"

    companion object {
        /**
         * U+10FFFF, after every character a path may hold: a folder's path and this end a range of the paths in and below
         * it.
         */
        val AFTER_PATHS: String = String(Character.toChars(Character.MAX_CODE_POINT))

        /** The folder [key] names, or null. */
        fun parse(key: String): FolderKey? {
            val slash = key.indexOf('/')
            if (slash <= 0) return null
            val path = key.substring(slash + 1)
            if (path.isNotEmpty() && !path.endsWith('/')) return null
            return FolderKey(key.substring(0, slash), path)
        }
    }
}

/** A folder with a rule its files carry. */
/** A file with a length still to settle; [durationSource] says what is left to do. */
data class PendingDuration(
    val fileId: Long,
    val mediaStoreId: Long,
    val volume: String,
    val displayName: String,
    val size: Long,
    val mtime: Long,
    val durationMs: Long?,
    val durationSource: String,
) {
    val file get() = PassFile(fileId, mediaStoreId, volume, displayName, size, mtime)

    val plan
        get() = if (durationSource == DurationSource.PENDING_FLAC_END) {
            DurationPlan(durationMs, DurationCheck.FLAC_END)
        } else {
            DurationPlan(null, DurationCheck.WALK)
        }
}

data class FolderRuleRow(val volume: String, val relativePath: String, val rule: Int)

private const val FOUND_FILES = "SELECT f.id AS fileId, f.volume_name AS volume, f.relative_path AS relativePath, " +
    "f.display_name AS displayName, f.content_key AS contentKey, COALESCE(d.duration_ms, f.duration_ms) AS durationMs " +
    "FROM audio_file f LEFT JOIN track_display d ON d.file_id = f.id"

private const val READ_FILES = "SELECT t.file_id AS fileId, t.title, t.artist, t.artists, t.album, t.composers, t.genres, " +
    "t.recording_mbid AS recordingMbid, f.size, f.mtime, f.display_name AS displayName, " +
    "f.relative_path AS relativePath, " +
    "f.embedded_cover_present AS embeddedCover, f.tag_length_ms AS tagLengthMs, f.duration_ms AS exactDurationMs, " +
    "t.album_artist AS albumArtist, t.release_mbid AS releaseMbid, t.compilation, t.date, t.original_date AS originalDate, " +
    "t.track_number AS trackNumber, t.disc_number AS discNumber, f.volume_name AS volume, " +
    "t.title_sort AS titleSort, t.artist_sort AS artistSort, t.album_sort AS albumSort, t.album_artist_sort AS albumArtistSort " +
    "FROM track t JOIN audio_file f ON f.id = t.file_id"

private const val INDEX_INPUTS = "SELECT f.id AS fileId, f.display_name AS displayName, e.title, e.artist, e.album, " +
    "e.composer, e.genre, e.duration_ms AS durationMs, f.duration_ms AS exactDurationMs, e.album_artist AS albumArtist, " +
    "e.year, e.track_number AS trackNumber, f.volume_name AS volume, f.relative_path AS relativePath, " +
    "f.tag_failure IS NOT NULL AS failed " +
    "FROM audio_file f LEFT JOIN media_index_entry e ON e.file_id = f.id"
