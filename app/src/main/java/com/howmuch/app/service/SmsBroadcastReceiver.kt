package com.howmuch.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SmsBroadcastReceiver : BroadcastReceiver() {

    @Inject lateinit var coordinator: TransactionIngestionCoordinator

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val sender = messages.first().originatingAddress.orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }.trim()
        if (body.isBlank()) return

        val source = when {
            sender.contains("95588") || body.contains("工商银行") -> DataSource.ICBC_SMS
            sender.contains("95555") || body.contains("招商银行") || body.contains("招行") -> DataSource.CMB_SMS
            else -> DataSource.GENERIC_BANK_SMS
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                coordinator.processIncomingEvent(
                    RawEventInput(
                        source = source,
                        packageName = "sms",
                        rawTitle = sender,
                        rawContent = body,
                        occurredAt = System.currentTimeMillis()
                    )
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
