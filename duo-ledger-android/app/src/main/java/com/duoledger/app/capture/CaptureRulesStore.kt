package com.duoledger.app.capture

import android.content.Context
import com.duoledger.app.data.PendingEventStore
import com.duoledger.app.data.SessionStore
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class MusicRulesConfig(
    @SerializedName("trusted_packages") val trustedPackages: Map<String, String> = DEFAULT_TRUSTED_PACKAGES,
    @SerializedName("video_music_packages") val videoMusicPackages: Map<String, String> = DEFAULT_VIDEO_MUSIC_PACKAGES,
    @SerializedName("bilibili_min_duration_sec") val bilibiliMinDurationSec: Int = 45,
    @SerializedName("bilibili_dwell_sec") val bilibiliDwellSec: Int = 15,
    @SerializedName("bilibili_positive_keywords") val bilibiliPositiveKeywords: List<String> = DEFAULT_BILI_POSITIVE_KEYWORDS,
    @SerializedName("bilibili_negative_keywords") val bilibiliNegativeKeywords: List<String> = DEFAULT_BILI_NEGATIVE_KEYWORDS,
    @SerializedName("bilibili_trusted_artists") val bilibiliTrustedArtists: List<String> = emptyList()
) {
    companion object {
        val DEFAULT_TRUSTED_PACKAGES = mapOf(
            "com.netease.cloudmusic" to "netease",
            "com.kugou.android" to "kugou",
            "com.kugou.android.lite" to "kugou_lite"
        )
        val DEFAULT_VIDEO_MUSIC_PACKAGES = mapOf(
            "tv.danmaku.bili" to "bilibili",
            "tv.danmaku.bilibilihd" to "bilibili",
            "com.bilibili.app.in" to "bilibili",
            "com.bilibili.app.blue" to "bilibili"
        )
        val DEFAULT_BILI_POSITIVE_KEYWORDS = listOf(
            "百万豪装录音棚", "电台", "MV", "Live", "Live现场", "翻唱", "Cover", "纯音乐", "BGM", "OST",
            "Hi-Res", "无损", "完整版", "歌单", "单曲循环", "循环歌单", "歌词", "伴奏",
            "演唱会", "演唱", "歌会", "独唱", "原唱", "清唱",
            "Remix", "Lo-fi", "钢琴", "吉他", "演奏", "合唱", "音乐", "歌曲", "专辑", "试听"
        )
        val DEFAULT_BILI_NEGATIVE_KEYWORDS = listOf(
            "教程", "测评", "开箱", "攻略", "解说", "vlog", "日常", "实况", "试玩",
            "鬼畜", "搞笑", "相声", "小品", "番剧", "电影", "电视剧", "动漫", "短剧", "切片",
            "直播回放", "考研", "课程", "编程", "代码", "新闻", "科技", "数码", "游戏",
            "mvp", "美食", "纪录片", "手工", "绘本", "绘画", "文化素养", "穿搭", "美妆", "吃播", "探店",
            "晚排", "午排", "早排", "排位", "四跑", "四抓", "OB位", "正在直播中", "第五人格", "电竞", "直播间"
        )
    }
}

