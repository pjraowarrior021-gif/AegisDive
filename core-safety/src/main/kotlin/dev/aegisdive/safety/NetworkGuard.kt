package dev.aegisdive.safety

import java.io.IOException
import java.net.InetAddress
import java.net.URI

/**
 * Single outbound network enforcement gate (adapted & hardened from FlowLite-Android).
 *
 * Every HTTP / WebSocket client MUST call [requireAllowedEndpoint] before opening a socket:
 * - Blocks ALL outbound traffic when Strict Offline mode is ON.
 * - Requires HTTPS / WSS for all remote hosts.
 * - Blocks RFC1918 private networks, link-local (169.254.169.254 cloud metadata), and
 *   arbitrary internal addresses (SSRF defense). Loopback `127.0.0.1` / `localhost` is
 *   permitted ONLY when [allowLocalhost] is explicitly enabled by the user (e.g., local Ollama).
 */
object NetworkGuard {

    class StrictOfflineException(message: String = "Blocked by Strict Offline mode.") : IOException(message)
    class UnsafeEndpointException(message: String) : IOException(message)

    data class Policy(
        val strictOffline: Boolean = false,
        val allowLocalhostCustomEndpoint: Boolean = false,
        val allowedHosts: Set<String> = DEFAULT_GOOGLE_HOSTS,
    )

    val DEFAULT_GOOGLE_HOSTS: Set<String> = setOf(
        "generativelanguage.googleapis.com",
    )

    fun requireOnline(policy: Policy) {
        if (policy.strictOffline) {
            throw StrictOfflineException("Outbound request blocked because Strict Offline mode is ON.")
        }
    }

    /**
     * Validates an endpoint URL and returns the normalized string.
     */
    fun requireAllowedEndpoint(rawUrl: String, policy: Policy, enforceDefaultAllowlist: Boolean = true): String {
        requireOnline(policy)
        val trimmed = rawUrl.trim().trimEnd('/')
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            throw UnsafeEndpointException("Invalid URL syntax.")
        }

        if (uri.rawUserInfo != null) {
            throw UnsafeEndpointException("URLs containing userinfo credentials are blocked.")
        }

        val scheme = uri.scheme?.lowercase() ?: throw UnsafeEndpointException("Missing URL scheme.")
        val host = uri.host?.lowercase() ?: throw UnsafeEndpointException("Missing URL host.")

        val normalizedHost = host.removePrefix("[").removeSuffix("]")
        val isLoopback = normalizedHost == "127.0.0.1" || normalizedHost == "localhost" || normalizedHost == "::1"
        if (isLoopback) {
            if (!policy.allowLocalhostCustomEndpoint) {
                throw UnsafeEndpointException("Localhost endpoints are disabled in Settings.")
            }
            if (scheme !in setOf("http", "https", "ws", "wss")) {
                throw UnsafeEndpointException("Unsupported scheme for localhost endpoint.")
            }
            return trimmed
        }

        if (scheme != "https" && scheme != "wss") {
            throw UnsafeEndpointException("Remote endpoints must use HTTPS or WSS.")
        }

        // Reject IP-literal SSRF targets (RFC1918, CGNAT, link-local metadata 169.254.x.x, multicast, unspecified, alternate encodings)
        if (isSuspiciousIpLiteral(host)) {
            throw UnsafeEndpointException("Internal/private IP addresses are blocked.")
        }

        if (enforceDefaultAllowlist && host !in policy.allowedHosts) {
            throw UnsafeEndpointException("Host '$host' is not in the configured allowlist.")
        }

        return trimmed
    }

    private fun isSuspiciousIpLiteral(host: String): Boolean {
        val cleaned = host.removePrefix("[").removeSuffix("]")
        val looksLikeIpv4 = cleaned.matches(Regex("""^\d{1,3}(\.\d{1,3}){3}$"""))
        val looksLikeNumericOrHexIp = cleaned.matches(Regex("""^(0x[0-9a-f]+|\d+(\.\d+){0,3})$"""))
        val looksLikeIpv6 = cleaned.contains(':')
        if (!looksLikeIpv4 && !looksLikeNumericOrHexIp && !looksLikeIpv6) return false
        if (looksLikeNumericOrHexIp && !looksLikeIpv4) return true

        return runCatching {
            val addr = InetAddress.getByName(cleaned)
            val bytes = addr.address
            val isCgnat = bytes.size == 4 && (bytes[0].toInt() and 0xFF) == 100 && ((bytes[1].toInt() and 0xFF) in 64..127)
            addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress ||
                isCgnat
        }.getOrDefault(true)
    }
}
