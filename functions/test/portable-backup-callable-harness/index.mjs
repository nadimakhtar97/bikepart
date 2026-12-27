// Local-only callable harness. The production firebase.json excludes test/.
import {initializeApp} from 'firebase-admin/app'
import {getAuth} from 'firebase-admin/auth'
import {getFirestore} from 'firebase-admin/firestore'
import {randomUUID} from 'node:crypto'
import {makePortableBackupCallables} from '../../src/portable-backup-callable.mjs'
const projectId='demo-bikepart-permissions',shopId='portable-backup-callable-shop'
if(process.env.FUNCTIONS_EMULATOR!=='true'||process.env.GCLOUD_PROJECT!==projectId||!/^((127\.0\.0\.1)|localhost):\d+$/.test(process.env.FIRESTORE_EMULATOR_HOST??'')||!/^((127\.0\.0\.1)|localhost):\d+$/.test(process.env.FIREBASE_AUTH_EMULATOR_HOST??''))throw Error('local emulator required')
const app=initializeApp({projectId}),db=getFirestore(app),auth=getAuth(app)
const callables=makePortableBackupCallables({db,auth,config:{projectId,shopId},serverClientId:'1234567890-synthetic.apps.googleusercontent.com',fetch:async()=>{throw Error('no external calls')},
  exchange:async()=>({subject:'synthetic-subject',accessToken:'fake-access',refreshToken:'fake-refresh'}),allocateFolderKey:async()=> 'synthetic-folder',bindFolder:async({folderKey})=>folderKey,
  secretStore:{store:async request=>{if(request.purpose!=='backup')throw Error('denied');return 'fake-secret-'+request.accountKey},read:async request=>{if(request.purpose!=='backup'||request.secretRef!=='fake-secret-'+request.accountKey)throw Error('denied');return 'fake-refresh'}},refresh:async({expectedSubject})=>({subject:expectedSubject,accessToken:'fake-access',expiresIn:600}),
  adapterFactory:async resolved=>{
    const scope=resolved.backupScope,key=location=>db.doc('shops/'+shopId+'/portableBackupSyntheticProvider/'+location.objectKey)
    function check(args){if(args.backupScope.accountKey!==scope.accountKey||args.backupScope.folderKey!==scope.folderKey)throw Error('denied')}
    async function data(args){check(args);const row=(await key(args.location).get()).data();if(!row||row.accountKey!==scope.accountKey||typeof row.bytes!=='string')throw Error('verification-failed');return Buffer.from(row.bytes,'base64')}
    return {allocateObjectKey:async args=>{check(args);return randomUUID()},putIfAbsent:async args=>{check(args);const ref=key(args.location);if((await ref.get()).exists)return;const parts=[];let size=0;for await(const part of await args.openSource()){size+=part.length;if(size>128*1024)throw Error('synthetic test bound');parts.push(part)};await ref.create({accountKey:scope.accountKey,bytes:Buffer.concat(parts).toString('base64')}).catch(e=>{if(e.code!==6)throw e})},openRead:async function*(args){const bytes=await data(args);for(let i=0;i<bytes.length;i+=65536)yield bytes.subarray(i,i+65536)},readRange:async args=>(await data(args)).subarray(args.offset,args.offset+65536)}
  }})
export const portableBackupBeginEnrollment=callables.portableBackupBeginEnrollment
export const portableBackupFinishEnrollment=callables.portableBackupFinishEnrollment
export const portableBackupListAccounts=callables.portableBackupListAccounts
export const portableBackupDisableAccount=callables.portableBackupDisableAccount
export const portableBackupBeginCapture=callables.portableBackupBeginCapture
export const portableBackupAppendChunk=callables.portableBackupAppendChunk
export const portableBackupSealSnapshot=callables.portableBackupSealSnapshot
export const portableBackupBeginPhoto=callables.portableBackupBeginPhoto
export const portableBackupSealPhoto=callables.portableBackupSealPhoto
export const portableBackupListDependencies=callables.portableBackupListDependencies
export const portableBackupCompleteCapture=callables.portableBackupCompleteCapture
export const portableBackupCancelCapture=callables.portableBackupCancelCapture
export const portableBackupListCompletedCaptures=callables.portableBackupListCompletedCaptures
export const portableBackupOpenRestore=callables.portableBackupOpenRestore
export const portableBackupListRestoreDependencies=callables.portableBackupListRestoreDependencies
export const portableBackupReadRestoreChunk=callables.portableBackupReadRestoreChunk
export const portableBackupListPendingCaptures=callables.portableBackupListPendingCaptures
