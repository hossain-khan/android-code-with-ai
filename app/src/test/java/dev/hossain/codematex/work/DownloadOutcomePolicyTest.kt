package dev.hossain.codematex.work

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import org.junit.Test
import java.io.IOException

class DownloadOutcomePolicyTest {
    @Test
    fun `no error and not stopped returns Completed`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = null,
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Completed)
    }

    @Test
    fun `network error below max retries returns Paused`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.NetworkFailure(IOException("Connection reset")),
                isStopped = false,
                runAttemptCount = 1,
                isNetworkAvailable = false,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Paused)
    }

    @Test
    fun `5xx error below max retries returns Paused`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(503),
                isStopped = false,
                runAttemptCount = 2,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Paused)
    }

    @Test
    fun `5xx error at max retries returns Failed`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(503),
                isStopped = false,
                runAttemptCount = DownloadOutcomePolicy.MAX_RETRIES,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Failed("Server error (HTTP 503)."))
    }

    @Test
    fun `4xx error returns Failed immediately`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(404),
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Failed("Model file not found (HTTP 404)."))
    }

    @Test
    fun `403 error returns human-readable Failed`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(403),
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(
            DownloadOutcome.Failed("Access denied (HTTP 403). Check model permissions."),
        )
    }

    @Test
    fun `user cancel when stopped and online returns Cancelled`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = CancellationException("Cancelled"),
                isStopped = true,
                runAttemptCount = 0,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Cancelled)
    }

    @Test
    fun `explicit app cancel while offline returns Cancelled`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = CancellationException("Cancelled"),
                isStopped = true,
                runAttemptCount = 0,
                isNetworkAvailable = false,
                stopReason = DownloadOutcomePolicy.STOP_REASON_CANCELLED_BY_APP,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Cancelled)
    }

    @Test
    fun `worker stopped while offline returns Paused`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = CancellationException("Network lost"),
                isStopped = true,
                runAttemptCount = 0,
                isNetworkAvailable = false,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Paused)
    }

    @Test
    fun `worker stopped for connectivity constraint returns Paused even when online`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = CancellationException("Constraint unmet"),
                isStopped = true,
                runAttemptCount = 0,
                isNetworkAvailable = true,
                stopReason = DownloadOutcomePolicy.STOP_REASON_CONSTRAINT_CONNECTIVITY,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Paused)
    }

    @Test
    fun `permanent 404 or checksum error while offline returns Failed not Paused`() {
        val notFoundOutcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(404),
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = false,
            )
        val checksumOutcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.ChecksumMismatch("abc", "def"),
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = false,
            )

        assertThat(notFoundOutcome).isEqualTo(DownloadOutcome.Failed("Model file not found (HTTP 404)."))
        assertThat(checksumOutcome).isEqualTo(DownloadOutcome.Failed("Downloaded file verification failed."))
    }

    @Test
    fun `transient IOException while network is available returns Paused`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = IOException("Socket timeout"),
                isStopped = false,
                runAttemptCount = 1,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Paused)
    }

    @Test
    fun `400 client error is labeled as request error not server error`() {
        val outcome =
            DownloadOutcomePolicy.evaluate(
                error = ModelDownloadException.HttpError(400),
                isStopped = false,
                runAttemptCount = 0,
                isNetworkAvailable = true,
            )

        assertThat(outcome).isEqualTo(DownloadOutcome.Failed("Download request error (HTTP 400)."))
    }

    @Test
    fun `humanReadableReason formats remaining permanent and retry-exhausted errors`() {
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.HttpError(408)))
            .isEqualTo("Request timed out (HTTP 408).")
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.HttpError(429)))
            .isEqualTo("Rate limited (HTTP 429). Try again later.")
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.HttpError(301)))
            .isEqualTo("HTTP error (301).")
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.InsufficientStorage(10L, 20L)))
            .isEqualTo("Not enough free storage space for this model.")
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.InstallationFailure(IOException("disk"))))
            .isEqualTo("Failed to save model file to storage.")
        assertThat(DownloadOutcomePolicy.humanReadableReason(ModelDownloadException.MalformedInput("bad url")))
            .isEqualTo("Invalid download configuration.")
        assertThat(DownloadOutcomePolicy.humanReadableReason(IOException("reset")))
            .isEqualTo("Network connection interrupted.")
    }
}
