package io.github.lorddetson.piplayer.userdata

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.withWriteTransaction

/** A selected decision at the point the user starts applying a batch. Write permission is never persisted here. */
@Entity(tableName = "tag_apply_item", primaryKeys = ["plan_id", "file_id"], indices = [Index(value = ["write_id"], unique = true)])
data class TagApplyItem(
    @ColumnInfo(name = "plan_id") val planId: String,
    @ColumnInfo(name = "file_id") val fileId: Long,
    @ColumnInfo(name = "content_key") val contentKey: String,
    @ColumnInfo(name = "decision_id") val decisionId: Long,
    @ColumnInfo(name = "volume_name") val volumeName: String,
    @ColumnInfo(name = "relative_path") val relativePath: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "write_id") val writeId: Long? = null,
    val result: String = "queued",
)

@Entity(tableName = "tag_apply_progress")
data class TagApplyProgress(
    @PrimaryKey @ColumnInfo(name = "plan_id") val planId: String,
    val written: Int,
)

internal class TagApplyQueue(private val database: UserDatabase) {
    private val dao get() = database.tagApplyQueue()

    suspend fun save(items: List<TagApplyItem>) {
        val plan = items.firstOrNull()?.planId ?: return
        require(plan.isNotBlank() && items.all { it.planId == plan && it.result == "queued" && it.writeId == null })
        dao.insert(items)
    }

    suspend fun finish(item: TagApplyItem, result: String): Boolean {
        require(result in setOf("written", "skipped", "failed"))
        if (result == "written") return database.withWriteTransaction { complete(item) }
        return dao.finish(item.planId, item.fileId, result) == 1
    }

    /** Called inside the transaction that verifies the journal entry. */
    suspend fun recordVerifiedWrite(writeId: Long) {
        dao.queuedForWrite(writeId)?.let { check(complete(it)) }
    }

    private suspend fun complete(item: TagApplyItem): Boolean {
        if (dao.deleteQueued(item.planId, item.fileId) != 1) return false
        dao.incrementWritten(item.planId)
        return true
    }

    suspend fun remaining(planId: String): List<TagApplyItem> = dao.remaining(planId)

    suspend fun results(planId: String): Map<String, Int> = dao.counts(planId).associate { it.result to it.count }

    suspend fun markStarted(planId: String) = dao.markStarted(planId)

    suspend fun hasStartedWorkRemaining(): Boolean = dao.startedPlansRemaining().isNotEmpty()

    suspend fun startedPlansRemaining(): Set<String> = dao.startedPlansRemaining().toSet()
}

data class TagApplyCount(val result: String, val count: Int)

@Dao
interface TagApplyDao {
    @Insert
    suspend fun insert(items: List<TagApplyItem>)

    @Query("SELECT * FROM tag_apply_item WHERE plan_id = :planId AND result = 'queued' ORDER BY file_id")
    suspend fun remaining(planId: String): List<TagApplyItem>

    @Query("SELECT * FROM tag_apply_item WHERE plan_id = :planId AND file_id = :fileId")
    suspend fun item(planId: String, fileId: Long): TagApplyItem?

    @Query(
        "UPDATE tag_apply_item SET write_id = :writeId " +
            "WHERE plan_id = :planId AND file_id = :fileId AND result = 'queued' AND write_id IS NULL",
    )
    suspend fun attachWrite(planId: String, fileId: Long, writeId: Long): Int

    @Query(
        "UPDATE tag_apply_item SET write_id = NULL " +
            "WHERE plan_id = :planId AND file_id = :fileId AND result = 'queued' AND write_id = :writeId",
    )
    suspend fun detachWrite(planId: String, fileId: Long, writeId: Long): Int

    @Query("SELECT * FROM tag_apply_item WHERE write_id = :writeId AND result = 'queued'")
    suspend fun queuedForWrite(writeId: Long): TagApplyItem?

    @Query("DELETE FROM tag_apply_item WHERE plan_id = :planId AND file_id = :fileId AND result = 'queued'")
    suspend fun deleteQueued(planId: String, fileId: Long): Int

    @Query(
        "INSERT INTO tag_apply_progress (plan_id, written) VALUES (:planId, 1) " +
            "ON CONFLICT(plan_id) DO UPDATE SET written = written + 1",
    )
    suspend fun incrementWritten(planId: String)

    @Query("INSERT OR IGNORE INTO tag_apply_progress (plan_id, written) VALUES (:planId, 0)")
    suspend fun markStarted(planId: String)

    @Query(
        "SELECT DISTINCT item.plan_id FROM tag_apply_item AS item LEFT JOIN tag_apply_progress AS progress " +
            "ON item.plan_id = progress.plan_id WHERE item.result = 'queued' " +
            "AND (progress.plan_id IS NOT NULL OR item.write_id IS NOT NULL)",
    )
    suspend fun startedPlansRemaining(): List<String>

    @Query("UPDATE tag_apply_item SET result = :result WHERE plan_id = :planId AND file_id = :fileId AND result = 'queued'")
    suspend fun finish(planId: String, fileId: Long, result: String): Int

    @Query(
        "SELECT result, SUM(count) AS count FROM (" +
            "SELECT result, COUNT(*) AS count FROM tag_apply_item WHERE plan_id = :planId GROUP BY result " +
            "UNION ALL SELECT 'written' AS result, written AS count FROM tag_apply_progress WHERE plan_id = :planId" +
            ") GROUP BY result",
    )
    suspend fun counts(planId: String): List<TagApplyCount>
}
