package gh.codespace.ssh.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaAndIdleTimeoutTest {

    @Test
    fun defaultIdleTimeoutConstantIsFifteenMinutes() {
        assertEquals(15, GitHubCodespacesClient.DEFAULT_IDLE_TIMEOUT_MINUTES)
        assertEquals(5, GitHubCodespacesClient.MIN_IDLE_TIMEOUT_MINUTES)
        assertEquals(240, GitHubCodespacesClient.MAX_IDLE_TIMEOUT_MINUTES)
    }

    @Test
    fun quotaLimitDetectionMatchesBillingAndQuotaErrors() {
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(402, "Payment Required"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(403, "You have reached your spending limit for Codespaces"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(422, "Free quota exceeded for this billing period"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(403, "Your included usage limit has been reached"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(-1, "Error: codespaces are disabled due to billing issue"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(-1, "Insufficient core hours remaining on account"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(-1, "core-hour quota exhausted"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(-1, "Account limit reached for GitHub Codespaces"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitErrorText("budget exceeded for codespaces"))

        val err = ApiResult.Error("You have reached your spending limit.", code = 403)
        assertTrue(err.isQuotaOrLimitError)
        assertFalse(err.isRateLimited)
    }

    @Test
    fun quotaLimitDetectionExcludesTransientAndUnrelatedErrors() {
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(404, "Not Found"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(401, "Bad credentials"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(500, "Internal Server Error"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(403, "API rate limit exceeded for user"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(403, "You have exceeded a secondary rate limit."))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(429, "Too many requests"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(-1, "No internet connection"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(-1, "Connection timed out"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(-1, "Auth fail"))
        assertFalse(GitHubCodespacesClient.isQuotaLimitError(-1, ""))

        val rateLimited = ApiResult.Error("API rate limit exceeded", code = 403)
        assertFalse(rateLimited.isQuotaOrLimitError)
        assertTrue(rateLimited.isRateLimited)
    }

    @Test
    fun formatQuotaLimitErrorProducesActionableNonDuplicatedMessage() {
        assertEquals(
            GitHubCodespacesClient.QUOTA_LIMIT_MESSAGE,
            GitHubCodespacesClient.formatQuotaLimitError("")
        )
        assertEquals(
            GitHubCodespacesClient.QUOTA_LIMIT_MESSAGE,
            GitHubCodespacesClient.formatQuotaLimitError("GitHub API HTTP 402")
        )
        val formatted = GitHubCodespacesClient.formatQuotaLimitError("You have reached your spending limit")
        assertTrue(formatted.contains("spending limit"))
        assertTrue(formatted.contains("Stopping retries"))
        assertEquals(formatted, GitHubCodespacesClient.formatQuotaLimitError(formatted))
    }

    @Test
    fun createCodespacePayloadUsesFifteenMinuteIdleTimeoutByDefault() {
        val defaultPayload = GitHubCodespacesClient.buildCreateCodespacePayload(
            ref = "main",
            machine = "basicLinux32gb"
        )
        assertTrue(defaultPayload.contains("\"idle_timeout_minutes\":15"))
        assertTrue(defaultPayload.contains("\"ref\":\"main\""))
        assertTrue(defaultPayload.contains("\"machine\":\"basicLinux32gb\""))

        val clampedLow = GitHubCodespacesClient.buildCreateCodespacePayload(idleTimeoutMinutes = 1)
        assertTrue(clampedLow.contains("\"idle_timeout_minutes\":5"))

        val clampedHigh = GitHubCodespacesClient.buildCreateCodespacePayload(idleTimeoutMinutes = 999)
        assertTrue(clampedHigh.contains("\"idle_timeout_minutes\":240"))

        val omitted = GitHubCodespacesClient.buildCreateCodespacePayload(
            ref = "main",
            includeIdleTimeout = false
        )
        assertFalse(omitted.contains("idle_timeout_minutes"))
    }

    @Test
    fun parseApiErrorMessageIncludesNestedValidationDetail() {
        val body = """{"message":"Validation Failed","errors":[{"message":"You have reached your spending limit"}]}"""
        val parsed = GitHubCodespacesClient.parseApiErrorMessage(body, 422)
        assertTrue(parsed.contains("Validation Failed"))
        assertTrue(parsed.contains("spending limit"))
        assertTrue(GitHubCodespacesClient.isQuotaLimitError(422, parsed))
    }
}
