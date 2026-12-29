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
)

object UnifiedPushEndpointParser {
    fun parse(endpoint: String): UnifiedPushEndpoint? {
        val trimmed = endpoint.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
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
}

object UnifiedPushPayloadParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): ParsedPushMessage? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        NtfyPushParser.parseLine(trimmed)?.let {
            return ParsedPushMessage(title = it.title, message = it.message)
        }

        if (trimmed.startsWith("{")) {
            val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull()
            if (obj != null) {
                val message = obj["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                if (message != null) {
                    val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: DEFAULT_TITLE
                    return ParsedPushMessage(title = title, message = message)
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
