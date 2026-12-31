package com.duoledger.app

import com.duoledger.app.capture.*
import com.duoledger.app.data.EventOwner
import com.duoledger.app.data.LoginSession
import org.junit.Assert.*
import org.junit.Test

class CaptureTest {
    @Test fun mixedOtpNeverLeavesDevice() {
        assertFalse(CaptureFilters.shouldCaptureSms("95555", "支付人民币18.80元，动态密码123456"))
        assertFalse(CaptureFilters.shouldCaptureNotification("com.tencent.mm", "微信支付", "付款¥8，验证码1234"))
        assertTrue(CaptureFilters.containsOtp("OTP 112233"))
    }

    @Test fun ordinaryChatIgnoredAndRealPaymentsRecognized() {
        assertFalse(CaptureFilters.shouldCaptureNotification("com.tencent.mm", "同事", "今天付款8元给我"))
        assertTrue(CaptureFilters.shouldCaptureNotification("com.tencent.mm", "微信支付", "已支付¥6.30"))
        assertTrue(CaptureFilters.shouldCaptureSms("95555", "【招商银行】您账户4321于11月26日17:30在财付通快捷支付人民币18.80元，余额1000.00元。"))
        assertTrue(CaptureFilters.shouldCaptureNotification("com.android.bankabc", "中国农业银行", "发生一笔收入200.00元"))
    }

    @Test fun dedupUsesFiveSecondsAndDoesNotCrossSessions() {
        val dedup = NotificationDedup()
        val a = LoginSession(EventOwner("a", "space"))
        val b = LoginSession(EventOwner("b", "space"))
        assertFalse(dedup.duplicate(a, "one", 10))
        assertTrue(dedup.duplicate(a, "one", 5010))
        assertFalse(dedup.duplicate(a, "two", 5010))
        assertFalse(dedup.duplicate(a, "one", 5011))
        assertFalse(dedup.duplicate(b, "one", 5011))
    }
}
