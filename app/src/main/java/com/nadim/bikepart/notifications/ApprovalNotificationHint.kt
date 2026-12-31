package com.nadim.bikepart.notifications

private const val MAX_REVISION = 9_007_199_254_740_991L
internal val approvalNotificationUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

/** An opaque wake signal. Neither the binding nor the event is authorization. */
internal data class ApprovalNotificationHint(val requestId: String, val revision: Long, val bindingId: String) {
    val eventId: String get() = "$requestId-$revision"
    fun data(): Map<String, String> = mapOf("type" to TYPE, "eventId" to eventId, "bindingId" to bindingId)

    companion object {
        const val TYPE = "APPROVAL_HUB_CHANGED"
        fun parse(data: Map<String, String>): ApprovalNotificationHint? {
            if (data.keys != setOf("type", "eventId", "bindingId") || data["type"] != TYPE) return null
            val binding = data["bindingId"]?.takeIf(approvalNotificationUuid::matches) ?: return null
            val event = data["eventId"]?.takeIf { it.length in 38..53 && it[36] == '-' } ?: return null
            val request = event.substring(0, 36).takeIf(approvalNotificationUuid::matches) ?: return null
            val revisionText = event.substring(37)
            if (!revisionText.matches(Regex("[1-9][0-9]{0,15}"))) return null
            val revision = revisionText.toLongOrNull()?.takeIf { it in 1..MAX_REVISION } ?: return null
            return ApprovalNotificationHint(request, revision, binding)
        }
    }
}
