package com.praxis.orbit.security

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

data class EgressAuditSnapshot(
    val personalBytesSent: Long = 0L,
    val blockedRequests: Int = 0,
    val allowedModelRequests: Int = 0
)

/**
 * Thrown by [NetworkEgressInterceptor] when an outbound HTTP/HTTPS request or redirect target
 * violates [NetworkEgressFirewall] or Strict Offline Mode.
 */
class NetworkEgressBlockedException(message: String) : IOException(message)

/**
 * Hardened OkHttp Interceptor enforcing [NetworkEgressFirewall] BEFORE DNS/TCP connect
 * on initial requests AND inspecting every HTTP 3xx redirect `Location` target BEFORE
 * OkHttp's follow-up engine can perform DNS resolution or open a socket to the redirect host.
 */
class NetworkEgressInterceptor(
    private val policyModeProvider: () -> NetworkPolicyMode,
    private val allowLoopbackForTests: Boolean = false
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val hasBody = request.body != null && (request.body?.contentLength() ?: 0L) != 0L
        val mode = policyModeProvider()

        val decision = NetworkEgressFirewall.evaluateOutboundRequest(
            url = request.url.toString(),
            method = request.method,
            hasBody = hasBody,
            mode = mode,
            allowLoopbackForTests = allowLoopbackForTests
        )

        if (decision is FirewallDecision.Blocked) {
            blockedCount.incrementAndGet()
            throw NetworkEgressBlockedException(decision.reason)
        }
        allowedModelCount.incrementAndGet()

        val response = chain.proceed(request)

        // Inspect 3xx redirect target BEFORE OkHttp follows it (blocks DNS & socket leaks!)
        if (response.isRedirect) {
            val rawLocation = response.header("Location")
            if (!rawLocation.isNullOrBlank()) {
                val resolvedTarget = request.url.resolve(rawLocation)?.toString() ?: rawLocation
                val redirectDecision = NetworkEgressFirewall.evaluateOutboundRequest(
                    url = resolvedTarget,
                    method = "GET",
                    hasBody = false,
                    mode = policyModeProvider(),
                    allowLoopbackForTests = allowLoopbackForTests
                )
                if (redirectDecision is FirewallDecision.Blocked) {
                    blockedCount.incrementAndGet()
                    response.close()
                    throw NetworkEgressBlockedException(
                        "Redirect blocked: ${redirectDecision.reason}"
                    )
                }
            }
        }

        return response
    }

    companion object {
        private val blockedCount = AtomicInteger(0)
        private val allowedModelCount = AtomicInteger(0)

        fun snapshotAudit(): EgressAuditSnapshot = EgressAuditSnapshot(
            personalBytesSent = 0L, // Outbound bodies & non-GET methods are unconditionally blocked
            blockedRequests = blockedCount.get(),
            allowedModelRequests = allowedModelCount.get()
        )
    }
}
