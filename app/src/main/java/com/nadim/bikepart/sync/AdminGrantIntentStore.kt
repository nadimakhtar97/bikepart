package com.nadim.bikepart.sync

import android.util.AtomicFile
import com.nadim.bikepart.shop.canonicalLiveJson
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** One exact reviewed direct Admin mutation per account/shop, retained in
 * private no-backup storage before send. A workspace change does not silently
 * create a new operation or replay a command in a different dataset. The host
 * must resolve any unconfirmed prior intent against verified server evidence. */
internal class AdminGrantIntentStore(private val root: File) {
    private fun file(context: AdminGrantContext): AtomicFile {
        context.validate()
        // Keep key stable across workspace changes so an unresolved earlier
        // intent cannot be hidden by opening a new dataset/epoch.
        val identity=JSONArray().put("bikepart-admin-grant-v1").put(context.projectId)
            .put(context.shopId).put(context.actorUid)
        val key=MessageDigest.getInstance("SHA-256").digest(canonicalLiveJson(identity).encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(root,"$key.json"))
    }

    fun read(context: AdminGrantContext): AdminGrantCommand? = synchronized(lock) {
        val atomic=file(context)
        val stream=try { atomic.openRead() } catch (missing: FileNotFoundException) {
            if (atomic.baseFile.exists()) throw missing
            return@synchronized null
        }
        val data=stream.use {
            check(it.channel.size() in 1..8192) { "iam-grant-intent-invalid" }
            JSONObject(it.readBytes().decodeToString())
        }
        check(data.keys().asSequence().toSet()==setOf("schemaVersion","context","command") &&
            data.get("schemaVersion")==1) { "iam-grant-intent-invalid" }
        check(parseAdminGrantContext(data.getJSONObject("context"))==context) { "iam-grant-context-changed" }
        parseAdminGrantCommand(data.getJSONObject("command")).also { context.validate(it) }
    }

    fun retain(context: AdminGrantContext,candidate: AdminGrantCommand): AdminGrantCommand = synchronized(lock) {
        val normalized=candidate.normalized()
        context.validate(normalized)
        val existing=read(context)
        if (existing!=null) {
            check(existing.copy(mutationId=normalized.mutationId)==normalized) { "iam-grant-intent-changed" }
            return@synchronized existing
        }
        check(root.isDirectory || root.mkdirs())
        val atomic=file(context)
        val bytes=JSONObject().put("schemaVersion",1).put("context",context.json())
            .put("command",normalized.json()).toString().encodeToByteArray()
        check(bytes.size<=8192)
        val output=atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
        check(read(context)==normalized) { "iam-grant-intent-not-retained" }
        normalized
    }

    /** Only retire after the verified callable's exact successful response.
     * The host still refreshes current membership before showing Saved. */
    fun confirm(context: AdminGrantContext,confirmed: AdminGrantConfirmation): Boolean = synchronized(lock) {
        val command=confirmed.command.normalized()
        if (confirmed.grantRevision!=command.expectedGrantRevision+1 || read(context)!=command) return@synchronized false
        file(context).delete()
        check(read(context)==null) { "iam-grant-intent-not-retired" }
        true
    }

    /** These explicit failures prove no operation receipt exists for this
     * exact authorized command. Denial/network/unknown outcomes are not safe
     * evidence to discard; never call this on a locally guessed error. */
    fun confirmRejected(context: AdminGrantContext,command: AdminGrantCommand,verifiedReason: String): Boolean = synchronized(lock) {
        if (verifiedReason !in setOf("stale-revision","stale-grants","invalid-revision","no-change") ||
            read(context)!=command.normalized()) return@synchronized false
        file(context).delete()
        check(read(context)==null) { "iam-grant-intent-not-retired" }
        true
    }

    companion object { private val lock=Any() }
}
