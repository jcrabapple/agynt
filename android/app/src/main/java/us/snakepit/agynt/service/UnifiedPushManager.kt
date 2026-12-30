package us.snakepit.agynt.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import us.snakepit.agynt.data.AgyntPreferences
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

data class UnifiedPushDistributor(
    val packageName: String,
    val label: String,
    val isNtfy: Boolean,
)

data class UnifiedPushEndpoint(
    val fullEndpoint: String,
    val serverUrl: String,
    val topic: String,
)

data class ParsedPushMessage(
    val title: String,
    val message: String,
    val messageId: String? = null,
)

object UnifiedPushEndpointParser {
    private val numericLabelRegex = Regex("^(?:0[xX][0-9a-fA-F]+|[0-9]+)$")
    private val canonicalOctetRegex = Regex("^(?:0|[1-9][0-9]{0,2})$")

    fun parse(endpoint: String, allowPrivateHosts: Boolean = false): UnifiedPushEndpoint? {
        val trimmed = endpoint.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https") return null
        if (uri.rawUserInfo != null) return null
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if (!isAllowedHost(host, allowPrivateHosts = allowPrivateHosts)) return null
        val rawPath = uri.rawPath.orEmpty().trimEnd('/')
        val lastSlash = rawPath.lastIndexOf('/')
        if (lastSlash < 0 || lastSlash == rawPath.lastIndex) return null
        val prefix = rawPath.substring(0, lastSlash)
        val topic = rawPath.substring(lastSlash + 1).takeIf { it.isNotBlank() } ?: return null
        return UnifiedPushEndpoint(
            fullEndpoint = trimmed,
            serverUrl = "$scheme://$authority$prefix",
            topic = topic,
        )
    }

    private fun isAllowedHost(rawHost: String, allowPrivateHosts: Boolean): Boolean {
        val bare = rawHost
            .trim()
            .removePrefix("[")
            .removeSuffix("]")
            .substringBefore('%')
            .trimEnd('.')
            .lowercase()
        if (bare.isEmpty()) return false
        if (bare == "localhost" ||
            bare.endsWith(".localhost") ||
            bare.endsWith(".localhost.localdomain") ||
            bare == "localhost.localdomain" ||
            bare == "ip6-localhost" ||
            bare == "ip6-loopback"
        ) {
            return false
        }

        if (bare.contains(':')) {
            val addr = runCatching { InetAddress.getByName(bare) }.getOrNull() ?: return false
            return isAllowedInetAddress(addr, allowPrivateHosts = allowPrivateHosts)
        }

        val labels = bare.split('.')
        if (labels.all { numericLabelRegex.matches(it) }) {
            if (labels.size != 4 || labels.any { !canonicalOctetRegex.matches(it) }) {
                return false
            }
            val octets = labels.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return isAllowedIpv4Octets(
                b0 = octets[0],
                b1 = octets[1],
                allowPrivateHosts = allowPrivateHosts,
            )
        }

        return true
    }

    private fun isAllowedInetAddress(addr: InetAddress, allowPrivateHosts: Boolean): Boolean {
        if (addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        return when (addr) {
            is Inet4Address -> {
                val bytes = addr.address
                isAllowedIpv4Octets(
                    b0 = bytes[0].toInt() and 0xff,
                    b1 = bytes[1].toInt() and 0xff,
                    allowPrivateHosts = allowPrivateHosts,
                )
            }
            is Inet6Address -> {
                val bytes = addr.address
                val b0 = bytes[0].toInt() and 0xff
                val isUniqueLocal = (b0 and 0xfe) == 0xfc
                if (addr.isSiteLocalAddress || isUniqueLocal) {
                    return allowPrivateHosts
                }
                val isIpv4Compatible = (0 until 12).all { bytes[it].toInt() == 0 }
                if (isIpv4Compatible) {
                    return isAllowedIpv4Octets(
                        b0 = bytes[12].toInt() and 0xff,
                        b1 = bytes[13].toInt() and 0xff,
                        allowPrivateHosts = allowPrivateHosts,
                    )
                }
                true
            }
            else -> false
        }
    }

    private fun isAllowedIpv4Octets(b0: Int, b1: Int, allowPrivateHosts: Boolean): Boolean {
        // Always reject unspecified (0.0.0.0/8), loopback (127.0.0.0/8),
        // link-local (169.254.0.0/16), and multicast/reserved (224.0.0.0/3).
        if (b0 == 0 || b0 == 127 || (b0 == 169 && b1 == 254) || b0 >= 224) {
            return false
        }
        // RFC1918 (10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16) and CGNAT (100.64.0.0/10).
        val isPrivate = b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 100 && b1 in 64..127)
        if (isPrivate) {
            return allowPrivateHosts
        }
        return true
    }
}

object UnifiedPushPayloadParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): ParsedPushMessage? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        NtfyPushParser.parseLine(trimmed)?.let {
            return ParsedPushMessage(
                title = it.title,
                message = it.message,
                messageId = it.id,
            )
        }

        if (trimmed.startsWith("{")) {
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            if (obj != null) {
                val message = obj["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (message != null) {
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: DEFAULT_TITLE
                    val msgId = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: obj["message_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    return ParsedPushMessage(
                        title = title,
                        message = message,
                        messageId = msgId,
                    )
                }
            }
        }

        return ParsedPushMessage(title = DEFAULT_TITLE, message = trimmed)
    }

    private const val DEFAULT_TITLE = "Remote Push Alert"
}

object UnifiedPushManager {
    const val NTFY_PACKAGE = "io.heckel.ntfy"
    const val ACTION_REGISTER = "org.unifiedpush.android.distributor.REGISTER"
    const val ACTION_UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"
    const val EXTRA_TOKEN = "token"
    const val EXTRA_APPLICATION = "application"
    const val EXTRA_MESSAGE = "message"
    const val EXTRA_FEATURES = "features"
    const val EXTRA_PI = "pi"
    const val FEATURE_BYTES_MESSAGE = "org.unifiedpush.android.distributor.feature.BYTES_MESSAGE"

    fun detectDistributors(context: Context): List<UnifiedPushDistributor> {
        val pm = context.packageManager
        val queryIntent = Intent(ACTION_REGISTER)
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryBroadcastReceivers(queryIntent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(queryIntent, 0)
        }
        val byPackage = LinkedHashMap<String, UnifiedPushDistributor>()
        for (info in resolveInfos) {
            val pkg = info.activityInfo?.packageName?.takeIf { it.isNotBlank() } ?: continue
            if (byPackage.containsKey(pkg)) continue
            val label = runCatching {
                pm.getApplicationLabel(info.activityInfo.applicationInfo).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
            val isNtfy = pkg == NTFY_PACKAGE ||
                pkg.contains("ntfy", ignoreCase = true) ||
                label.contains("ntfy", ignoreCase = true)
            byPackage[pkg] = UnifiedPushDistributor(
                packageName = pkg,
                label = label,
                isNtfy = isNtfy,
            )
        }
        return byPackage.values.sortedWith(
            compareByDescending<UnifiedPushDistributor> { it.packageName == NTFY_PACKAGE }
                .thenByDescending { it.isNtfy }
                .thenBy { it.label.lowercase() },
        )
    }

    fun register(
        context: Context,
        distributorPackage: String,
        preferences: AgyntPreferences,
    ) {
        val token = preferences.getOrCreateUpToken()
        preferences.setUpPendingRegistration(distributorPackage)
        val verificationPi = PendingIntent.getBroadcast(
            context,
            0,
            Intent().setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val intent = Intent(ACTION_REGISTER)
            .setPackage(distributorPackage)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_APPLICATION, context.packageName)
            .putExtra(EXTRA_MESSAGE, "Agynt remote push alerts")
            .putStringArrayListExtra(EXTRA_FEATURES, arrayListOf(FEATURE_BYTES_MESSAGE))
            .putExtra(EXTRA_PI, verificationPi)
        context.sendBroadcast(intent)
    }

    fun unregister(
        context: Context,
        preferences: AgyntPreferences,
        dismissAutoConfig: Boolean = true,
    ) {
        val distributorPackage = preferences.upDistributorPackage.value
        val token = preferences.getUpToken()
        if (!distributorPackage.isNullOrBlank() && !token.isNullOrBlank()) {
            val intent = Intent(ACTION_UNREGISTER)
                .setPackage(distributorPackage)
                .putExtra(EXTRA_TOKEN, token)
            runCatching { context.sendBroadcast(intent) }
        }
        preferences.clearUpRegistration(dismissAutoConfig = dismissAutoConfig)
    }

    fun autoConfigureIfEligible(
        context: Context,
        preferences: AgyntPreferences,
    ): UnifiedPushDistributor? {
        if (preferences.upAutoConfigDismissed) return null
        if (!preferences.upEndpoint.value.isNullOrBlank()) return null
        if (preferences.ntfyTopic.value.isNotBlank()) return null
        val preferred = detectDistributors(context).firstOrNull() ?: return null
        register(context, preferred.packageName, preferences)
        return preferred
    }
}