data class CaptureRulesConfig(
    val version: Int = 1,
    @SerializedName("updated_at") val updatedAt: String = "built-in",
    @SerializedName("monitored_packages") val monitoredPackages: List<String> = DEFAULT_MONITORED_PACKAGES,
    @SerializedName("wechat_pay_keywords") val wechatPayKeywords: List<String> = DEFAULT_WECHAT_PAY_KEYWORDS,
    @SerializedName("bank_sms_senders") val bankSmsSenders: List<String> = DEFAULT_BANK_SMS_SENDERS,
    @SerializedName("bank_sms_signatures") val bankSmsSignatures: List<String> = DEFAULT_BANK_SMS_SIGNATURES,
    @SerializedName("payment_keywords") val paymentKeywords: List<String> = DEFAULT_PAYMENT_KEYWORDS,
    @SerializedName("otp_keywords") val otpKeywords: List<String> = DEFAULT_OTP_KEYWORDS,
    @SerializedName("exclude_keywords") val excludeKeywords: List<String> = DEFAULT_EXCLUDE_KEYWORDS,
    @SerializedName("music_rules") val musicRules: MusicRulesConfig? = null
) {
    fun effectiveMusicRules(): MusicRulesConfig = musicRules ?: MusicRulesConfig()
    companion object {
        val DEFAULT_MONITORED_PACKAGES = listOf(
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.android.bankabc",
            "com.chinamworld.main",
            "cmb.pb",
            "com.cmbchina.ccd.pluto.cmbActivity",
            "com.fjnx.mobilebank",
            "com.yitong.fjnx.mbank"
        )
        val DEFAULT_WECHAT_PAY_KEYWORDS = listOf("微信支付", "微信支付凭证", "收款到账", "零钱通", "微信转账", "微信零钱")
        val DEFAULT_BANK_SMS_SENDERS = listOf("95599", "95533", "95555", "96336")
        val DEFAULT_BANK_SMS_SIGNATURES = listOf(
            "中国农业银行", "农业银行", "农行",
            "建设银行", "建行",
            "招商银行", "招行",
            "福建农信", "福建农村信用社"
        )
        val DEFAULT_PAYMENT_KEYWORDS = listOf(
            "付款", "支付", "消费", "支出", "扣款", "扣费", "支取", "转出", "转账",
            "收款", "收入", "入账", "存入", "转入", "工资", "退款", "还款", "提现"
        )
        val DEFAULT_OTP_KEYWORDS = listOf("验证码", "动态密码", "校验码", "登录确认")
        val DEFAULT_EXCLUDE_KEYWORDS = listOf("优惠券", "立减金", "积分到期", "退订回复")

        fun defaultConfig(): CaptureRulesConfig = CaptureRulesConfig()
    }
}

class CaptureRulesStore(
    private val context: Context,
    private val sessionStore: SessionStore,
    private val kvStore: PendingEventStore
) {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun loadCachedOrDefault(): CaptureRulesConfig {
        val raw = kvStore.getKv(KEY_RULES_JSON)
            ?: context.getSharedPreferences("duoledger_capture_rules", Context.MODE_PRIVATE)
                .getString(KEY_RULES_JSON, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { gson.fromJson(raw, CaptureRulesConfig::class.java) }.getOrNull()
            if (parsed != null && isValid(parsed)) {
                return parsed
            }
        }
        return CaptureRulesConfig.defaultConfig()
    }

    fun applyCachedToFilters(): CaptureRulesConfig {
        val cfg = loadCachedOrDefault()
        CaptureFilters.updateRules(cfg)
        return cfg
    }

    suspend fun syncFromServer(): Result<CaptureRulesConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val base = sessionStore.baseUrl.trimEnd('/')
            val url = "$base/config/capture-rules.json?t=${System.currentTimeMillis()}"
            val req = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("拉取规则失败 (HTTP ${resp.code})")
                }
                val text = resp.body?.string().orEmpty()
                val parsed = gson.fromJson(text, CaptureRulesConfig::class.java)
                    ?: error("规则 JSON 解析为空")
                if (!isValid(parsed)) {
                    error("规则内容缺少必要字段，已忽略")
                }
                kvStore.putKv(KEY_RULES_JSON, text)
                CaptureFilters.updateRules(parsed)
                // 通知独立 :monitor 进程立即重载最新规则
                KeepAliveForegroundService.notifyReloadRules(context)
                parsed
            }
        }
    }

    private fun isValid(cfg: CaptureRulesConfig): Boolean {
        return cfg.monitoredPackages.isNotEmpty() &&
            cfg.paymentKeywords.isNotEmpty() &&
            cfg.bankSmsSenders.isNotEmpty()
    }

    companion object {
        private const val KEY_RULES_JSON = "rules_json"
    }
}
