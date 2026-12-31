package com.nadim.bikepart.notifications

/** An immutable update to the UI session's saveable account history.
 * Null means this account has already received its notification permission prompt. */
internal fun nextApprovalNotificationPromptHistory(promptedUids: ArrayList<String>, uid: String): ArrayList<String>? =
    if (uid in promptedUids) null else ArrayList(promptedUids + uid)
