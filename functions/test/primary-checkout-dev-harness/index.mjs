// Test-only entry point excluded from production Functions source.
import { initializeApp } from 'firebase-admin/app'
import { getAuth } from 'firebase-admin/auth'
import { getFirestore } from 'firebase-admin/firestore'
import { makePrimaryCheckoutCallables } from '../../src/primary-checkout-callable.mjs'
import { makeAdminGrantCallable } from '../../src/admin-grant-callable.mjs'
import { makeApprovalCallables } from '../../src/approval-callable.mjs'

const projectId='demo-bikepart-ci',shopId='bikepart-shop'
if(process.env.FUNCTIONS_EMULATOR!=='true'||process.env.GCLOUD_PROJECT!==projectId||
  !/^(127\.0\.0\.1|localhost):\d+$/.test(process.env.FIRESTORE_EMULATOR_HOST??'')||
  !/^(127\.0\.0\.1|localhost):\d+$/.test(process.env.FIREBASE_AUTH_EMULATOR_HOST??''))throw new Error('local emulator required')
if(process.env.GOOGLE_APPLICATION_CREDENTIALS)throw new Error('local emulator required')
const app=initializeApp({projectId})
const handlers=makePrimaryCheckoutCallables({config:{projectId,shopId},db:getFirestore(app),auth:getAuth(app)})
export const primaryCheckoutBeginEnrollment=handlers.primaryCheckoutBeginEnrollment
export const primaryCheckoutFinishEnrollment=handlers.primaryCheckoutFinishEnrollment
export const primaryCheckoutPrepareAuthority=handlers.primaryCheckoutPrepareAuthority
export const primaryCheckoutAuthorityStatus=handlers.primaryCheckoutAuthorityStatus
export const primaryCheckoutBeginActivation=handlers.primaryCheckoutBeginActivation
export const primaryCheckoutFinishActivation=handlers.primaryCheckoutFinishActivation
export const primaryCheckoutPublishSale=handlers.primaryCheckoutPublishSale
export const primaryCheckoutPublishMovement=handlers.primaryCheckoutPublishMovement
export const primaryCheckoutPublishCatalog=handlers.primaryCheckoutPublishCatalog

export const primaryCheckoutSecondaryRequest=handlers.primaryCheckoutSecondaryRequest

export const primaryCheckoutProjectionPage=handlers.primaryCheckoutProjectionPage

export const primaryCheckoutStockSnapshotPage=handlers.primaryCheckoutStockSnapshotPage

export const primaryCheckoutHistoryPage=handlers.primaryCheckoutHistoryPage

export const primaryCheckoutSecondaryStockRequest=handlers.primaryCheckoutSecondaryStockRequest

export const primaryCheckoutRequestDrain=handlers.primaryCheckoutRequestDrain
export const primaryCheckoutBeginSeal=handlers.primaryCheckoutBeginSeal
export const primaryCheckoutFinishSeal=handlers.primaryCheckoutFinishSeal

export const primaryCheckoutDeclareLost=handlers.primaryCheckoutDeclareLost

export const primaryCheckoutLostRecoveryStatus=handlers.primaryCheckoutLostRecoveryStatus

export const primaryCheckoutResolveLostRequests=handlers.primaryCheckoutResolveLostRequests

export const primaryCheckoutRecordLostCounts=handlers.primaryCheckoutRecordLostCounts

export const primaryCheckoutLostCountPage=handlers.primaryCheckoutLostCountPage

export const primaryCheckoutBeginLostVerification=handlers.primaryCheckoutBeginLostVerification

export const primaryCheckoutVerifyLostPage=handlers.primaryCheckoutVerifyLostPage


// Approval UI is exercised only in the same strictly local dev harness.
const approvals=makeApprovalCallables({config:{projectId,shopId},db:getFirestore(app),auth:getAuth(app),allowRevisionlessTransition:true})
export const approvalHubCreate=approvals.approvalHubCreate
export const approvalHubCreateShopAccess=approvals.approvalHubCreateShopAccess
export const approvalHubCreatePermissionChange=approvals.approvalHubCreatePermissionChange
export const approvalHubDecision=approvals.approvalHubDecision
export const approvalHubCancel=approvals.approvalHubCancel
export const approvalHubDetail=approvals.approvalHubDetail
export const approvalHubList=approvals.approvalHubList

export const approvalHubBindNotificationBegin=approvals.approvalHubBindNotificationBegin
export const approvalHubBindNotificationFinish=approvals.approvalHubBindNotificationFinish

// Local synthetic grant writer only; no hosted deployment entrypoint.
export const iamUpdateGrant=makeAdminGrantCallable({config:{projectId,shopId,grantWriterProtocol:1,allowRevisionlessTransition:true},db:getFirestore(app),auth:getAuth(app)})
