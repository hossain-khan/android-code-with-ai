package dev.hossain.codematex.work

import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Classified terminal or retryable outcome of a [ModelDownloadWorker] execution.
 */
sealed interface DownloadOutcome {
    /** Download and verification finished successfully. */
    data object Completed : DownloadOutcome

    /** Download was interrupted by a transient or network condition and will retry automatically. */
    data object Paused : DownloadOutcome

    /** Download was explicitly cancelled by the user or application. */
    data object Cancelled : DownloadOutcome

    /** Download failed permanently or exhausted retries. */
    data class Failed(
        val reason: String,
    ) : DownloadOutcome
}

/**
 * Pure policy mapping download errors, worker stop state, retry count, and network availability
 * to a user-visible [DownloadOutcome].
 */
object DownloadOutcomePolicy {
    const val MAX_RETRIES = 5

    /** Matches `WorkInfo.STOP_REASON_CANCELLED_BY_APP` without requiring API-level imports here. */
    const val STOP_REASON_CANCELLED_BY_APP = 1

    fun evaluate(
        error: Throwable?,
        isStopped: Boolean,
        runAttemptCount: Int,
        isNetworkAvailable: Boolean,
        maxRetries: Int = MAX_RETRIES,
        stopReason: Int? = null,
    ): DownloadOutcome {
        if (error == null && !isStopped) {
            return DownloadOutcome.Completed
        }

        if (isStopped) {
            if (stopReason == STOP_REASON_CANCELLED_BY_APP) {
                return DownloadOutcome.Cancelled
            }
            return if (!isNetworkAvailable) {
                DownloadOutcome.Paused
            } else {
                DownloadOutcome.Cancelled
            }
        }

        if (error is CancellationException) {
            return DownloadOutcome.Cancelled
        }

        val effectiveError = error ?: IllegalStateException("Download failed")
        val canRetry =
            (ModelDownloadWorker.isRetryable(effectiveError) || !isNetworkAvailable) &&
                runAttemptCount < maxRetries

        return if (canRetry) {
            DownloadOutcome.Paused
        } else {
            DownloadOutcome.Failed(humanReadableReason(effectiveError))
        }
    }

    /**
     * Converts a download exception into a concise, human-readable message for notifications and cards.
     */
    fun humanReadableReason(error: Throwable): String =
        when (error) {
            is ModelDownloadException.HttpError -> {
                when (error.responseCode) {
                    401, 403 -> "Access denied (HTTP ${error.responseCode}). Check model permissions."
                    404 -> "Model file not found (HTTP 404)."
                    else -> "Server error (HTTP ${error.responseCode})."
                }
            }

            is ModelDownloadException.InsufficientStorage -> {
                "Not enough free storage space for this model."
            }

            is ModelDownloadException.ChecksumMismatch -> {
                "Downloaded file verification failed."
            }

            is ModelDownloadException.InstallationFailure -> {
                "Failed to save model file to storage."
            }

            is ModelDownloadException.MalformedInput -> {
                "Invalid download configuration."
            }

            is ModelDownloadException.NetworkFailure,
            is IOException,
            -> {
                "Network connection interrupted."
            }

            else -> {
                error.localizedMessage ?: error.message ?: "Download failed."
            }
        }
}
