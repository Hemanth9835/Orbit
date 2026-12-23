package com.praxis.orbit.modelmanager

import com.praxis.orbit.security.FirewallDecision
import com.praxis.orbit.security.NetworkEgressBlockedException
import com.praxis.orbit.security.NetworkEgressFirewall
import com.praxis.orbit.security.NetworkEgressInterceptor
import com.praxis.orbit.security.NetworkPolicyMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val attempt: Int
)

sealed interface DownloadOutcome {
    data class Completed(val file: File, val totalBytes: Long) : DownloadOutcome
    data class Cancelled(val partialBytes: Long) : DownloadOutcome
    data class Failed(
        val reason: String,
        val partialBytes: Long,
        val retryable: Boolean
    ) : DownloadOutcome
}

/**
 * OkHttp-based HTTPS model downloader supporting HTTP Range resume, throttled progress updates,
 * immediate cancellation, max-byte overflow protection, and socket-level redirect firewall enforcement.
 */
class ModelDownloader(
    private val client: OkHttpClient? = null,
    private val maxRetries: Int = 2,
    private val retryDelayMillis: Long = 1000L,
    private val allowLoopbackHttpForTests: Boolean = false
) {

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var cancelRequested: Boolean = false

    @Volatile
    private var activePolicyMode: NetworkPolicyMode = NetworkPolicyMode.MODEL_DOWNLOAD_ONLY

    private val httpClient: OkHttpClient by lazy {
        val base = client ?: defaultClient(
            policyModeProvider = { activePolicyMode },
            allowLoopbackForTests = allowLoopbackHttpForTests
        )
        // Always ensure NetworkEgressInterceptor is installed on BOTH application and network chains
        // (blocks initial requests before DNS and blocks 3xx redirect Location headers before follow-up DNS/TCP)
        val hasAppInterceptor = base.interceptors.any { it is NetworkEgressInterceptor }
        val hasNetInterceptor = base.networkInterceptors.any { it is NetworkEgressInterceptor }
        if (hasAppInterceptor && hasNetInterceptor) {
            base
        } else {
            val interceptor = NetworkEgressInterceptor(
                policyModeProvider = { activePolicyMode },
                allowLoopbackForTests = allowLoopbackHttpForTests
            )
            base.newBuilder().apply {
                if (!hasAppInterceptor) addInterceptor(interceptor)
                if (!hasNetInterceptor) addNetworkInterceptor(interceptor)
            }.build()
        }
    }

    fun cancelActiveDownload() {
        cancelRequested = true
        activeCall?.cancel()
    }

    suspend fun download(
        manifest: ModelManifest,
        partialFile: File,
        networkPolicyMode: NetworkPolicyMode = NetworkPolicyMode.MODEL_DOWNLOAD_ONLY,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadOutcome {
        cancelRequested = false
        activePolicyMode = networkPolicyMode
        val firewallDecision = NetworkEgressFirewall.evaluateOutboundRequest(
            url = manifest.downloadUrl,
            method = "GET",
            hasBody = false,
            mode = networkPolicyMode,
            allowLoopbackForTests = allowLoopbackHttpForTests
        )
        if (firewallDecision is FirewallDecision.Blocked) {
            return DownloadOutcome.Failed(
                reason = firewallDecision.reason,
                partialBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
                retryable = false
            )
        }
        if (!ModelManifestValidator.isAllowedDownloadUrl(manifest.downloadUrl, allowLoopbackHttpForTests)) {
            return DownloadOutcome.Failed(
                reason = "Blocked non-HTTPS model download URL.",
                partialBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
                retryable = false
            )
        }

        val existingLength = partialFile.takeIf { it.exists() }?.length() ?: 0L
        if (existingLength == manifest.sizeBytes) {
            onProgress(DownloadProgress(existingLength, manifest.sizeBytes, attempt = 1))
            return DownloadOutcome.Completed(partialFile, existingLength)
        }

        var lastError = "Download failed."
        for (attempt in 1..(maxRetries + 1)) {
            if (cancelRequested) {
                return DownloadOutcome.Cancelled(partialFile.takeIf { it.exists() }?.length() ?: 0L)
            }
            coroutineContext.ensureActive()
            try {
                val result = executeAttempt(manifest, partialFile, attempt, onProgress)
                if (result != null) return result
            } catch (ce: CancellationException) {
                throw ce
            } catch (blocked: NetworkEgressBlockedException) {
                return DownloadOutcome.Failed(
                    reason = blocked.message ?: "Blocked by NetworkEgressFirewall.",
                    partialBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
                    retryable = false
                )
            } catch (io: IOException) {
                if (cancelRequested) {
                    return DownloadOutcome.Cancelled(partialFile.takeIf { it.exists() }?.length() ?: 0L)
                }
                lastError = io.message ?: "Network error while downloading model."
                if (attempt <= maxRetries) {
                    delay(retryDelayMillis * attempt)
                }
            } finally {
                activeCall = null
            }
        }

        return DownloadOutcome.Failed(
            reason = lastError,
            partialBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
            retryable = true
        )
    }

    private suspend fun executeAttempt(
        manifest: ModelManifest,
        partialFile: File,
        attempt: Int,
        onProgress: (DownloadProgress) -> Unit
    ): DownloadOutcome? = withContext(Dispatchers.IO) {
        val currentOffset = if (partialFile.exists() && partialFile.length() < manifest.sizeBytes) {
            partialFile.length()
        } else {
            if (partialFile.exists() && partialFile.length() > manifest.sizeBytes) {
                partialFile.delete()
            }
            0L
        }

        val requestBuilder = Request.Builder().url(manifest.downloadUrl)
        if (currentOffset > 0L) {
            requestBuilder.header("Range", "bytes=$currentOffset-")
        }

        val call = httpClient.newCall(requestBuilder.build())
        activeCall = call

        call.execute().use { response ->
            val code = response.code
            if (code == 416 && partialFile.exists() && partialFile.length() == manifest.sizeBytes) {
                return@withContext DownloadOutcome.Completed(partialFile, manifest.sizeBytes)
            }
            if (!response.isSuccessful && code != 206) {
                val retryable = code >= 500 || code == 429 || code == 408
                if (retryable && attempt <= maxRetries) {
                    throw IOException("Server returned HTTP $code")
                }
                return@withContext DownloadOutcome.Failed(
                    reason = "Download failed with HTTP $code",
                    partialBytes = partialFile.takeIf { it.exists() }?.length() ?: 0L,
                    retryable = retryable
                )
            }

            val body = response.body ?: throw IOException("Empty HTTP response body.")
            val isResumedAppend = (code == 206 && currentOffset > 0L)
            var totalDownloaded = if (isResumedAppend) currentOffset else 0L
            val expectedTotal = manifest.sizeBytes
            var lastEmitMs = 0L
            var lastEmitPct = -1

            partialFile.parentFile?.mkdirs()
            onProgress(DownloadProgress(totalDownloaded, expectedTotal, attempt))

            FileOutputStream(partialFile, isResumedAppend).use { output ->
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                body.byteStream().use { input ->
                    while (true) {
                        if (cancelRequested) {
                            output.flush()
                            return@withContext DownloadOutcome.Cancelled(totalDownloaded)
                        }
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (totalDownloaded + read > expectedTotal) {
                            output.flush()
                            output.close()
                            partialFile.delete()
                            return@withContext DownloadOutcome.Failed(
                                reason = "Download exceeded manifest size limit (${expectedTotal} bytes); aborted for safety.",
                                partialBytes = 0L,
                                retryable = false
                            )
                        }
                        output.write(buffer, 0, read)
                        totalDownloaded += read

                        val nowMs = System.currentTimeMillis()
                        val pct = if (expectedTotal > 0L) ((totalDownloaded * 100L) / expectedTotal).toInt() else 0
                        if (totalDownloaded >= expectedTotal ||
                            pct > lastEmitPct ||
                            (nowMs - lastEmitMs) >= PROGRESS_THROTTLE_MS
                        ) {
                            lastEmitMs = nowMs
                            lastEmitPct = pct
                            onProgress(DownloadProgress(totalDownloaded, expectedTotal, attempt))
                        }
                    }
                    output.flush()
                }
            }

            if (totalDownloaded < manifest.sizeBytes) {
                throw IOException(
                    "Incomplete transfer: received $totalDownloaded of ${manifest.sizeBytes} bytes."
                )
            }

            DownloadOutcome.Completed(partialFile, totalDownloaded)
        }
    }

    companion object {
        private const val DOWNLOAD_BUFFER_BYTES = 32 * 1024
        private const val PROGRESS_THROTTLE_MS = 200L

        fun defaultClient(
            policyModeProvider: () -> NetworkPolicyMode = { NetworkPolicyMode.MODEL_DOWNLOAD_ONLY },
            allowLoopbackForTests: Boolean = false
        ): OkHttpClient {
            val interceptor = NetworkEgressInterceptor(
                policyModeProvider = policyModeProvider,
                allowLoopbackForTests = allowLoopbackForTests
            )
            return OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor(interceptor)
                .addNetworkInterceptor(interceptor)
                .build()
        }
    }
}
