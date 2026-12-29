package com.mg4.control.cloudsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * One persisted 1 Hz telemetry sample awaiting batch upload to the self-hosted server.
 */
data class QueuedPoint(
    val id: Long,
    val tsMs: Long,
    val payloadJson: String,
)

/**
 * Crash-safe SQLite WAL FIFO queue holding up to [MAX_ROWS] (~27 h at 1 Hz) offline samples.
 */
class CloudSyncQueue(
    context: Context,
    dbName: String = DB_NAME,
) : SQLiteOpenHelper(context.applicationContext, dbName, null, DB_VERSION) {

    @Volatile private var insertsSinceTrim = 0

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_QUEUE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts_ms INTEGER NOT NULL,
                payload_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cloud_queue_ts ON $TABLE_QUEUE (ts_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Schema v1 only; preserve data if upgraded later.
    }

    fun enqueue(tsMs: Long, payloadJson: String, maxRows: Int = MAX_ROWS): Long {
        val db = writableDatabase
        val values = ContentValues(2).apply {
            put("ts_ms", tsMs)
            put("payload_json", payloadJson)
        }
        val rowId = db.insert(TABLE_QUEUE, null, values)
        insertsSinceTrim++
        if (insertsSinceTrim >= TRIM_EVERY_INSERTS) {
            insertsSinceTrim = 0
            trimTo(maxRows)
        }
        return rowId
    }

    fun trimTo(maxRows: Int) {
        val db = writableDatabase
        val total = count()
        val excess = total - maxRows
        if (excess > 0) {
            db.execSQL(
                "DELETE FROM $TABLE_QUEUE WHERE id IN (SELECT id FROM $TABLE_QUEUE ORDER BY id ASC LIMIT ?)",
                arrayOf(excess),
            )
        }
    }

    fun peekBatch(limit: Int = DEFAULT_BATCH_LIMIT): List<QueuedPoint> {
        val safeLimit = limit.coerceIn(1, 500)
        val out = ArrayList<QueuedPoint>()
        readableDatabase.rawQuery(
            "SELECT id, ts_ms, payload_json FROM $TABLE_QUEUE ORDER BY id ASC LIMIT ?",
            arrayOf(safeLimit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    QueuedPoint(
                        id = cursor.getLong(0),
                        tsMs = cursor.getLong(1),
                        payloadJson = cursor.getString(2),
                    ),
                )
            }
        }
        return out
    }

    fun deleteUpTo(maxId: Long): Int =
        writableDatabase.delete(TABLE_QUEUE, "id <= ?", arrayOf(maxId.toString()))

    fun count(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM $TABLE_QUEUE", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun clear() {
        writableDatabase.delete(TABLE_QUEUE, null, null)
    }

    companion object {
        const val DB_NAME = "mg4_cloud_sync_queue.db"
        private const val DB_VERSION = 1
        private const val TABLE_QUEUE = "queue"
        const val MAX_ROWS = 100_000
        const val DEFAULT_BATCH_LIMIT = 180
        private const val TRIM_EVERY_INSERTS = 100
    }
}
