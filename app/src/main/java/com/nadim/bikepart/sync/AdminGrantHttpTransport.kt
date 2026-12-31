package com.nadim.bikepart.sync

import com.google.firebase.auth.FirebaseAuth
import com.nadim.bikepart.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal class AdminGrantTransportFailure(
    val reason: String,
    val verifiedServerResponse: Boolean = false,
) : IOException(reason)

private val adminGrantErrors=mapOf(
    "invalid-command" to (400 to "INVALID_ARGUMENT"),
    "denied" to (403 to "PERMISSION_DENIED"),
    "stale-revision" to (400 to "FAILED_PRECONDITION"),
    "stale-grants" to (400 to "FAILED_PRECONDITION"),
    "invalid-revision" to (400 to "FAILED_PRECONDITION"),
    "no-change" to (400 to "FAILED_PRECONDITION"),
    "mutation-id-conflict" to (409 to "ALREADY_EXISTS"),
)

private const val ADMIN_GRANT_BODY_LIMIT=8192
private val adminGrantHttp=OkHttpClient.Builder()
    .connectTimeout(15,TimeUnit.SECONDS)
    .readTimeout(35,TimeUnit.SECONDS)
    .callTimeout(40,TimeUnit.SECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

/** Only exact callable envelopes from the fixed authenticated endpoint can
 * certify a terminal rejection. A mismatch is unknown outcome, not failure
 * evidence for deleting the durable command. */
internal fun parseAdminGrantCallableResponse(status: Int,json: JSONObject): JSONObject {
    if (status==200 && json.keys().asSequence().toSet()==setOf("result")) {
        return json.optJSONObject("result") ?: throw AdminGrantTransportFailure("retry")
    }
    if (json.keys().asSequence().toSet()==setOf("error")) {
        val error=json.optJSONObject("error")
        if(error!=null && error.keys().asSequence().toSet()==setOf("message","status")){
            val message=error.opt("message") as? String
            val code=error.opt("status") as? String
            if(message!=null && message.startsWith("iam-grant-")){
                val reason=message.removePrefix("iam-grant-")
                if(adminGrantErrors[reason]==(status to code))
                    throw AdminGrantTransportFailure(reason,verifiedServerResponse=true)
            }
        }
    }
    throw AdminGrantTransportFailure("retry")
}

/** Fixed direct IAM endpoint, separate from stock or Approval Hub transport.
 * The verified host owns protocol/session/workspace readiness and passes a
 * current fence. The paired local Debug route uses this transport; hosted
 * activation needs the matching reviewed source and Rules cutover. */
internal class AdminGrantHttpTransport(
    private val auth: FirebaseAuth,
    private val context: AdminGrantContext,
    private val isCurrentVerifiedContext: () -> Boolean,
    emulatorPort: Int? = null,
) : AdminGrantTransport {
    private val endpoint: String
    init {
        context.validate()
        val project=context.projectId
        endpoint=if(emulatorPort!=null){
            require(BuildConfig.BUILD_TYPE=="debug" &&
                ((project=="demo-bikepart-permissions" && emulatorPort in 1..65535) ||
                    (project=="demo-bikepart-ci" && emulatorPort==5001)))
            "http://127.0.0.1:$emulatorPort/$project/asia-south2/iamUpdateGrant"
        }else{
            require((BuildConfig.CONNECTED_STAGING && project=="bikepart-staging-97") ||
                (BuildConfig.BUILD_TYPE=="release" && project=="bikepart-e0528"))
            "https://asia-south2-$project.cloudfunctions.net/iamUpdateGrant"
        }
    }

    override suspend fun update(data: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        context.validate(parseAdminGrantCommand(data))
        fun requireCurrent(actor: com.google.firebase.auth.FirebaseUser? = null) {
            if(!isCurrentVerifiedContext() || auth.currentUser?.uid!=context.actorUid ||
                (actor!=null && auth.currentUser!==actor)) throw AdminGrantTransportFailure("session-changed")
        }
        requireCurrent()
        val actor=auth.currentUser ?: throw AdminGrantTransportFailure("session-changed")
        val token=actor.getIdToken(false).awaitResult().token ?: throw AdminGrantTransportFailure("retry")
        requireCurrent(actor)
        val payload=JSONObject().put("data",data).toString().encodeToByteArray()
        require(payload.size<=ADMIN_GRANT_BODY_LIMIT)
        val request=Request.Builder().url(endpoint).header("Authorization","Bearer $token")
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        val call=adminGrantHttp.newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object: Callback{
                override fun onFailure(call: Call,e: IOException){
                    if(continuation.isActive) continuation.resumeWithException(AdminGrantTransportFailure("retry"))
                }
                override fun onResponse(call: Call,response: Response){
                    try{
                        val result=response.use {
                            requireCurrent(actor)
                            val body=it.body ?: throw AdminGrantTransportFailure("retry")
                            if(body.contentLength()>ADMIN_GRANT_BODY_LIMIT)throw AdminGrantTransportFailure("retry")
                            val bytes=body.byteStream().readNBytes(ADMIN_GRANT_BODY_LIMIT+1)
                            if(bytes.size>ADMIN_GRANT_BODY_LIMIT)throw AdminGrantTransportFailure("retry")
                            val decoded=JSONObject(bytes.decodeToString())
                            requireCurrent(actor)
                            parseAdminGrantCallableResponse(it.code,decoded)
                        }
                        if(continuation.isActive) continuation.resume(result)
                    }catch(error: Exception){
                        if(continuation.isActive) continuation.resumeWithException(
                            if(error is AdminGrantTransportFailure)error else AdminGrantTransportFailure("retry"))
                    }
                }
            })
        }
    }
}
