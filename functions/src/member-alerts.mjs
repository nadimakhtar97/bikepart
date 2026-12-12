import { getMessaging } from 'firebase-admin/messaging'
import { FieldValue } from 'firebase-admin/firestore'

export function isPendingSignup(data) {
  return data?.role === 'pendingApproval'
}

export function pendingReviewMessage(token, pendingUid, displayName) {
  const who = displayName ? `${displayName} requested` : 'Someone requested'
  return {
    token,
    data: { type: 'PENDING_MEMBER_REVIEW', pendingUid },
    notification: {
      title: 'New member awaiting approval',
      body: `${who} access to BikePart. Review and assign their shop role.`,
    },
    android: {
      priority: 'high',
      notification: { channelId: 'member_alerts' },
    },
  }
}

export async function adminDeviceTokens(db, shopId) {
  const admins = await db.collection(`shops/${shopId}/members`)
    .where('role', '==', 'admin').get()
  const out = []
  for (const admin of admins.docs) {
    if (admin.data().active !== true) continue
    const devices = await admin.ref.collection('devices').get()
    for (const device of devices.docs) out.push({ uid: admin.id, token: device.id, ref: device.ref })
  }
  return out
}

const PRUNE_CODES = new Set([
  'messaging/registration-token-not-registered',
  'messaging/invalid-argument',
])

export async function notifyAdminsOfPendingMember(db, messaging, shopId, pendingUid, displayName) {
  const memberRef = db.doc(`shops/${shopId}/members/${pendingUid}`)
  const shouldSend = await db.runTransaction(async (tx) => {
    const snap = await tx.get(memberRef)
    if (!snap.exists) return false
    const data = snap.data()
    if (data.alertSentAt) return false
    if (data.role !== 'pendingApproval') return false
    return true
  })
  if (!shouldSend) return { sent: 0, pruned: 0 }

  const targets = await adminDeviceTokens(db, shopId)
  if (targets.length === 0) return { sent: 0, pruned: 0 }
  const messages = targets.map((t) => pendingReviewMessage(t.token, pendingUid, displayName))
  const result = await messaging.sendEach(messages)
  let sent = 0, pruned = 0
  for (let i = 0; i < result.responses.length; i++) {
    const response = result.responses[i]
    if (response.success) { sent++; continue }
    if (PRUNE_CODES.has(response.error?.code)) {
      try {
        await targets[i].ref.delete()
        pruned++
      } catch {
        // Delete failed; do not count as pruned.
      }
    }
  }
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(memberRef)
    if (!snap.exists) return
    const data = snap.data()
    if (data.role !== 'pendingApproval') return
    if (data.alertSentAt) return
    tx.update(memberRef, { alertSentAt: FieldValue.serverTimestamp() })
  })
  return { sent, pruned }
}

export function pendingReviewMessaging() { return getMessaging() }
