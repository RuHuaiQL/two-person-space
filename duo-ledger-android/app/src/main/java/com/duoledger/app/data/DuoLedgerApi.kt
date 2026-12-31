package com.duoledger.app.data

import android.os.Build
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, override val message: String) : IOException(message)

class DuoLedgerApi(private val sessionStore: SessionStore) {
    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun health(): HealthResponse = request(
        method = "GET",
        path = "/api/v1/health",
        auth = false,
        parse = { gson.fromJson(it, HealthResponse::class.java) }
    )

    suspend fun login(username: String, password: String): TokenResponse {
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val body = gson.toJson(LoginRequest(username, password, deviceName))
        val res = request(
            method = "POST",
            path = "/api/v1/auth/login",
            jsonBody = body,
            auth = false,
            parse = { gson.fromJson(it, TokenResponse::class.java) }
        )
        sessionStore.saveTokenResponse(res)
        return res
    }

    suspend fun me(): MeResponse = request(
        method = "GET",
        path = "/api/v1/auth/me",
        parse = { gson.fromJson(it, MeResponse::class.java) }
    )

    suspend fun getCategories(): List<CategoryDto> = request(
        method = "GET",
        path = "/api/v1/ledger/categories",
        parse = {
            val type = object : TypeToken<List<CategoryDto>>() {}.type
            gson.fromJson(it, type)
        }
    )

    suspend fun getTransactions(
        startDate: String? = null,
        endDate: String? = null,
        userId: String? = null,
        page: Int = 1,
        pageSize: Int = 50
    ): TransactionListResponse = request(
        method = "GET",
        path = "/api/v1/ledger/transactions",
        query = buildMap {
            if (!startDate.isNullOrBlank()) put("start_date", startDate)
            if (!endDate.isNullOrBlank()) put("end_date", endDate)
            if (!userId.isNullOrBlank()) put("user_id", userId)
            put("page", page.toString())
            put("page_size", pageSize.toString())
        },
        parse = { gson.fromJson(it, TransactionListResponse::class.java) }
    )

    suspend fun getSummary(
        startDate: String,
        endDate: String,
        userId: String? = null
    ): StatsSummaryDto = request(
        method = "GET",
        path = "/api/v1/ledger/stats/summary",
        query = buildMap {
            put("start_date", startDate)
            put("end_date", endDate)
            if (!userId.isNullOrBlank()) put("user_id", userId)
        },
        parse = { gson.fromJson(it, StatsSummaryDto::class.java) }
    )

    suspend fun getTrend(
        granularity: String,
        startDate: String,
        endDate: String,
        userId: String? = null
    ): StatsTrendDto = request(
        method = "GET",
        path = "/api/v1/ledger/stats/trend",
        query = buildMap {
            put("granularity", granularity)
            put("start_date", startDate)
            put("end_date", endDate)
            if (!userId.isNullOrBlank()) put("user_id", userId)
        },
        parse = { gson.fromJson(it, StatsTrendDto::class.java) }
    )

    suspend fun createManualTransaction(payload: ManualTransactionCreate): TransactionDto = request(
        method = "POST",
        path = "/api/v1/ledger/transactions",
        jsonBody = gson.toJson(payload),
        parse = { gson.fromJson(it, TransactionDto::class.java) }
    )

    suspend fun patchTransaction(id: String, patch: TransactionPatch): TransactionDto = request(
        method = "PATCH",
        path = "/api/v1/ledger/transactions/$id",
        jsonBody = gson.toJson(patch),
        parse = { gson.fromJson(it, TransactionDto::class.java) }
    )

    /**
     * 优先调用 DELETE 物理删除；若线上后端尚未升级（返回 405），自动降级为软删除（is_ignored = true）
     */
    suspend fun deleteTransaction(id: String): Boolean {
        return try {
            request(
                method = "DELETE",
                path = "/api/v1/ledger/transactions/$id",
                parse = { Unit }
            )
            true
        } catch (e: ApiException) {
            if (e.code == 405) {
                patchTransaction(id, TransactionPatch(isIgnored = true))
                false
            } else {
                throw e
            }
        }
    }

    suspend fun postRawEvent(event: RawEventCreate): RawEventResult = request(
        method = "POST",
        path = "/api/v1/ledger/events",
        jsonBody = gson.toJson(event),
        parse = { gson.fromJson(it, RawEventResult::class.java) }
    )

