package us.snakepit.agynt.accessibility

import androidx.compose.runtime.Immutable
import java.util.Locale

/**
 * Short-lived, in-memory snapshot of the last allowed non-Agynt foreground app.
 *
 * Security invariants:
 * - Never persisted to disk or database.
 * - Never holds [android.view.accessibility.AccessibilityNodeInfo] or raw unredacted node text.
 * - [formattedTree] is always produced via [AccessibilityTreeFormatter.format], which replaces
 *   password fields with `[PASSWORD]` and passes text/descriptions through `SecretRedactor`.
 */
@Immutable
data class PriorScreenSnapshot(
    val packageName: String,
    val appLabel: String,
    val formattedTree: String,
    val nodeCount: Int,
    val capturedAtElapsedMs: Long,
) {
    fun ageMs(nowElapsedMs: Long): Long = (nowElapsedMs - capturedAtElapsedMs).coerceAtLeast(0L)

    fun ageSeconds(nowElapsedMs: Long): Long = ageMs(nowElapsedMs) / 1000L

    fun isFresh(
        nowElapsedMs: Long,
        ttlMs: Long = DEFAULT_TTL_MS,
    ): Boolean {
        val elapsed = nowElapsedMs - capturedAtElapsedMs
        return elapsed in 0L..ttlMs
    }

    companion object {
        const val DEFAULT_TTL_MS = 30_000L
        const val MAX_AMBIENT_NODES = 60
    }
}

data class AmbientCaptureConfig(
    val enabled: Boolean = true,
    val excludedPackages: Set<String> = emptySet(),
)

enum class AmbientCaptureDisposition {
    /** Allowed foreground app: capture and retain redacted snapshot. */
    CAPTURE,

    /**
     * Transient system surface (System UI / Quick Settings, Android launcher, Agynt itself,
     * input methods): skip capture while preserving any existing prior-app snapshot.
     */
    IGNORE_TRANSIENT,

    /**
     * Sensitive or user-excluded app (password managers, financial/banking apps, user denylist):
     * skip capture AND clear any previously retained snapshot so ambient launches from this app
     * never attach prior-screen context.
     */
    DENY_AND_CLEAR,
}

