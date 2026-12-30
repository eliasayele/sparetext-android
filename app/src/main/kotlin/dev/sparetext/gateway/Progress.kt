package dev.sparetext.gateway

/** One answer about one part of a text. A long text goes out as several parts. */
sealed interface Answer {
    data object PartSent : Answer
    data object PartDelivered : Answer
    data class Failed(val error: String) : Answer
}

/**
 * Where a text is. It counts as sent when the radio has sent every part, and as delivered when the
 * carrier has confirmed every part. One failed part fails the text, because the person can't read it.
 */
data class Progress(
    val parts: Int,
    val sent: Int = 0,
    val delivered: Int = 0,
    val status: String = "sending",
    val error: String? = null,
) {
    fun after(answer: Answer): Progress = when (answer) {
        Answer.PartSent -> {
            val n = (sent + 1).coerceAtMost(parts)
            copy(sent = n, status = if (status == "sending" && n == parts) "sent" else status)
        }
        Answer.PartDelivered -> {
            val n = (delivered + 1).coerceAtMost(parts)
            copy(delivered = n, status = if (status != "failed" && n == parts) "delivered" else status)
        }
        is Answer.Failed -> if (status == "failed" || status == "delivered") this else copy(status = "failed", error = answer.error)
    }
}