    suspend fun postRawEventsBatch(events: List<RawEventCreate>, session: LoginSession): RawEventBatchResponse = request(
        session = session,
        method = "POST",
        path = "/api/v1/ledger/events/batch",
        jsonBody = gson.toJson(RawEventBatchRequest(events)),
        parse = { gson.fromJson(it, RawEventBatchResponse::class.java) }
    )

    suspend fun putMusicNowPlaying(payload: MusicNowPlayingUpsert, session: LoginSession): MusicNowPlayingReportResultDto = request(
        session = session,
        method = "PUT",
        path = "/api/v1/music/now-playing",
        jsonBody = gson.toJson(payload),
        parse = { gson.fromJson(it, MusicNowPlayingReportResultDto::class.java) }
    )

    suspend fun getMusicNowPlaying(): MusicNowPlayingListDto = request(
        method = "GET",
        path = "/api/v1/music/now-playing",
        parse = { gson.fromJson(it, MusicNowPlayingListDto::class.java) }
    )

    suspend fun getMusicHistory(
        userId: String? = null,
        page: Int = 1,
        pageSize: Int = 20
    ): MusicHistoryListDto = request(
        method = "GET",
        path = "/api/v1/music/history",
        query = buildMap {
            if (!userId.isNullOrBlank()) put("user_id", userId)
            put("page", page.toString())
            put("page_size", pageSize.toString())
        },
        parse = { gson.fromJson(it, MusicHistoryListDto::class.java) }
    )

    suspend fun getMusicSettings(): MusicSettingsDto = request(
        method = "GET",
        path = "/api/v1/music/settings",
        parse = { gson.fromJson(it, MusicSettingsDto::class.java) }
    )

    suspend fun patchMusicSettings(patch: MusicSettingsPatch): MusicSettingsDto = request(
        method = "PATCH",
        path = "/api/v1/music/settings",
        jsonBody = gson.toJson(patch),
        parse = { gson.fromJson(it, MusicSettingsDto::class.java) }
    )

    private val refreshLock = Any()
    private fun tryRefreshBlocking(session: LoginSession, previous: String): Boolean = synchronized(refreshLock) {
        val current = sessionStore.tokenFor(session) ?: return false
        if (current != previous) return true
        val refresh = sessionStore.refreshFor(session) ?: return false
        val url = "${sessionStore.baseUrl}/api/v1/auth/refresh"
        val req = Request.Builder()
            .url(url)
            .post(gson.toJson(RefreshRequest(refresh)).toRequestBody(jsonMedia))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) return false
            if (!resp.isSuccessful) throw IOException("refresh HTTP ${resp.code}")
            val text = resp.body?.string() ?: throw IOException("刷新响应为空")
            sessionStore.saveTokenResponse(gson.fromJson(text, TokenResponse::class.java), session)
        }
    }

    private suspend fun <T> request(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        auth: Boolean = true,
        retryOn401: Boolean = true,
        session: LoginSession? = sessionStore.currentSession,
        parse: (String) -> T
    ): T = withContext(Dispatchers.IO) {
        val urlBuilder = "${sessionStore.baseUrl}$path".toHttpUrl().newBuilder()
        query.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

        val reqBuilder = Request.Builder().url(urlBuilder.build())
        val token = if (auth) session?.let(sessionStore::tokenFor) ?: throw ApiException(401, "会话已失效") else null
        if (token != null) reqBuilder.header("Authorization", "Bearer $token")

        val body = jsonBody?.toRequestBody(jsonMedia)
        when (method) {
            "GET" -> reqBuilder.get()
            "POST" -> reqBuilder.post(body ?: "".toRequestBody(jsonMedia))
            "PUT" -> reqBuilder.put(body ?: "".toRequestBody(jsonMedia))
            "PATCH" -> reqBuilder.patch(body ?: "".toRequestBody(jsonMedia))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.method(method, body)
        }

        val response = client.newCall(reqBuilder.build()).execute()
        if (response.code == 401 && token != null && session != null && retryOn401) {
            response.close()
            if (tryRefreshBlocking(session, token)) {
                return@withContext request(method, path, query, jsonBody, auth, false, session, parse)
            }
            throw ApiException(401, "请重新登录")
        }
        response.use { resp ->
            if (auth && sessionStore.currentSession !== session) throw ApiException(401, "会话已切换")
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiException(resp.code, "HTTP ${resp.code}")
            }
            parse(respText)
        }
    }
}
