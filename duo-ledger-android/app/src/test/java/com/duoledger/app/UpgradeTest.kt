package com.duoledger.app

import android.app.Application
import android.content.Context
import com.duoledger.app.data.*
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpgradeTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val user = UserProfile("a", "first", "A", "space")
    private val owner = EventOwner("a", "space")

    private fun installV18(loggedIn: Boolean) {
        context.openOrCreateDatabase("duoledger_local.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE pending_events (client_event_id TEXT PRIMARY KEY,source_type TEXT NOT NULL,
               package_name TEXT,sender TEXT,raw_text TEXT NOT NULL,captured_at TEXT NOT NULL,
               sync_status TEXT NOT NULL DEFAULT 'PENDING',server_parse_status TEXT,error_message TEXT,created_ms INTEGER NOT NULL)""")
            db.execSQL("CREATE INDEX idx_pending_status ON pending_events(sync_status,created_ms)")
            db.execSQL("CREATE TABLE app_kv(k TEXT PRIMARY KEY, v TEXT)")
            db.execSQL("INSERT INTO app_kv VALUES ('session_migrated_v2', '1'),('keep_alive_enabled','1'),('music_capture_enabled','0')")
            if (loggedIn) {
                db.execSQL("INSERT INTO app_kv VALUES ('access_token','access'),('refresh_token','refresh'),('user_profile',?)",
                    arrayOf(Gson().toJson(user)))
            }
            listOf("PENDING", "FAILED", "SYNCED").forEachIndexed { i, status ->
                db.execSQL("""INSERT INTO pending_events(client_event_id,source_type,raw_text,captured_at,sync_status,created_ms)
                    VALUES(?, 'sms', '消费18.80元', '2026-12-14T12:00:00+08:00', ?, ?)""", arrayOf("id$i", status, i))
            }
            db.version = 2
        }
    }

    @Test fun v18UpgradePreservesSessionSettingsIdsAndDoesNotGuessOwner() {
        installV18(true)
        PendingEventStore(context).use { store ->
            val session = SessionStore(context, store)
            val login = requireNotNull(session.currentSession)
            assertEquals(3, store.readableDatabase.version)
            assertEquals(user, session.currentUser)
            assertEquals("access", session.tokenFor(login))
            assertEquals("refresh", session.refreshFor(login))
            assertTrue(session.keepAliveEnabled)
            assertFalse(session.musicCaptureEnabled)
            assertEquals(2, store.countLegacy(owner))
            val other = EventOwner("b", "space")
            assertEquals(0, store.countLegacy(other))
            assertTrue(runCatching { store.claimLegacy(other) }.isFailure)
            assertTrue(store.getUnsynced(owner).isEmpty())
            store.claimLegacy(owner)
        }
        PendingEventStore(context).use { store ->
            assertEquals(0, store.countLegacy(owner))
            assertEquals(listOf("id0", "id1"), store.getUnsynced(owner).map { it.clientEventId })
            assertEquals(listOf("PENDING", "FAILED"), store.getUnsynced(owner).map { it.syncStatus })
            assertTrue(store.getUnsynced(owner).all { it.rawText == "消费18.80元" })
            assertTrue(store.getRecentLogs(EventOwner("b", "space")).isEmpty())
            assertTrue(store.getRecentLogs(EventOwner("a", "other")).isEmpty())
        }
    }

    @Test fun noAccountOnUpgradeDoesNotLeakOnNextLogin() {
        installV18(false)
        PendingEventStore(context).use { store ->
            val session = SessionStore(context, store)
            assertFalse(session.isLoggedIn())
            session.saveTokenResponse(TokenResponse("a", "r", "bearer", user))
            assertEquals(2, store.countLegacy(owner))
            assertEquals(0, store.countPending(owner))
        }
    }

    @Test fun logoutInvalidatesRefreshAndLateFailuresCannotUndoSuccess() {
        installV18(true)
        PendingEventStore(context).use { store ->
            val session = SessionStore(context, store)
            val old = requireNotNull(session.currentSession)
            session.clearSession()
            assertFalse(session.saveTokenResponse(TokenResponse("old", "r", "bearer", user), old))
            assertFalse(session.isLoggedIn())
            session.saveTokenResponse(TokenResponse("new", "r2", "bearer", user))
            assertFalse(session.saveTokenResponse(TokenResponse("old", "r", "bearer", user), old))
            assertNull(session.tokenFor(old))
            store.claimLegacy(owner)
            store.mark(owner, "id0", "SYNCED", "parsed")
            store.mark(owner, "id0", "FAILED")
            assertEquals(listOf("id1"), store.getUnsynced(owner).map { it.clientEventId })
        }
    }
}
