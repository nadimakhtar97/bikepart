// Internal token transport, not an endpoint or consent/secret-store service.
// Only Google-issued one-time server auth codes from an authorized Admin
// attempt may reach exchangeManagedDriveCode. The Android access token is never
// accepted as an identity assertion.
export const MANAGED_DRIVE_SCOPES=Object.freeze(['openid','https://www.googleapis.com/auth/drive.file'])
const TOKEN='https://oauth2.googleapis.com/token'
const USERINFO='https://openidconnect.googleapis.com/v1/userinfo'
const MAX_RESPONSE=32*1024
const credentialString=value=>typeof value==='string' && value.length>0 && value.length<=8192 && !/[\s\r\n]/.test(value)
function deny(){throw new Error('denied')}
function checkConfig(config,fetch) {
  if (!credentialString(config?.clientId) || !credentialString(config.clientSecret) ||
      typeof config.redirectUri!=='string' || config.redirectUri.length>2048 ||
      typeof fetch!=='function') deny()
}
async function responseJson(response) {
  const length=response.headers.get('content-length')
  if(length!==null && (!/^\d+$/.test(length) || Number(length)>MAX_RESPONSE)) {await response.body?.cancel();deny()}
  if(!response.body) deny()
  const reader=response.body.getReader();const chunks=[];let size=0
  try {
    for(;;){
      let part
      try {part=await reader.read()} catch {throw new Error('retry')}
      if(part.done)break
      size+=part.value.byteLength
      if(size>MAX_RESPONSE){await reader.cancel();deny()}
      chunks.push(Buffer.from(part.value))
    }
  } finally {reader.releaseLock()}
  try{return JSON.parse(Buffer.concat(chunks,size).toString('utf8'))}catch{deny()}
}
async function request(fetch,url,options) {
  try {return await fetch(url,{...options,redirect:'error',signal:AbortSignal.timeout(15000)})}
  catch {throw new Error('retry')}
}
async function token(fetch,body) {
  const response=await request(fetch,TOKEN,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams(body)})
  if(response.status===429 || response.status>=500){await response.body?.cancel();throw new Error('retry')}
  const result=await responseJson(response)
  if(!response.ok) {
    if(result?.error==='invalid_grant') throw new Error('reconnect-required')
    deny()
  }
  if(!credentialString(result?.access_token) || result.token_type!=='Bearer' ||
      !Number.isSafeInteger(result.expires_in) || result.expires_in<1 || result.expires_in>86400) deny()
  return result
}
function exactScopes(scope) {
  if(typeof scope!=='string') deny()
  const granted=new Set(scope.split(/\s+/).filter(Boolean))
  if(granted.size!==MANAGED_DRIVE_SCOPES.length || MANAGED_DRIVE_SCOPES.some(s=>!granted.has(s))) deny()
}
async function verifiedSubject(fetch,accessToken,expectedSubject) {
  // Access token came directly from authenticated server-side token exchange,
  // not from Android. Use Google's authenticated OIDC userinfo endpoint and
  // unique immutable subject; never email or an unverified client assertion.
  const response=await request(fetch,USERINFO,{method:'GET',headers:{Authorization:'Bearer '+accessToken}})
  if(response.status===429 || response.status>=500){await response.body?.cancel();throw new Error('retry')}
  if(response.status===401){await response.body?.cancel();throw new Error('reconnect-required')}
  if(!response.ok){await response.body?.cancel();deny()}
  const identity=await responseJson(response)
  if(!credentialString(identity?.sub) || identity.sub.length>255 ||
      (expectedSubject!==null && identity.sub!==expectedSubject)) deny()
  return identity.sub
}

/** One-time Android server auth code; require an actual refresh grant and
 * precisely the minimal scope before reporting an authorized storage account.
 * expectedSubject is the existing account binding on reconnect, or null for
 * explicitly authorized new account enrollment. Result is server-only.
 */
export async function exchangeManagedDriveCode({config,fetch,code,expectedSubject}) {
  checkConfig(config,fetch)
  if(!credentialString(code) || (expectedSubject!==null && !credentialString(expectedSubject))) deny()
  const result=await token(fetch,{grant_type:'authorization_code',client_id:config.clientId,
    client_secret:config.clientSecret,redirect_uri:config.redirectUri,code})
  exactScopes(result.scope)
  if(!credentialString(result.refresh_token)) throw new Error('reconnect-required')
  const subject=await verifiedSubject(fetch,result.access_token,expectedSubject)
  return {subject,accessToken:result.access_token,refreshToken:result.refresh_token,expiresIn:result.expires_in}
}

/** Refresh only an already verified account grant from server secret storage.
 * Missing scope on refresh is allowed for that existing verified grant, not
 * on a new connection. If rotated, return the new refresh token for an atomic
 * secret/version update before use. Wrong subject/revoked grant fail closed.
 */
export async function refreshManagedDriveToken({config,fetch,refreshToken,expectedSubject}) {
  checkConfig(config,fetch)
  if(!credentialString(refreshToken) || !credentialString(expectedSubject)) deny()
  const result=await token(fetch,{grant_type:'refresh_token',client_id:config.clientId,
    client_secret:config.clientSecret,refresh_token:refreshToken})
  if(result.scope!==undefined) exactScopes(result.scope)
  if(result.refresh_token!==undefined && !credentialString(result.refresh_token)) deny()
  const subject=await verifiedSubject(fetch,result.access_token,expectedSubject)
  return {subject,accessToken:result.access_token,refreshToken:result.refresh_token??refreshToken,expiresIn:result.expires_in}
}
