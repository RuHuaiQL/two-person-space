package com.duoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.duoledger.app.DuoLedgerApp
import com.duoledger.app.data.LocalEventRecord
import com.duoledger.app.data.PendingEventStore
import java.time.OffsetDateTime
import java.util.UUID

class SmsCaptureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // 长短信按发件人拼接完整正文
        val grouped = linkedMapOf<String, StringBuilder>()
        for (msg in messages) {
            val sender = msg.displayOriginatingAddress.orEmpty().trim()
            val body = msg.messageBody.orEmpty()
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
        }

        val app = DuoLedgerApp.instance
        var enqueued = false
        for ((sender, bodyBuilder) in grouped) {
            val body = bodyBuilder.toString().trim()
            if (!CaptureFilters.shouldCaptureSms(sender, body)) continue

            val record = LocalEventRecord(
                clientEventId = UUID.randomUUID().toString(),
                sourceType = "sms",
                packageName = null,
                sender = sender.ifBlank { null },
                rawText = body,
                capturedAt = OffsetDateTime.now().toString(),
                syncStatus = PendingEventStore.STATUS_PENDING
            )
            app.pendingEventStore.enqueue(record)
            enqueued = true
        }

        if (enqueued) {
            app.syncManager.triggerImmediateSync()
        }
    }
}
