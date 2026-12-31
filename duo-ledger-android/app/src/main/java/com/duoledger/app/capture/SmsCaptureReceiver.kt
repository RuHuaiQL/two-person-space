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
import kotlinx.coroutines.launch

class SmsCaptureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val app = DuoLedgerApp.instance
        val login = app.sessionStore.currentSession ?: return
        val pending = goAsync()
        app.ioScope.launch {
            try {
                app.capture(login) { parse(intent) }
            } finally {
                pending.finish()
            }
        }
    }

    private fun parse(intent: Intent): List<LocalEventRecord> {
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return emptyList()

        // 长短信按发件人拼接完整正文
        val grouped = linkedMapOf<String, StringBuilder>()
        for (msg in messages) {
            val sender = msg.displayOriginatingAddress.orEmpty().trim()
            val body = msg.messageBody.orEmpty()
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
        }
        val records = mutableListOf<LocalEventRecord>()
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
            records.add(record)
        }
        return records
    }
}
