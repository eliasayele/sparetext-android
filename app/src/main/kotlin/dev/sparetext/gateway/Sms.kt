package dev.sparetext.gateway

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SmsMessage

/** Hands texts to the phone's radio and puts its answers into words. */
object Sms {
    const val ACTION_SENT = "dev.sparetext.gateway.SENT"
    const val ACTION_DELIVERED = "dev.sparetext.gateway.DELIVERED"
    const val EXTRA_ID = "id"

    /** The phone's default SIM for texts. */
    fun manager(context: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()

    /** A long text goes as a concatenated SMS. 160 GSM-7 characters fit in one part, then 153 a part (70 and 67 for UCS-2). */
    fun parts(manager: SmsManager, text: String): ArrayList<String> = manager.divideMessage(text)

    fun send(context: Context, manager: SmsManager, job: Job, parts: ArrayList<String>) {
        val sent = ArrayList<PendingIntent>(parts.size)
        val delivered = ArrayList<PendingIntent>(parts.size)
        for (i in parts.indices) {
            sent += answerTo(context, ACTION_SENT, job.id, i)
            delivered += answerTo(context, ACTION_DELIVERED, job.id, i)
        }
        manager.sendMultipartTextMessage(job.to, null, parts, sent, delivered)
    }

    private fun answerTo(context: Context, action: String, id: String, part: Int): PendingIntent {
        // The address makes each intent its own, so Android never folds two parts into one.
        val intent = Intent(context, SmsResultReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("sms-result://${action.substringAfterLast('.')}/$id/$part"))
            .putExtra(EXTRA_ID, id)
        // The radio writes the carrier's report into the delivered intent, so that one has to stay mutable.
        val mutability = when {
            action == ACTION_SENT -> PendingIntent.FLAG_IMMUTABLE
            Build.VERSION.SDK_INT >= 31 -> PendingIntent.FLAG_MUTABLE
            else -> 0
        }
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_ONE_SHOT or mutability)
    }

    /** The carrier's status report, or null while it is still trying. */
    fun report(intent: Intent): Answer? {
        val format = intent.getStringExtra("format") ?: "3gpp"
        val status = intent.getByteArrayExtra("pdu")
            ?.let { runCatching { SmsMessage.createFromPdu(it, format) }.getOrNull() }
            ?.status ?: return Answer.PartDelivered
        return readStatus(status, format)
    }

    fun readStatus(status: Int, format: String): Answer? = if (format == "3gpp2") {
        when {
            status == 0 -> Answer.PartDelivered
            (status shr 24) and 0x03 == 0x03 -> Answer.Failed("DELIVERY_FAILED: CDMA status ${status ushr 16}")
            else -> null
        }
    } else {
        // GSM TP-Status. Below 0x20 it arrived, below 0x40 the network is still trying, above that it failed.
        when {
            status < 0x20 -> Answer.PartDelivered
            status < 0x40 -> null
            else -> Answer.Failed("DELIVERY_FAILED: TP-Status 0x%02x".format(status))
        }
    }

    /** Android's own name for the reason a text didn't leave. */
    fun errorName(code: Int): String = when (code) {
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "RESULT_ERROR_GENERIC_FAILURE"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "RESULT_ERROR_RADIO_OFF"
        SmsManager.RESULT_ERROR_NULL_PDU -> "RESULT_ERROR_NULL_PDU"
        SmsManager.RESULT_ERROR_NO_SERVICE -> "RESULT_ERROR_NO_SERVICE"
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "RESULT_ERROR_LIMIT_EXCEEDED"
        SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED -> "RESULT_ERROR_SHORT_CODE_NOT_ALLOWED"
        SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED"
        else -> "RESULT_ERROR_$code"
    }
}
