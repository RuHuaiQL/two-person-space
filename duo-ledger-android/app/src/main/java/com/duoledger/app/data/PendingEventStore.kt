package com.duoledger.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class LocalEventRecord(
    val clientEventId: String,
    val sourceType: String,
    val packageName: String?,
    val sender: String?,
    val rawText: String,
    val capturedAt: String,
    val syncStatus: String, // PENDING | SYNCED | FAILED
    val serverParseStatus: String? = null,
    val errorMessage: String? = null
) {
    fun toApiPayload(): RawEventCreate = RawEventCreate(
        clientEventId = clientEventId,
        sourceType = sourceType,
        packageName = packageName,
        sender = sender,
        rawText = rawText,
        capturedAt = capturedAt
    )
}

class PendingEventStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "duoledger_local.db", null, 2) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.rawQuery("PRAGMA busy_timeout = 5000", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE pending_events (
                client_event_id TEXT PRIMARY KEY,
                source_type TEXT NOT NULL,
                package_name TEXT,
                sender TEXT,
                raw_text TEXT NOT NULL,
                captured_at TEXT NOT NULL,
                sync_status TEXT NOT NULL DEFAULT 'PENDING',
                server_parse_status TEXT,
                error_message TEXT,
                created_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_pending_status ON pending_events(sync_status, created_ms)")
        createKvTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createKvTable(db)
        }
    }

    private fun createKvTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS app_kv (
                k TEXT PRIMARY KEY,
                v TEXT
            )
            """.trimIndent()
        )
    }

    // ---- 跨进程安全 KV 读写（供主 UI 进程与 :monitor 监听进程共享登录态、规则与诊断状态） ----

    @Synchronized
    fun getKv(key: String): String? {
        readableDatabase.rawQuery(
            "SELECT v FROM app_kv WHERE k = ?",
            arrayOf(key)
        ).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }

    @Synchronized
    fun putKv(key: String, value: String?) {
        if (value == null) {
            writableDatabase.delete("app_kv", "k = ?", arrayOf(key))
            return
        }
        val values = ContentValues().apply {
            put("k", key)
            put("v", value)
        }
        writableDatabase.insertWithOnConflict(
            "app_kv",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun putKvBatch(entries: Map<String, String?>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((k, v) in entries) {
                if (v == null) {
                    db.delete("app_kv", "k = ?", arrayOf(k))
                } else {
                    val values = ContentValues().apply {
                        put("k", k)
                        put("v", v)
                    }
                    db.insertWithOnConflict("app_kv", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- 离线事件队列读写 ----

    @Synchronized
    fun enqueue(event: LocalEventRecord) {
        val values = ContentValues().apply {
            put("client_event_id", event.clientEventId)
            put("source_type", event.sourceType)
            put("package_name", event.packageName)
            put("sender", event.sender)
            put("raw_text", event.rawText)
            put("captured_at", event.capturedAt)
            put("sync_status", STATUS_PENDING)
            put("created_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            "pending_events",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        pruneOldSynced()
    }

    @Synchronized
    fun getUnsynced(limit: Int = 50): List<LocalEventRecord> {
        val list = mutableListOf<LocalEventRecord>()
        readableDatabase.rawQuery(
            """
            SELECT client_event_id, source_type, package_name, sender, raw_text,
                   captured_at, sync_status, server_parse_status, error_message
            FROM pending_events
            WHERE sync_status IN ('PENDING', 'FAILED')
            ORDER BY created_ms ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    LocalEventRecord(
                        clientEventId = c.getString(0),
                        sourceType = c.getString(1),
                        packageName = c.getString(2),
                        sender = c.getString(3),
                        rawText = c.getString(4),
                        capturedAt = c.getString(5),
                        syncStatus = c.getString(6),
                        serverParseStatus = c.getString(7),
                        errorMessage = c.getString(8)
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun getRecentLogs(limit: Int = 30): List<LocalEventRecord> {
        val list = mutableListOf<LocalEventRecord>()
        readableDatabase.rawQuery(
            """
            SELECT client_event_id, source_type, package_name, sender, raw_text,
                   captured_at, sync_status, server_parse_status, error_message
            FROM pending_events
            ORDER BY created_ms DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    LocalEventRecord(
                        clientEventId = c.getString(0),
                        sourceType = c.getString(1),
                        packageName = c.getString(2),
                        sender = c.getString(3),
                        rawText = c.getString(4),
                        capturedAt = c.getString(5),
                        syncStatus = c.getString(6),
                        serverParseStatus = c.getString(7),
                        errorMessage = c.getString(8)
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun countPending(): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM pending_events WHERE sync_status IN ('PENDING', 'FAILED')",
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun markSynced(clientEventId: String, parseStatus: String) {
        val values = ContentValues().apply {
            put("sync_status", STATUS_SYNCED)
            put("server_parse_status", parseStatus)
            putNull("error_message")
        }
        writableDatabase.update(
            "pending_events",
            values,
            "client_event_id = ?",
            arrayOf(clientEventId)
        )
    }

    @Synchronized
    fun markFailed(clientEventId: String, error: String) {
        val values = ContentValues().apply {
            put("sync_status", STATUS_FAILED)
            put("error_message", error.take(200))
        }
        writableDatabase.update(
            "pending_events",
            values,
            "client_event_id = ?",
            arrayOf(clientEventId)
        )
    }

    private fun pruneOldSynced() {
        writableDatabase.execSQL(
            """
            DELETE FROM pending_events
            WHERE sync_status = 'SYNCED'
              AND client_event_id NOT IN (
                  SELECT client_event_id FROM pending_events
                  ORDER BY created_ms DESC LIMIT 120
              )
            """.trimIndent()
        )
    }

    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_SYNCED = "SYNCED"
        const val STATUS_FAILED = "FAILED"
    }
}
