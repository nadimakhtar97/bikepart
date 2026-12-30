import test from 'node:test'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { initializeApp,deleteApp } from 'firebase-admin/app'
import { getFirestore } from 'firebase-admin/firestore'
const projectId='demo-bikepart-ci',shopId='bikepart-shop'
assert.equal(process.env.GCLOUD_PROJECT,projectId)
assert.equal(process.env.FIRESTORE_EMULATOR_HOST,'127.0.0.1:8080')
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST,'127.0.0.1:9099')
test('real Debug project exposes primary checkout alongside normal catalog functions',async()=>{
  const app=initializeApp({projectId},randomUUID())
  try{
    const auth=await fetch('http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signUp?key=synthetic',
      {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({email:randomUUID()+'@example.test',password:'synthetic-password-123',returnSecureToken:true})})
    assert.equal(auth.status,200)
    const account=await auth.json(),scope={projectId,shopId,datasetId:randomUUID(),liveEpoch:randomUUID(),checkoutFence:0}
    const shop=getFirestore(app).doc('shops/'+shopId)
    await shop.collection('members').doc(account.localId).set({active:true,role:'owner',permissions:[]})
    await shop.collection('sync').doc('live').set({schemaVersion:2,minimumClientProtocol:2,state:'active',datasetId:scope.datasetId,epoch:scope.liveEpoch})
    const call=async(data,token)=>fetch('http://127.0.0.1:5001/'+projectId+'/asia-south2/primaryCheckoutAuthorityStatus',{
      method:'POST',headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},body:JSON.stringify({data})})
    const denied=await call({scope})
    assert.ok([401,403].includes(denied.status))
    const response=await call({scope},account.idToken)
    assert.equal(response.status,200)
    assert.equal((await response.json()).result.state,'unconfigured')
    // The ordinary metadata trigger is also present. No checkout writes.
    const category=randomUUID(),key='categories-'+category
    const generation=shop.collection('liveGenerations').doc(scope.liveEpoch)
    await generation.collection('publicRecords').doc(key).set({name:'Synthetic dev category',position:'0'})
    for(let i=0;i<100;i++){
      if((await generation.collection('publicHeads').doc(key).get()).exists)break
      if(i===99)assert.fail('ordinary catalog trigger unavailable')
      await new Promise(resolve=>setTimeout(resolve,100))
    }
    assert.equal((await shop.collection('stockBalances').get()).size,0)
  }finally{await deleteApp(app)}
})
