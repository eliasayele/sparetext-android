package dev.sparetext.gateway

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Runs [block] off the main thread and keeps the broadcast open until it ends. */
private fun BroadcastReceiver.background(context: Context, block: suspend (Gateway) -> Unit) {
    val gateway = Gateway.of(context)
    val pending = goAsync()
    gateway.scope.launch {
        try {
            withTimeoutOrNull(9_000) { block(gateway) }
        } catch (e: Exception) {
            Log.w(TAG, "a broadcast failed", e)
        } finally {
            pending.finish()
        }
    }
}

/** The radio's and the carrier's answers, one for each part of a text. */
class SmsResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(Sms.EXTRA_ID) ?: return
        val answer = when (intent.action) {
            Sms.ACTION_SENT -> if (resultCode == Activity.RESULT_OK) Answer.PartSent else Answer.Failed(Sms.errorName(resultCode))
            Sms.ACTION_DELIVERED -> Sms.report(intent)
            else -> null
        } ?: return
        background(context) { gateway ->
            gateway.store.answer(id, answer)
            gateway.sync()
        }
    }
}

/** A text arrived. All parts of a long one come in the same broadcast and are joined here. */
class SmsInboxReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        background(context) { gateway ->
            val link = gateway.store.link.value
            if (link == null || !gateway.store.on.value || !link.config.receiveEnabled) return@background
            val now = System.currentTimeMillis()
            for ((from, parts) in messages.groupBy { it.displayOriginatingAddress.orEmpty() }) {
                if (from.isBlank()) continue
                // The network's clock can be wrong. A text is never dated in the future.
                val at = parts.first().timestampMillis.takeIf { it in 1..now } ?: now
                gateway.store.addReceived(from, parts.joinToString("") { it.displayMessageBody.orEmpty() }, at)
            }
            gateway.sync()
        }
    }
}

/** The phone restarted, or the app was updated. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Gateway.of(context).startService()
        }
    }
}

/** An alarm that still fires while the phone sleeps, in case the open connection went quiet. */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        background(context) { gateway ->
            GatewayService.scheduleHeartbeat(context)
            gateway.startService()
            gateway.syncNow()
        }
    }
}
