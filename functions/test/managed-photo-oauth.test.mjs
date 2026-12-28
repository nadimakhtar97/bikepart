import test from 'node:test'
import assert from 'node:assert/strict'
import { exchangeManagedDriveCode,refreshManagedDriveToken,MANAGED_DRIVE_SCOPES } from '../src/managed-photo-oauth.mjs'

const config={clientId:'synthetic-client.apps.googleusercontent.com',clientSecret:'synthetic-secret',redirectUri:''}
const tokens={access_token:'synthetic-access',refresh_token:'synthetic-refresh',token_type:'Bearer',expires_in:3600,scope:MANAGED_DRIVE_SCOPES.join(' ')}
function fixture({tokenResult=tokens,subject='google-subject',status=200,userStatus=200}={}) {
  const calls=[]
  const fetch=async(url,options)=>{
    calls.push({url,options})
    assert.equal(options.redirect,'error')
    if(url==='https://oauth2.googleapis.com/token') return new Response(JSON.stringify(tokenResult),{status})
    if(url==='https://openidconnect.googleapis.com/v1/userinfo') {
      assert.equal(options.headers.Authorization,'Bearer '+tokens.access_token)
      return new Response(JSON.stringify({sub:subject,email:'ignored@example.test'}),{status:userStatus})
    }
    throw new Error('unexpected request')
  }
  return {fetch,calls}
}
test('server exchanges one-time code, verifies minimal scope and subject, retains refresh credential only internally',async()=>{
  const f=fixture()
  const result=await exchangeManagedDriveCode({config,fetch:f.fetch,code:'synthetic-code',expectedSubject:null})
  assert.deepEqual(result,{subject:'google-subject',accessToken:'synthetic-access',refreshToken:'synthetic-refresh',expiresIn:3600})
  const body=new URLSearchParams(f.calls[0].options.body)
  assert.equal(body.get('grant_type'),'authorization_code')
  assert.equal(body.get('code'),'synthetic-code')
  assert.equal(body.get('client_secret'),'synthetic-secret')
  assert.equal(body.get('redirect_uri'),'')
})
test('missing refresh grant, wider or missing scope, wrong account and invalid grant fail closed',async()=>{
  for(const tokenResult of [{...tokens,refresh_token:undefined},{...tokens,scope:'openid'},{...tokens,scope:tokens.scope+' https://www.googleapis.com/auth/drive'},{...tokens,token_type:'unknown'}]) {
    const f=fixture({tokenResult})
    await assert.rejects(exchangeManagedDriveCode({config,fetch:f.fetch,code:'code',expectedSubject:null}),/reconnect-required|denied/)
  }
  const wrong=fixture({subject:'other'})
  await assert.rejects(exchangeManagedDriveCode({config,fetch:wrong.fetch,code:'code',expectedSubject:'expected'}),/denied/)
  const revoked=fixture({status:400,tokenResult:{error:'invalid_grant',error_description:'sensitive'}})
  await assert.rejects(exchangeManagedDriveCode({config,fetch:revoked.fetch,code:'code',expectedSubject:null}),error=>error.message==='reconnect-required')
})
test('routine refresh revalidates subject, handles absent scope only for previously verified grant, no consent code',async()=>{
  const {refresh_token,scope,...response}=tokens
  const f=fixture({tokenResult:response})
  assert.deepEqual(await refreshManagedDriveToken({config,fetch:f.fetch,refreshToken:'synthetic-refresh',expectedSubject:'google-subject'}),{subject:'google-subject',accessToken:'synthetic-access',refreshToken:'synthetic-refresh',expiresIn:3600})
  const body=new URLSearchParams(f.calls[0].options.body)
  assert.equal(body.get('grant_type'),'refresh_token')
  assert.equal(body.get('refresh_token'),'synthetic-refresh')
  assert.equal(body.has('code'),false)
  const wrong=fixture({subject:'wrong'})
  await assert.rejects(refreshManagedDriveToken({config,fetch:wrong.fetch,refreshToken:'synthetic-refresh',expectedSubject:'google-subject'}),/denied/)
})
test('OAuth transport maps transient failure and does not leak provider payload',async()=>{
  const f=fixture({status:503,tokenResult:{error_description:'secret-like data'}})
  await assert.rejects(exchangeManagedDriveCode({config,fetch:f.fetch,code:'code',expectedSubject:null}),error=>error.message==='retry')
})
