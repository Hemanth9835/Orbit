package com.praxis.orbit.security

import java.net.URI

enum class NetworkPolicyMode {
    STRICT_OFFLINE,
    MODEL_DOWNLOAD_ONLY,
    READ_ONLY_INGESTION
}

sealed class FirewallDecision {
    data object Allowed : FirewallDecision()
    data class Blocked(val reason: String) : FirewallDecision()
}

/**
 * Protective egress firewall ensuring Orbit vault secrets, chats, and personal data
 * can NEVER be transmitted to external servers.
 */
object NetworkEgressFirewall {

    private val allowedModelHosts = setOf(
        "huggingface.co",
        "cdn-lfs.huggingface.co",
        "cdn-lfs-us-1.huggingface.co",
        "cas-bridge.xethub.hf.co"
    )

    private val allowedReadOnlyIngestionHosts = setOf(
        "gmail.googleapis.com",
        "www.googleapis.com"
    )

    fun evaluateOutboundRequest(
        url: String,
        method: String,
        hasBody: Boolean,
        mode: NetworkPolicyMode,
        allowLoopbackForTests: Boolean = false
    ): FirewallDecision {
        val parsed = try {
            URI(url)
        } catch (_: Exception) {
            return FirewallDecision.Blocked("Malformed URL blocked by NetworkEgressFirewall.")
        }

        val scheme = parsed.scheme?.lowercase()
        val host = parsed.host?.lowercase() ?: ""
        val isLoopback = host == "127.0.0.1" || host == "localhost"

        if (allowLoopbackForTests && isLoopback && (scheme == "http" || scheme == "https")) {
            return FirewallDecision.Allowed
        }

        if (mode == NetworkPolicyMode.STRICT_OFFLINE) {
            return FirewallDecision.Blocked("Blocked by Orbit Strict Offline Mode.")
        }

        if (scheme != "https") {
            return FirewallDecision.Blocked("Only HTTPS requests are permitted.")
        }

        val upperMethod = method.uppercase()
        if (upperMethod != "GET" && upperMethod != "HEAD") {
            return FirewallDecision.Blocked("Outbound $upperMethod requests are forbidden by Read-Only Egress Policy.")
        }

        if (hasBody) {
            return FirewallDecision.Blocked("Request bodies are forbidden to prevent local vault exfiltration.")
        }

        return when (mode) {
            NetworkPolicyMode.MODEL_DOWNLOAD_ONLY -> {
                if (host in allowedModelHosts || host.endsWith(".huggingface.co") || host.endsWith(".hf.co")) {
                    FirewallDecision.Allowed
                } else {
                    FirewallDecision.Blocked("Host '$host' is not on the verified model registry allowlist.")
                }
            }
            NetworkPolicyMode.READ_ONLY_INGESTION -> {
                if (host in allowedReadOnlyIngestionHosts || host in allowedModelHosts) {
                    FirewallDecision.Allowed
                } else {
                    FirewallDecision.Blocked("Host '$host' is blocked in Read-Only Ingestion mode.")
                }
            }
            NetworkPolicyMode.STRICT_OFFLINE -> FirewallDecision.Blocked("Blocked by Orbit Strict Offline Mode.")
        }
    }
}
