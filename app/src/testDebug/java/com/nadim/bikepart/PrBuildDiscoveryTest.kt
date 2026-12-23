package com.nadim.bikepart

import com.nadim.bikepart.prbuilds.PrBuildDiscovery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrBuildDiscoveryTest {
    private val head = "a".repeat(40)
    private val base = "b".repeat(40)
    private val tested = "c".repeat(40)

    private fun pr(repository: String = "nadimakhtar97/bikepart") =
        """{"number":251,"state":"open","head":{"sha":"$head","repo":{"full_name":"$repository"}},"base":{"sha":"$base","ref":"develop","repo":{"full_name":"nadimakhtar97/bikepart"}}}"""

    private fun runs(status: String = "completed", conclusion: String = "success", runBase: String = base) =
        """{"total_count":1,"workflow_runs":[{"id":123,"run_attempt":2,"event":"pull_request","head_sha":"$head","head_repository":{"full_name":"nadimakhtar97/bikepart"},"status":"$status","conclusion":"$conclusion","pull_requests":[{"number":251,"head":{"sha":"$head"},"base":{"sha":"$runBase","ref":"develop"}}]}]}"""

    private fun artifacts(expired: Boolean = false) =
        """{"artifacts":[{"name":"bikepart-pr-251-${head}-2","expired":$expired}]}"""

    @Test fun offersOnlyCurrentSameRepositorySuccessfulRunWithUnexpiredArtifact() = runBlocking {
        val requests = mutableListOf<String>()
        val discovery = PrBuildDiscovery { path ->
            requests += path
            when {
                path == "/pulls/251" -> pr()
                path.startsWith("/actions/workflows/pr-checks.yml/runs?") -> runs()
                path == "/actions/runs/123/artifacts?per_page=100" -> artifacts()
                else -> error("Unexpected path")
            }
        }
        val result = discovery.find(251)
        assertEquals(head, result.headSha)
        assertEquals("success", result.conclusion)
        assertEquals("https://github.com/nadimakhtar97/bikepart/actions/runs/123", result.runUrl)
        assertTrue(result.artifactAvailable)
        assertTrue(requests[1].contains(head))
    }

    @Test fun unrelatedLabelActivityDoesNotHideTheLatestRequestedBuild() = runBlocking {
        val good = runs().substringAfter("\"workflow_runs\":[").dropLast(2)
        val ignored = good.replace("\"id\":123", "\"id\":124,\"display_title\":\"Ignored label activity\"")
        val discovery = PrBuildDiscovery { path ->
            when {
                path == "/pulls/251" -> pr()
                path.contains("/runs?") -> """{"total_count":2,"workflow_runs":[$good,$ignored]}"""
                path == "/actions/runs/123/artifacts?per_page=100" -> artifacts()
                else -> error("Unexpected request")
            }
        }
        assertTrue(discovery.find(251).artifactAvailable)
    }

    @Test fun staleBaseAndExpiredArtifactAreNotOffered() = runBlocking {
        val stale = PrBuildDiscovery { path ->
            if (path == "/pulls/251") pr() else runs(runBase = tested)
        }.find(251)
        assertFalse(stale.artifactAvailable)
        val expired = PrBuildDiscovery { path ->
            when {
                path == "/pulls/251" -> pr()
                path.contains("/runs?") -> runs()
                else -> artifacts(expired = true)
            }
        }.find(251)
        assertFalse(expired.artifactAvailable)
    }

    @Test fun forkAndFailedRunAreNotOffered() = runBlocking {
        val fork = PrBuildDiscovery { path ->
            check(path == "/pulls/251")
            pr("other/bikepart")
        }.find(251)
        assertFalse(fork.artifactAvailable)
        val failed = PrBuildDiscovery { path ->
            when {
                path == "/pulls/251" -> pr()
                path.contains("/runs?") -> runs(conclusion = "failure")
                else -> error("Failed checks must not offer downloads")
            }
        }.find(251)
        assertFalse(failed.artifactAvailable)
        assertEquals("failure", failed.conclusion)
    }
}