object AmbientScreenSnapshotPolicy {
    private val transientExactPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.launcher",
        "com.android.launcher2",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.sec.android.app.launcher",
        "com.miui.home",
        "com.huawei.android.launcher",
        "com.oneplus.launcher",
        "com.oppo.launcher",
        "com.nothing.launcher",
        "com.teslacoilsw.launcher",
        "ch.deletescape.lawnchair.plah",
        "app.lawnchair",
        "bitpit.launcher",
        "ginlemon.flowerfree",
        "com.microsoft.launcher",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.touchtype.swiftkey",
    )

    private val transientPackageTokens = setOf(
        "systemui",
        "launcher",
        "launcher2",
        "launcher3",
        "nexuslauncher",
        "quickstep",
        "trebuchet",
        "lawnchair",
        "inputmethod",
        "honeyboard",
        "swiftkey",
        "gboard",
    )

    private val passwordManagerExactPackages = setOf(
        "com.agilebits.onepassword",
        "com.onepassword.android",
        "com.x8bit.bitwarden",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.kunzisoft.keepass.pro",
        "io.enpass.app",
        "com.nordpass.android.app.password.manager",
        "proton.android.pass",
        "com.callpod.android_apps.keeper",
        "com.siber.roboform",
        "com.authy.authy",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "org.fedorahosted.freeotp",
        "com.beemdevelopment.aegis",
    )

    private val passwordManagerTokens = setOf(
        "1password",
        "onepassword",
        "bitwarden",
        "keepass",
        "keepass2android",
        "keepassdx",
        "lastpass",
        "dashlane",
        "enpass",
        "nordpass",
        "protonpass",
        "roboform",
        "keeper",
        "passbolt",
        "passwordmanager",
        "passwords",
        "authenticator",
        "authenticator2",
        "authy",
        "freeotp",
        "aegis",
    )

    private val additionalFinancialExactPackages = setOf(
        "com.chase.sig.android",
        "com.infonow.bofa",
        "com.wf.wellsfargomobile",
        "com.citi.citimobile",
        "com.konylabs.capitalone",
        "com.americanexpress.android.acctsvcs.us",
        "com.discoverfinancial.mobile",
        "com.fidelity.android",
        "com.schwab.mobile",
        "com.vanguard",
        "com.robinhood.android",
        "com.coinbase.android",
        "com.squareup.cash",
        "com.venmo",
        "com.paypal.android.p2pmobile",
        "com.zellepay.zelle",
        "com.chime.mobile",
        "com.revolut.revolut",
        "com.transferwise.android",
        "co.uk.getmondo",
        "com.sofi.mobile",
    )

    private val additionalFinancialTokens = setOf(
        "wellsfargo",
        "wellsfargomobile",
        "bankofamerica",
        "bofa",
        "citimobile",
        "capitalone",
        "americanexpress",
        "amex",
        "discoverfinancial",
        "fidelity",
        "schwab",
        "vanguard",
        "robinhood",
        "coinbase",
        "revolut",
        "transferwise",
        "chime",
        "sofi",
        "creditkarma",
        "mobilebanking",
        "netbanking",
        "onlinebanking",
    )

    private val financialTokens: Set<String> =
        SensitiveUiActionDetector.financialPackageTokens + additionalFinancialTokens

    private val financialExactPackages: Set<String> =
        SensitiveUiActionDetector.exactFinancialPackages + additionalFinancialExactPackages

    fun evaluate(
        packageName: String?,
        selfPackage: String,
        launcherPackages: Set<String> = emptySet(),
        userExcludedPackages: Set<String> = emptySet(),
    ): AmbientCaptureDisposition {
        val pkg = packageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (pkg.isEmpty()) return AmbientCaptureDisposition.IGNORE_TRANSIENT

        val self = selfPackage.trim().lowercase(Locale.US)
        if (self.isNotEmpty() && pkg == self) {
            return AmbientCaptureDisposition.IGNORE_TRANSIENT
        }

        val normalizedUserExcluded = userExcludedPackages.map { it.trim().lowercase(Locale.US) }.toSet()
        if (pkg in normalizedUserExcluded) {
            return AmbientCaptureDisposition.DENY_AND_CLEAR
        }

        val normalizedLaunchers = launcherPackages.map { it.trim().lowercase(Locale.US) }.toSet()
        if (pkg in normalizedLaunchers || pkg in transientExactPackages) {
            return AmbientCaptureDisposition.IGNORE_TRANSIENT
        }

        val segments = pkg.split('.', '_', '-').filter { it.isNotEmpty() }
        if (segments.any { it in transientPackageTokens }) {
            return AmbientCaptureDisposition.IGNORE_TRANSIENT
        }

        if (pkg in passwordManagerExactPackages ||
            pkg in financialExactPackages ||
            segments.any { seg ->
                seg in passwordManagerTokens ||
                    seg in financialTokens ||
                    seg.contains("bank") ||
                    seg.contains("password") ||
                    seg.contains("keepass")
            }
        ) {
            return AmbientCaptureDisposition.DENY_AND_CLEAR
        }

        return AmbientCaptureDisposition.CAPTURE
    }

    fun fallbackAppLabel(packageName: String): String {
        val clean = packageName.trim()
        if (clean.isEmpty()) return "Screen"
        val last = clean.substringAfterLast('.').ifBlank { clean }
        return last.replace('_', ' ')
            .replace('-', ' ')
            .replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
            }
    }
}

object AmbientScreenContextFormatter {
    private const val MAX_CONTEXT_CHARS = 4_000

    fun formatAgeLabel(ageSeconds: Long): String {
        val clamped = ageSeconds.coerceAtLeast(0L)
        return if (clamped < 1L) "just now" else "${clamped}s ago"
    }

    fun prependToPrompt(
        prompt: String,
        snapshot: PriorScreenSnapshot,
    ): String {
        val clippedTree = if (snapshot.formattedTree.length > MAX_CONTEXT_CHARS) {
            snapshot.formattedTree.take(MAX_CONTEXT_CHARS) + "\n... (screen context truncated)"
        } else {
            snapshot.formattedTree
        }
        return buildString {
            appendLine("[Prior Screen Context (read-only, passwords & secrets redacted)]")
            appendLine("App: ${snapshot.appLabel} (${snapshot.packageName})")
            appendLine(clippedTree.trimEnd())
            appendLine("[/Prior Screen Context]")
            appendLine()
            append(prompt)
        }
    }
}
