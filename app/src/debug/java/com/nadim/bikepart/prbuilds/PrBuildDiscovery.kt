package com.nadim.bikepart.prbuilds

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val PR_BUILD_REPOSITORY = "nadimakhtar97/bikepart"
private val commitSha = Regex("[0-9a-f]{40}")

internal data class PrBuildInfo(
    val number: Int,
    val headSha: String,
    val eligible: Boolean,
    val baseSha: String,
    val runId: Long? = null,
    val runAttempt: Long? = null,
    val status: String? = null,
    val conclusion: String? = null,
    val runUrl: String? = null,
    val artifactAvailable: Boolean = false,
)

/**
 * Offers only the latest checks associated with the current PR head and base. A
 * changed base, fork, unsuccessful run or expired/missing artifact is never
 * advertised as a downloadable checked build. The browser owns GitHub sign-in.
 */
internal class PrBuildDiscovery(private val get: suspend (String) -> String) {
    suspend fun find(number: Int): PrBuildInfo {
        require(number in 1..999_999_999)
        val pr = parse(get("/pulls/$number"))
        val head = pr.obj("head").str("sha")
        val base = pr.obj("base").str("sha")
        require(pr.num("number") == number.toLong() && commitSha.matches(head) && commitSha.matches(base))
        val eligible = pr.str("state") == "open" &&
            pr.obj("head").obj("repo").str("full_name") == PR_BUILD_REPOSITORY &&
            pr.obj("base").obj("repo").str("full_name") == PR_BUILD_REPOSITORY &&
            pr.obj("base").str("ref") == "develop"
        val info = PrBuildInfo(number, head, eligible, base)
        if (!eligible) return info
        val response = parse(get("/actions/workflows/pr-checks.yml/runs?event=pull_request&head_sha=$head&per_page=100"))
        val runs = response.arr("workflow_runs")
        // Avoid silently choosing an older run if the result is incomplete.
        if ((response.num("total_count") ?: Long.MAX_VALUE) > runs.size) return info
        val run = runs.filterIsInstance<JsonObject>().filter {
            it.str("event") == "pull_request" && it.str("display_title") != "Ignored label activity" && it.str("head_sha") == head &&
                it.obj("head_repository").str("full_name") == PR_BUILD_REPOSITORY &&
                it.arr("pull_requests").filterIsInstance<JsonObject>().any { assoc ->
                    assoc.num("number") == number.toLong() && assoc.obj("head").str("sha") == head &&
                        assoc.obj("base").str("sha") == base && assoc.obj("base").str("ref") == "develop"
                }
        }.maxByOrNull { it.num("id") ?: -1 } ?: return info
        val id = run.num("id")?.takeIf { it > 0 } ?: return info
        val attempt = run.num("run_attempt")?.takeIf { it > 0 } ?: return info
        val status = run.str("status").takeIf { it in setOf("completed", "in_progress", "queued", "waiting", "pending", "requested") }
        val conclusion = run.str("conclusion").takeIf {
            it in setOf("success", "failure", "cancelled", "timed_out", "neutral", "skipped", "action_required", "startup_failure", "stale")
        }
        val result = info.copy(status = status, conclusion = conclusion, runId = id, runAttempt = attempt,
            runUrl = "https://github.com/$PR_BUILD_REPOSITORY/actions/runs/$id")
        if (status != "completed" || conclusion != "success") return result
        val artifacts = parse(get("/actions/runs/$id/artifacts?per_page=100")).arr("artifacts")
        val matching = artifacts.filterIsInstance<JsonObject>().filter {
            it.str("name") == "bikepart-pr-$number-$head-$attempt"
        }
        return result.copy(artifactAvailable = matching.size == 1 &&
            matching.single()["expired"] == JsonPrimitive(false))
    }

    private fun parse(body: String): JsonObject = Json.parseToJsonElement(body) as? JsonObject
        ?: throw IOException("Invalid public build response")

    private fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
    private fun JsonObject.arr(key: String) = get(key) as? JsonArray ?: JsonArray(emptyList())
    private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun JsonObject.num(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
}
