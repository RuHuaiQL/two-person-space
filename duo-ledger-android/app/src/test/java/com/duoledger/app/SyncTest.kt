package com.duoledger.app

import android.app.Application
import com.duoledger.app.data.*
import com.duoledger.app.sync.EventSyncManager
import com.google.gson.Gson
import kotlinx.coroutines.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncTest {
    private val server = MockWebServer()
    private val user = UserProfile("a", "alpha", "A", "shared")
    private val owner = EventOwner(user.id, user.spaceId)
    private val gson = Gson()
    private lateinit var store: PendingEventStore
    private lateinit var manager: EventSyncManager
    private lateinit var session: SessionStore
    private lateinit var api: DuoLedgerApi

    @Before fun prepare() {
        val context = RuntimeEnvironment.getApplication()
        store = PendingEventStore(context)
        session = SessionStore(context, store)
        server.start()
        session.baseUrl = server.url("/").toString()
        session.saveTokenResponse(TokenResponse("old", "refresh", "bearer", user))
        api = DuoLedgerApi(session)
        manager = EventSyncManager(context, store, api, session)
    }

    @After fun close() {
        server.shutdown()
        store.close()
    }

    private fun event(id: String, text: String = "支付10元") =
        LocalEventRecord(id, "notification", "com.tencent.mm", null, text, "2026-12-14T12:00:00+08:00", "PENDING")

    private fun success(ids: List<String>): MockResponse {
        val results = ids.map { RawEventResult(it, "r-$it", "parsed") }
        return MockResponse().setBody(gson.toJson(RawEventBatchResponse(results)))
    }

    @Test fun concurrentFlushesDrainMultipleBatchesOnceForCurrentOwner() = runBlocking {
        repeat(55) { store.enqueue(owner, event("id$it")) }
        val other = EventOwner("b", "shared")
        store.enqueue(other, event("other"))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val batch = gson.fromJson(request.body.readUtf8(), RawEventBatchRequest::class.java)
                return success(batch.events.map { it.clientEventId })
            }
        }
        val results = List(3) { async { manager.flushQueueNow() } }.awaitAll()
        assertEquals(55, results.sumOf { it.uploaded })
        assertEquals(2, server.requestCount)
        assertEquals(0, store.countPending(owner))
        assertEquals(1, store.countPending(other))
    }

    @Test fun permanentFailureOnlyIsolatesInvalidRowAndLegacyOtpIsNeverPosted() = runBlocking {
        store.enqueue(owner, event("otp", "本次支付10元，验证码123456"))
        store.enqueue(owner, event("bad"))
        store.enqueue(owner, event("good"))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                if (body.contains("123456")) return MockResponse().setResponseCode(500)
                if (body.contains("bad")) return MockResponse().setResponseCode(422)
                return success(listOf("good"))
            }
        }
        assertEquals(1, manager.flushQueueNow().uploaded)
        assertEquals(2, store.countRejected(owner))
        assertEquals(0, store.countPending(owner))
        assertEquals(3, server.requestCount)
    }

    @Test fun transientFailureAndMissingReceiptPreserveEventId() = runBlocking {
        store.enqueue(owner, event("one"))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(success(emptyList()))
        server.enqueue(success(listOf("one")))
        repeat(2) {
            assertTrue(manager.flushQueueNow().retry)
            assertEquals("one", store.getUnsynced(owner).single().clientEventId)
        }
        assertEquals(1, manager.flushQueueNow().uploaded)
        assertEquals(0, store.countPending(owner))
    }

    @Test fun simultaneousUnauthorizedResponsesRefreshOnlyOnce() = runBlocking {
        val login = requireNotNull(session.currentSession)
        val refreshes = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/v1/auth/refresh") {
                    refreshes.incrementAndGet()
                    return MockResponse().setBody(gson.toJson(TokenResponse("fresh", "refresh", "bearer", user)))
                }
                if (request.getHeader("Authorization") == "Bearer old") return MockResponse().setResponseCode(401)
                return success(emptyList())
            }
        }
        List(4) { async { api.postRawEventsBatch(emptyList(), login) } }.awaitAll()
        assertEquals(1, refreshes.get())
        assertEquals("fresh", session.tokenFor(login))
    }

    @Test fun loggedOutOrStaleSessionCannotUpload() = runBlocking {
        val old = requireNotNull(session.currentSession)
        store.enqueue(owner, event("one"))
        session.clearSession()
        assertFalse(manager.flushQueueNow().retry)
        session.saveTokenResponse(TokenResponse("new", "r", "bearer", user.copy(id = "b")))
        assertEquals(0, manager.flushQueueNow().uploaded)
        val error = runCatching { api.postRawEventsBatch(emptyList(), old) }.exceptionOrNull()
        assertTrue(error is ApiException && error.code == 401)
        assertEquals(0, server.requestCount)
        assertEquals(1, store.countPending(owner))
    }
}
