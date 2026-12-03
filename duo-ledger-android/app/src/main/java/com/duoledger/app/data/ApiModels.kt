package com.duoledger.app.data

import com.google.gson.annotations.SerializedName

data class HealthResponse(
    val status: String,
    val version: String
)

data class LoginRequest(
    val username: String,
    val password: String,
    @SerializedName("device_name") val deviceName: String? = null
)

data class RefreshRequest(
    @SerializedName("refresh_token") val refreshToken: String
)

data class UserProfile(
    val id: String,
    val username: String,
    @SerializedName("display_name") val displayName: String,
    @SerializedName("space_id") val spaceId: String
)

data class TokenResponse(
    @SerializedName("access_token") val accessToken: String,
    @SerializedName("refresh_token") val refreshToken: String,
    @SerializedName("token_type") val tokenType: String,
    val user: UserProfile
)

data class MeResponse(
    val user: UserProfile,
    @SerializedName("space_members") val spaceMembers: List<UserProfile>
)

data class RawEventCreate(
    @SerializedName("client_event_id") val clientEventId: String,
    @SerializedName("source_type") val sourceType: String, // "notification" | "sms"
    @SerializedName("package_name") val packageName: String? = null,
    val sender: String? = null,
    @SerializedName("raw_text") val rawText: String,
    @SerializedName("captured_at") val capturedAt: String
)

data class RawEventBatchRequest(
    val events: List<RawEventCreate>
)

data class RawEventResult(
    @SerializedName("client_event_id") val clientEventId: String,
    @SerializedName("raw_event_id") val rawEventId: String,
    @SerializedName("parse_status") val parseStatus: String,
    val transaction: TransactionDto? = null
)

data class RawEventBatchResponse(
    val results: List<RawEventResult>
)

data class CategoryDto(
    val id: String,
    val name: String,
    val direction: String,
    val icon: String? = null,
    val color: String? = null,
    @SerializedName("is_system") val isSystem: Boolean = false
)

data class TransactionDto(
    val id: String,
    @SerializedName("user_id") val userId: String,
    @SerializedName("user_display_name") val userDisplayName: String,
    @SerializedName("amount_cents") val amountCents: Long,
    val currency: String = "CNY",
    val direction: String,
    @SerializedName("category_id") val categoryId: String? = null,
    @SerializedName("category_name") val categoryName: String? = null,
    val merchant: String? = null,
    @SerializedName("account_name") val accountName: String? = null,
    @SerializedName("card_last4") val cardLast4: String? = null,
    @SerializedName("source_channels") val sourceChannels: List<String> = emptyList(),
    @SerializedName("classify_source") val classifySource: String? = null,
    val note: String? = null,
    @SerializedName("is_manual") val isManual: Boolean = false,
    @SerializedName("is_ignored") val isIgnored: Boolean = false,
    @SerializedName("occurred_at") val occurredAt: String,
    @SerializedName("created_at") val createdAt: String? = null
)

data class TransactionListResponse(
    val items: List<TransactionDto>,
    val total: Int,
    val page: Int,
    @SerializedName("page_size") val pageSize: Int
)

data class ManualTransactionCreate(
    @SerializedName("amount_cents") val amountCents: Long,
    val direction: String,
    @SerializedName("category_id") val categoryId: String? = null,
    val merchant: String? = null,
    @SerializedName("account_name") val accountName: String = "现金",
    val note: String? = null,
    @SerializedName("occurred_at") val occurredAt: String
)

data class TransactionPatch(
    val direction: String? = null,
    @SerializedName("category_id") val categoryId: String? = null,
    val merchant: String? = null,
    val note: String? = null,
    @SerializedName("is_ignored") val isIgnored: Boolean? = null
)

data class MemberStatDto(
    @SerializedName("user_id") val userId: String,
    @SerializedName("display_name") val displayName: String,
    @SerializedName("expense_cents") val expenseCents: Long,
    @SerializedName("income_cents") val incomeCents: Long,
    val count: Int
)

data class CategoryStatDto(
    @SerializedName("category_id") val categoryId: String? = null,
    @SerializedName("category_name") val categoryName: String,
    @SerializedName("expense_cents") val expenseCents: Long,
    val ratio: Float,
    val count: Int
)

data class StatsSummaryDto(
    @SerializedName("total_expense_cents") val totalExpenseCents: Long,
    @SerializedName("total_income_cents") val totalIncomeCents: Long,
    @SerializedName("net_cents") val netCents: Long,
    @SerializedName("transaction_count") val transactionCount: Int,
    @SerializedName("by_member") val byMember: List<MemberStatDto> = emptyList(),
    @SerializedName("by_category") val byCategory: List<CategoryStatDto> = emptyList()
)

data class TrendPointDto(
    val period: String,
    @SerializedName("expense_cents") val expenseCents: Long,
    @SerializedName("income_cents") val incomeCents: Long
)

data class StatsTrendDto(
    val granularity: String,
    val points: List<TrendPointDto> = emptyList()
)
