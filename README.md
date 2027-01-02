# Agynt

A **Hermes-inspired personal AI assistant for Android** powered by **Google Antigravity (`agy`)**—running locally on your phone with zero server setup for everyday assistance, plus a zero-gateway **Project Mode** that connects directly to your remote Linux/macOS `agy` over SSH (or Google's cloud `--remote-agent`) for heavy coding tasks.

> **Status:** `v0.2.2` — Waves 0–6 + Waves 1–5 hardening & 41 PRs merged (777/777 JVM & Robolectric unit tests passing across 118 suites, `:app:lintDebug` 0 errors, R8 release build verified)  
> **Application ID:** `us.snakepit.agynt` (debug suffix `.debug`)  
> **Sibling Project:** [Gravity Well](https://github.com/jcrabapple/gravity-well) (coding-console & self-hosted gateway for Antigravity)

---

## Why Agynt Exists

Mobile AI agent tools tend to split into two extremes:

1. **Phone-only local assistants** (such as Buddy on F-Droid) run smoothly with no server setup, but stay trapped on the phone when you need to debug a real codebase or run heavy desktop/server tools.
2. **Remote coding consoles** (such as [Gravity Well](https://github.com/jcrabapple/gravity-well)) give you full workstation power, but require deploying a custom gateway, systemd daemon, and reverse proxy before sending your first message.

**Agynt bridges both worlds without adding a gateway:**

- Install the APK, review the first-run setup screen, tap **Begin Setup**, sign in once via Google's official browser OAuth, and you immediately have a private on-device assistant backed by plain Markdown memory.
- When a task belongs on a real repository or workstation, flip to the **Projects** tab—or simply ask your phone assistant to hand it off—and Agynt opens an encrypted SSH `exec` channel directly to `agy acp --stdio` on your machine. **No Python/Node bridge, no extra port, no custom daemon.**
- If you don't run a Linux/macOS box, **Cloud Agents** (`agy --remote-agent`) work out of the box from the same Projects UI.

| Dimension | Local-Only Assistants | Gateway Coding Consoles | **Agynt** |
|---|---|---|---|
| Primary Focus | Phone automation & chat | Remote coding & diffs | **Personal assistant first + remote Project Mode** |
| Setup for Everyday Chat | None (local `proot`) | Custom gateway + proxy | **None** (Debian `arm64` `proot` + official `agy`) |
| Setup for Remote Coding | Not supported | Custom gateway daemon | **Plain OpenSSH or Tailscale SSH + `agy`** |
| Phone-Native Tools | Local MCP / Accessibility | Remote host tools only | **`agynt-android-mcp` (`127.0.0.1`) + opt-in Tier 3 A11y** |

---

## What Agynt Does

### Assistant Mode (On-Device, Default)
- **Private local runtime:** Bootstraps a minimal SHA-256-verified Debian Bookworm (`glibc`) rootfs into app-private `proot` storage and installs Google's unmodified `agy` CLI at runtime (no root, no Termux required).
- **Transparent Markdown memory:** Reads and edits plain files in `/root/agynt/` (`SOUL.md`, `USER.md`, `MEMORY.md`, `daily/`, `notes/`) with an in-app search/editor and zip export/import—no opaque vector database.
- **Voice Mode & Quick Capture:** Hands-free two-way STT + streaming TTS with tap-to-interrupt barge-in, **Ask Agynt** Quick Settings tile, Android **Share Sheet** intake (`ACTION_SEND` → Ask Agynt or Save to Notes), and 3 home-screen widgets (**Quick Ask**, **Active Tasks**, **Quota Gauge**).
- **Proactive Scheduled Routines:** `AlarmManager`-driven local check-ins (e.g., *Morning Briefing*, *Evening Tidy*) via `agy --agent agynt --dangerously-skip-permissions --output-format json --print-timeout 150s -p=<prompt>` with explicit `[SILENT]` suppression, Wi-Fi/charging constraints, **Inbox** alerts, and 1-tap **Continue in Chat**.
- **Auto-Configured Push Alerts (`ntfy` / UnifiedPush):** Detects installed `io.heckel.ntfy` (or any UnifiedPush distributor), auto-registers your endpoint/topic on launch, avoids duplicate SSE streams when UnifiedPush is active, and generates a copyable `curl` completion hook for remote jobs.
- **Account Quota Gauge:** Reads real `agy usage --json` output (5-hour and weekly buckets) into the **Mind** tab and home-screen widget.

### Project Mode (Zero-Gateway SSH & Cloud)
- **Direct SSH onboarding:** 3-leg verification wizard (strict TOFU SHA-256 host key pinning → `agy --version` & `agy login --status` → `agy acp --stdio` `initialize`). Supports Agynt-generated Ed25519 keys, imported private keys, and Tailscale SSH.
- **Coding-focused mobile UX:** SFTP remote folder browser, pinned workspaces, `@file` picker (`rg --files`), `Files Changed` Unified/Word diff viewer, model/effort/mode switcher, keepalive + auto-reconnect (`session/load`), and optional detached **`agy server`** execution.
- **Conversational handoff:** Say *"Check git status in `agynt` on my workstation"* in Assistant Mode—Agynt asks for approval via an Action Guard card, launches a linked Project Mode session, and inserts a live handoff card right inside your chat.
- **Cloud fallback:** Run Google-hosted coding tasks via `agy --remote-agent` directly from the Projects tab.

### Loopback Android MCP (`agynt-android-mcp`)
Every cold start launches an embedded HTTP/Streamable-HTTP MCP server bound strictly to `127.0.0.1:<ephemeral-port>` with a fresh 256-bit random Bearer token:

| Tier | Capabilities | Consent Policy |
|---|---|---|
| **Tier 1 (Read & Local)** | `device_status`, `clipboard_read`, `notes_search`, `notes_append`, `reminders_list`, `reminders_create`, `calendar_list_events`, `share_inbox_list`, `remote_hosts_list` | Auto-allowed once tool group is enabled in **Mind → Phone Tools** |
| **Tier 2 (State-Changing)** | `calendar_create_event`, `clipboard_write`, `intent_open_url`, `intent_compose_email`, `intent_compose_sms`, `notification_post`, `dispatch_remote_task` | Mandatory docked **Action Guard** card (optional revocable saved rule) |
| **Tier 3 (Opt-In Accessibility)** | `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, `app_launch` | **OFF by default** behind a privacy disclosure dialog; masks passwords, flags messaging/payment/delete/settings/installer actions, and enforces **mandatory one-time approval** (no saved allow rule) |

Unattended background routines automatically deny Tier 2/3 calls that lack a saved allow rule so they never hang waiting for an invisible approval card.

---

## How It Works

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│                           Agynt Android App                                 │
│                 (Kotlin · Jetpack Compose · Material 3 Expressive)          │
│                                                                             │
│  ┌──────────────────────┐   ┌───────────────────────┐   ┌────────────────┐  │
│  │  Assistant Mode UI   │   │    Project Mode UI    │   │ Voice · Share  │  │
│  │  Chats · Mind ·      │   │  Hosts · SFTP · Diffs │   │ Tile · Widgets │  │
│  │  Memory · Routines   │   │  Cloud Agents         │   │ UnifiedPush    │  │
│  └──────────┬───────────┘   └───────────┬───────────┘   └───────┬────────┘  │
│             └───────────────────────────┼───────────────────────┘           │
│                                         ▼                                   │
│                 Unified AcpSessionController & AcpTransport                 │
│                        (ACP JSON-RPC 2.0 over stdio)                        │
│        ┌────────────────────────────────┼────────────────────────────┐      │
│        ▼                                ▼                            ▼      │
│  ┌───────────────────┐       ┌──────────────────────┐     ┌──────────────┐  │
│  │ LocalProotAcp     │       │ SshExecAcpTransport  │     │ CloudRemote  │  │
│  │ Transport         │       │ (JSch + BouncyCastle │     │ Agent        │  │
│  │                   │       │  Ed25519 + TOFU pin) │     │ Transport    │  │
│  │ Debian Bookworm   │       └──────────┬───────────┘     │ (--remote-   │  │
│  │ arm64 proot       │                  │ SSH exec        │  agent)      │  │
│  │ └─ agy acp --stdio│                  ▼                 └──────────────┘  │
│  │         ▲         │       ┌──────────────────────────┐                   │
│  └─────────┼─────────┘       │ Remote Linux / macOS     │                   │
│            │ 127.0.0.1 MCP   │ └─ agy acp --stdio       │                   │
│            │ (Bearer token)  │    (or agy server)       │                   │
│  ┌─────────┴─────────┐       └──────────────────────────┘                   │
│  │ agynt-android-mcp │                                                      │
│  │ Tier 1/2 + opt-in │   Storage split:                                     │
│  │ Tier 3 A11y       │   • SQLite WAL (agynt.db) — chats, rules, metadata   │
│  └───────────────────┘   • AndroidKeyStore AES-GCM (vault.json) — keys/toks │
└─────────────────────────────────────────────────────────────────────────────┘
```

### Why Debian (`glibc`) Instead of Alpine (`musl`)?
The official `agy` binary is a `~360 MB` ELF dynamically linked against glibc (`>= 2.26`). Running a minimal Debian Bookworm rootfs under unprivileged `proot` satisfies linking natively with zero `gcompat`/musl DNS workarounds, while Android's UID/SELinux sandbox and `proot` filesystem boundaries contain it without root.

### Lifecycle & Storage Hygiene
- **Explicit first-run consent:** Nothing downloads or starts until the user reads the size/behavior explanation and taps **Begin Setup** (or **Resume Setup** on a partial install).
- **Lazy process budget:** Local `proot` starts on demand, stays alive under `AgyntSessionService` during active turns/approvals, and sleeps automatically after an idle timeout (default `10m` when backgrounded).
- **Backup pruning:** `agy update` leaves `~360 MB` `agy.<id>.old` backups; Agynt automatically prunes them after verifying `agy --version`.
- **Network & backup policy:** `android:allowBackup="false"`, `android:usesCleartextTraffic="false"`, and `network_security_config.xml` restricts cleartext traffic strictly to `127.0.0.1` / `localhost`.

### Google Antigravity Terms of Service Posture
Agynt is built to stay strictly within Section 6 of the Google Antigravity Additional Terms of Service:
1. Invokes only the **unmodified** official `agy` CLI (`agy acp --stdio`, `agy -p`, `agy login --no-browser`, `agy server`, `agy --remote-agent`, `agy usage --json`).
2. **Never bundles `agy`** in the repository or APK (enforced by `scripts/verify_release_apk.sh`).
3. **Never reads, copies, logs, or proxies** Google OAuth tokens.
4. Remains a single-user harness—no raw model proxying or multi-user pooling.

---

## Contributor Quick Start

### Prerequisites
- **JDK 21** (`JAVA_HOME` pointing to your JDK 21 install)
- **Android SDK** (`ANDROID_HOME` configured; `compileSdk 37.2`, `targetSdk 36`, `minSdk 26`)
- **`adb`** and an `arm64-v8a` Android device (or `x86_64` emulator) for on-device smoke testing
- Optional: `curl`, `ar`, `tar`, `readelf`, and `sha256sum` if re-running `scripts/fetch_proot_libs.sh` (or `--verify-local` to verify the committed `jniLibs` checksums offline)

### Build, Test & Verify from a Clean Checkout

```bash
# 1. Run JVM + Robolectric unit tests and build debug & R8 release APKs
./android/gradlew -p android testDebugUnitTest assembleDebug assembleRelease

# 2. Verify APKs contain zero bundled agy binaries/secrets and pass manifest checks
./scripts/verify_release_apk.sh android/app/build/outputs/apk/debug/app-debug.apk
./scripts/verify_release_apk.sh android/app/build/outputs/apk/release/app-release.apk

# 3. Install debug build on a connected device (preserves local data)
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

### Expected Verification Output
- Gradle compiles with **0 Kotlin compiler warnings**, `:app:lintDebug` reports **0 errors**, and `testDebugUnitTest` passes all **118 suites (`771/771` tests)** with **0** background `OutOfMemoryError` failures.
- `scripts/verify_release_apk.sh` reports **PASS** for both APKs (only the 4 required Termux `proot` libs for `arm64-v8a` & `x86_64` + Compose's `libandroidx.graphics.path.so` under `lib/*/`, zero `agy`/secrets, backup disabled, localhost-only cleartext).
- R8-shrunk `app-release.apk` is `~7.5 MB` (debug APK is `~31 MB`).

### Native `proot` Libraries, F-Droid Status & Release Signing
- Pre-fetched Termux native libraries (`libproot.so`, `libproot-loader.so`, `libtalloc.so`, `libandroid-shmem.so` for `arm64-v8a` and `x86_64`) are tracked in `android/app/src/main/jniLibs/` and SHA-256 verified via `./scripts/fetch_proot_libs.sh` (`--verify-local` verifies the committed binaries offline).
- **F-Droid inclusion blocker:** Official F-Droid builds forbid prebuilt `.so` binaries committed in git. Submitting Agynt to F-Droid requires removing the tracked `android/app/src/main/jniLibs/*.so` blobs (or stripping them in `prebuild:`) and adding an Android NDK `srclibs:` + `build:` recipe in `metadata/us.snakepit.agynt.yml` to compile `libtalloc`, `proot` (`+ loader`), and `libandroid-shmem` from upstream source. Until then, GitHub Releases / sideload APKs are the primary distribution channel.
- Release signing config is loaded **outside** the repository from `~/.config/agynt-signing/key.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). When absent, `assembleRelease` falls back to the local debug key for R8 build verification.

### Hardening & Architecture Summary (Waves 1–5)
- **Wave 1 (Data & Lifecycle):** Update-first SQLite transactions (`RemoteHostStore`), `appScope` teardown on `onCleared()`, Android 15+ `Service.onTimeout()` across all 3 FGS services, `MY_PACKAGE_REPLACED`/`TIMEZONE_CHANGED` alarm recovery, background `StrictMode`-clean startup initialization, and `:app:lintDebug` 0 errors.
- **Wave 2 (Runtime, Voice & ACP):** Background voice teardown + audio focus management, `AgyAuthFlow` generation/timeout guards, single-flight `ProotRuntimeManager` bootstrap mutex, host-keyed SSH pool with bounded stderr, cancellable `NtfyPushSubscriber` OkHttp calls, `CloudRemoteAgentTransport` real `conversation_id` continuity, and `AcpSessionController` FIFO prompt queue + truthful client capabilities + `sessionId` filtering.
- **Wave 3 (Security & Isolation):** Persona-scoped loopback MCP routing, unconditional mandatory one-time approval for Tier 3 Accessibility tools, backup restore security-widening review diff, and hardened archive containment + `SecretRedactor`.
- **Wave 4 (UX & Accessibility):** Honest OS Accessibility status, Merge-default confirmed remote restore, Undo/confirm deletes, credential forget controls, `rememberSaveable` form drafts, 320dp two-row composer, WCAG `>= 3:1` `controlOutline`, and 48dp weekday targets.
- **Wave 5 (Architecture & Release Hygiene):** `AgyntViewModel` split into 7 domain coordinators (`ui/controllers/`), `SavedStateHandle` process-death restoration, `DetachedSshTurnCoordinator` (coordinator for detached `agy server` turns, distinct from `AcpTransport` adapters), `>= 600.dp` `NavigationRail` + two-pane adaptive layout, shared `SharedClients` (`OkHttpClient` + `Json`), memoized `PersonaStore` seeding, dead-code/non-null-assertion cleanup, hardened release/fetch scripts, and SQLite `SCHEMA_VERSION = 6`.

---

## Codebase Map

All application code lives under `android/app/src/main/java/us/snakepit/agynt/`:

| Package | Responsibility |
|---|---|
| `acp/` | Unified `AcpTransport` interface, `AcpSessionController` JSON-RPC 2.0 state machine, `LocalProotAcpTransport`, `CloudRemoteAgentTransport` (`stream-json` parser) |
| `accessibility/` | Opt-in Tier 3 `AgyntAccessibilityService`, `AccessibilityTreeFormatter`, `SensitiveUiActionDetector`, `AndroidPackageNameValidator` |
| `backup/` | `WorkspaceBackupManager` (Argon2id + ChaCha20-Poly1305 encrypted `.agyntbak` snapshots & security diff), `WebDavClient`, `BackupSyncService` / `BackupSyncScheduler` |
| `data/` | `AgyntDbHelper` (SQLite WAL `SCHEMA_VERSION = 9`), `ConversationStore`, `PersonaStore`, `RemoteHostStore`, `RoutineStore`, `ReminderStore`, `PermissionRuleStore`, `ShareInboxStore`, `McpServerStore`, `AgyntPreferences`, `SharedClients` |
| `mcp/` | Loopback `AgyntAndroidMcpServer` (`127.0.0.1:0`, 256-bit Bearer token), `McpConfigRegistrar`, `ActionGuardBroker`, `PhoneToolRegistry`, `AndroidPhoneToolBackend` |
| `memory/` | `AssistantWorkspaceManager` (`/root/agynt/` seeding, search, symlink-safe editing, zip export/import) |
| `runtime/` | `ProotRuntimeManager`, `ProotCommandBuilder`, `TarXzExtractor`, `AgyAuthFlow`, `AgyCliContract`, `SecretRedactor`, `AgyQuotaParser`, `IdleProcessReaper` |
| `security/` | `SshKeyVault` (`AndroidKeyStore` AES-GCM encrypted `vault.json`, Ed25519 keygen via BouncyCastle, OpenSSHv1 private key export) |
| `service/` | `AgyntSessionService`, `RoutineRunnerService` / `RoutineScheduler` / `RoutineSchedule`, `ReminderScheduler`, `NtfyPushSubscriber`, `UnifiedPushManager` / `UnifiedPushReceiver`, `AskAgyntTileService`, `ShareIntentParser`, `AgyntNotifications` |
| `ssh/` | `SshClientManager` (JSch + TOFU pinning + 3-leg onboarding probe + SFTP + git diff + detached `agy server`), `SshExecAcpTransport`, `SshModels` |
| `theme/` | Material 3 Expressive design tokens (`Color.kt`, `Type.kt`, `Shape.kt`, `Theme.kt`; `dynamicColor = false`) |
| `ui/` | `OnboardingScreen`, `AgyntShellScreen` (`>=600.dp` `NavigationRail` + two-pane), `ChatsHubScreen`, `ChatConsoleScreen`, `ProjectsScreen`, `MindScreen`, `MarkdownContent`, `DiffViewer`, `VoiceModePanel`, `ShareIntakeSheet`, `AgyntViewModel` + `ui/controllers/` |
| `voice/` | Two-way STT + streaming TTS engine with voice commands and barge-in |
| `widget/` | `QuickAskWidgetProvider`, `ActiveTasksWidgetProvider`, `QuotaGaugeWidgetProvider` |

---

## Contributing Guardrails

PRs and issues are welcome! Please keep these invariants intact:
1. **No proprietary binaries or credential scraping:** Never commit `agy`, rootfs tarballs, keystores, or code that reads/proxies OAuth tokens.
2. **Design tokens & accessibility:** Zero literal `Color(0x...)` outside `theme/Color.kt`; keep `dynamicColor = false`, `>= 48.dp` touch targets, `contentDescription` on icon-only controls, and **0 compiler warnings**.
3. **Secrets stay in `KeyStoreVault`:** SSH private keys, passphrases, and `ntfy` Bearer tokens must never touch SQLite, `SharedPreferences`, or logs (run diagnostic text through `SecretRedactor`).
4. **Pure-JVM tests for core logic:** Extract parsers, validators, command builders, and schedule math so they run fast under `./android/gradlew -p android testDebugUnitTest` without instrumentation.
5. **Security checks on new tools/flags:** Shell-quote remote arguments, validate URL schemes/package names/relative paths, and attach `agy` print-mode prompts directly as `-p=<prompt>`.

---

## Troubleshooting

| Symptom | Cause & Fix |
|---|---|
| `proot` exits unexpectedly during local bootstrap on some OEM kernels | Toggle the **Disable seccomp** switch on the onboarding screen (or diagnostics), then tap **Retry setup**. |
| `agy -p` returns `"-p took '--agent' as its prompt"` | `agy 1.6.5` requires the prompt attached directly as `-p=<prompt>` with other flags placed before it (`RoutineCommandBuilder` and `CloudCommandBuilder` enforce this). |
| SSH connection rejected with **host key mismatch** | TOFU pinning hard-blocks changed fingerprints to prevent MITM attacks. Confirm the remote host actually regenerated its SSH key before removing and re-adding the host. |
| Reminders or routine alerts don't appear / fire late | On Android 13+/14+, check **Mind → Appearance & Behavior** to grant **Notifications** (`POST_NOTIFICATIONS`) and **Exact reminder timing** (`SCHEDULE_EXACT_ALARM`). |

---

## Documentation Index

| Document | Purpose |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | Full architecture specification (`D1..D16`), `AcpTransport` contract, `proot` Debian runtime design, `agynt-android-mcp` schema, SSH Project Mode protocol, and SQLite WAL DDL. |
| [`DESIGN.md`](DESIGN.md) | Material 3 Expressive visual design system, Assistant vs. Project mode UX, onboarding flow, approval cards, and typography/color tokens. |
| [`docs/PLAN.md`](docs/PLAN.md) | Phased delivery roadmap (`Wave 0` through `Wave 6`). |
| [`fastlane/metadata/android/en-US/`](fastlane/metadata/android/en-US/) | F-Droid / store listing metadata. |
| [`metadata/us.snakepit.agynt.yml`](metadata/us.snakepit.agynt.yml) | F-Droid metadata draft (documents prebuilt `jniLibs` source-build blocker). |

### Upstream Credits
- `proot`, `libtalloc`, and `libandroid-shmem` binaries in `jniLibs/` are fetched from official [Termux](https://termux.dev/) packages via [`scripts/fetch_proot_libs.sh`](scripts/fetch_proot_libs.sh).
- Debian Bookworm rootfs archives are downloaded at runtime from [termux/proot-distro](https://github.com/termux/proot-distro) with pinned SHA-256 verification.
- SSH support uses [`com.github.mwiede:jsch`](https://github.com/mwiede/jsch) and [BouncyCastle](https://www.bouncycastle.org/).

---

## License

Agynt's source code is licensed under the **MIT License** — see [`LICENSE`](LICENSE).

The standalone native executables packaged in `android/app/src/main/jniLibs/` (`proot` GPL-2.0-or-later, `libtalloc` LGPL-3.0-or-later, `libandroid-shmem` Apache-2.0) are executed as separate processes and remain under their respective upstream open-source licenses.
