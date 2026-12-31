package com.duoledger.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

data class EventOwner(val userId: String, val spaceId: String)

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
    SQLiteOpenHelper(context.applicationContext, "duoledger_local.db", null, 3) {
    val revision = MutableStateFlow(0L)
    private fun changed() = revision.update { it + 1 }

    init { setWriteAheadLoggingEnabled(true) }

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
        addOwnership(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createKvTable(db)
        if (oldVersion < 3) addOwnership(db)
    }

    private fun addOwnership(db: SQLiteDatabase) {
        // v18 could collect while logged out. A token at upgrade time cannot prove row ownership.
        db.execSQL("ALTER TABLE pending_events ADD COLUMN owner_user_id TEXT")
        db.execSQL("ALTER TABLE pending_events ADD COLUMN space_id TEXT")
        db.execSQL("CREATE INDEX idx_owner_pending ON pending_events(owner_user_id,space_id,sync_status,created_ms)")
        db.execSQL("DELETE FROM app_kv WHERE k GLOB 'monitor_*'")
        // Never offer another account the prior login's unconfirmed data.
        db.execSQL("""INSERT OR IGNORE INTO app_kv(k,v)
            SELECT 'legacy_profile',v FROM app_kv WHERE k='user_profile'
            AND EXISTS (SELECT 1 FROM pending_events WHERE $UNSENT)""")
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

    fun getKv(key: String): String? {
        readableDatabase.rawQuery(
            "SELECT v FROM app_kv WHERE k = ?",
            arrayOf(key)
        ).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }

    fun putKv(key: String, value: String?) = putKvBatch(mapOf(key to value))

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

    fun enqueue(owner: EventOwner, event: LocalEventRecord) {
        val values = ContentValues().apply {
            put("client_event_id", event.clientEventId)
            put("source_type", event.sourceType)
            put("package_name", event.packageName)
            put("sender", event.sender)
            put("raw_text", event.rawText)
            put("captured_at", event.capturedAt)
            put("sync_status", STATUS_PENDING)
            put("created_ms", System.currentTimeMillis())
            put("owner_user_id", owner.userId)
            put("space_id", owner.spaceId)
        }
        writableDatabase.insertOrThrow("pending_events", null, values)
        changed()
    }

    private fun canClaim(owner: EventOwner): Boolean {
        val profile = getKv("legacy_profile") ?: return true
        return runCatching {
            val user = JSONObject(profile)
            user.getString("id") == owner.userId && user.getString("space_id") == owner.spaceId
        }.getOrDefault(false)
    }

    fun countLegacy(owner: EventOwner): Int = if (canClaim(owner)) {
        count("owner_user_id IS NULL AND space_id IS NULL AND $UNSENT", emptyArray())
    } else 0

    fun claimLegacy(owner: EventOwner) {
        require(canClaim(owner)) { "旧记录归属不匹配" }
        val values = ContentValues().apply {
            put("owner_user_id", owner.userId)
            put("space_id", owner.spaceId)
        }
        writableDatabase.update("pending_events", values, "owner_user_id IS NULL AND space_id IS NULL AND $UNSENT", null)
        changed()
    }

    fun getUnsynced(owner: EventOwner, limit: Int = 50) = records(owner, true, limit)
    fun getRecentLogs(owner: EventOwner, limit: Int = 20) = records(owner, false, limit)

    private fun records(owner: EventOwner, pending: Boolean, limit: Int): List<LocalEventRecord> {
        val list = mutableListOf<LocalEventRecord>()
        val filter = if (pending) "AND $UNSENT" else ""
        val order = if (pending) "ASC" else "DESC"
        readableDatabase.rawQuery(
            """SELECT client_event_id, source_type, package_name, sender, raw_text,
               captured_at, sync_status, server_parse_status, error_message
               FROM pending_events WHERE $OWNED $filter ORDER BY created_ms $order, rowid $order LIMIT ?""",
            arrayOf(owner.userId, owner.spaceId, limit.toString())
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

    private fun count(where: String, args: Array<String>): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM pending_events WHERE $where", args)
            .use { it.moveToFirst(); it.getInt(0) }

    fun countPending(owner: EventOwner) = count("$OWNED AND $UNSENT", arrayOf(owner.userId, owner.spaceId))
    fun countRejected(owner: EventOwner) = count("$OWNED AND sync_status='REJECTED'", arrayOf(owner.userId, owner.spaceId))

    fun mark(owner: EventOwner, id: String, status: String, parseStatus: String? = null, error: String? = null) {
        val values = ContentValues().apply {
            put("sync_status", status)
            put("server_parse_status", parseStatus)
            put("error_message", error?.take(80))
        }
        writableDatabase.update("pending_events", values, "$OWNED AND client_event_id=? AND $UNSENT",
            arrayOf(owner.userId, owner.spaceId, id))
        changed()
    }

    fun pruneSynced(owner: EventOwner) {
        writableDatabase.execSQL(
            """DELETE FROM pending_events WHERE $OWNED AND sync_status='SYNCED'
               AND (created_ms < ? OR rowid NOT IN (SELECT rowid FROM pending_events
                   WHERE $OWNED AND sync_status='SYNCED' ORDER BY created_ms DESC LIMIT 30))""",
            arrayOf(owner.userId, owner.spaceId, System.currentTimeMillis() - 7 * 86400000L, owner.userId, owner.spaceId)
        )
    }

    companion object {
        private const val OWNED = "owner_user_id=? AND space_id=?"
        private const val UNSENT = "sync_status IN ('PENDING','FAILED')"
        const val STATUS_REJECTED = "REJECTED"
        const val STATUS_PENDING = "PENDING"
        const val STATUS_SYNCED = "SYNCED"
        const val STATUS_FAILED = "FAILED"
    }
}
