package com.duoledger.app.capture

object CaptureFilters {

    private class Snapshot(val rules: CaptureRulesConfig) {
        val packages = rules.monitoredPackages.toSet()
        val music = rules.effectiveMusicRules()
    }

    @Volatile private var snapshot = Snapshot(CaptureRulesConfig.defaultConfig())
    private val otpSignals = CaptureRulesConfig.DEFAULT_OTP_KEYWORDS + listOf("动态口令", "短信口令", "OTP")
    fun containsOtp(text: String): Boolean = (otpSignals.any { text.contains(it, ignoreCase = true) } ||
        snapshot.rules.otpKeywords.any { it.isNotBlank() && text.contains(it, ignoreCase = true) })

    // 匹配：12元、12.5元、1,200.00元、人民币18.80、¥8、¥8.5、￥12.00 等常见金额格式
    private val AMOUNT_REGEX = Regex(
        """(?:[¥￥]|人民币|RMB|CNY)\s*[+\-−]?\s*\d+(?:,\d{3})*(?:\.\d{1,2})?|\d+(?:,\d{3})*(?:\.\d{1,2})?\s*元"""
    )
    private val DECIMAL_AMOUNT_REGEX = Regex("""\d+\.\d{2}""")

    fun currentRules() = snapshot.rules
    fun musicRules() = snapshot.music
    fun isMonitoredPackage(packageName: String) = packageName in snapshot.packages
    fun updateRules(newRules: CaptureRulesConfig) { snapshot = Snapshot(newRules) }

    fun shouldCaptureNotification(packageName: String, title: String, text: String): Boolean {
        val cfg = snapshot.rules
        val combined = "$title $text"
        if (combined.isBlank()) return false
        if (containsOtp(combined)) return false
        if (isExcluded(combined, cfg)) return false

        // 微信只抓取明确与微信支付/账单相关的通知，绝不抓取普通私聊消息
        if (packageName == "com.tencent.mm") {
            val isWechatPay = cfg.wechatPayKeywords.any { kw ->
                title.contains(kw) || text.contains(kw)
            }
            return isWechatPay && hasPaymentSignal(combined, cfg)
        }

        // 支付宝只抓取交易/账单提醒
        if (packageName == "com.eg.android.AlipayGphone") {
            return hasPaymentSignal(combined, cfg)
        }

        // 银行 App 通知
        if (packageName in cfg.monitoredPackages) {
            return hasPaymentSignal(combined, cfg)
        }

        return false
    }

    fun shouldCaptureSms(sender: String, body: String): Boolean {
        val cfg = snapshot.rules
        if (body.isBlank()) return false
        if (containsOtp(body)) return false
        if (isExcluded(body, cfg)) return false

        val senderMatches = cfg.bankSmsSenders.any { sender.contains(it) }
        val signatureMatches = cfg.bankSmsSignatures.any { body.contains(it) }
        if (!senderMatches && !signatureMatches) return false

        return hasPaymentSignal(body, cfg)
    }

    private fun hasPaymentSignal(text: String, cfg: CaptureRulesConfig): Boolean {
        val hasKeyword = cfg.paymentKeywords.any { text.contains(it) }
        val hasAmount = AMOUNT_REGEX.containsMatchIn(text) || DECIMAL_AMOUNT_REGEX.containsMatchIn(text)
        return hasKeyword && hasAmount
    }

    private fun isExcluded(text: String, cfg: CaptureRulesConfig): Boolean {
        if (cfg.excludeKeywords.isEmpty()) return false
        val hasExclude = cfg.excludeKeywords.any { text.contains(it) }
        val hasPayment = cfg.paymentKeywords.any { text.contains(it) }
        return hasExclude && !hasPayment
    }
}
