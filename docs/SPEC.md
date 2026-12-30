<!--
  Authority: Architecture Specification
  Deliverable: Agynt
  Status: Locked (Wave 0)
-->
# Agynt — Architecture Specification

## 1. Product Vision & Positioning

**Agynt** is an Android-first, Hermes-inspired personal AI assistant built directly on **Google Antigravity (`agy`)**.

| Dimension | Buddy (F-Droid) | Gravity Well | **Agynt** |
|---|---|---|---|
| Primary Role | Phone-control assistant | Remote coding console & orchestrator | Personal assistant first + on-demand remote Project Mode |
| Host Software Required | None (local `proot`) | Custom Python FastAPI gateway + Tailscale Serve | **None** for Assistant Mode; **SSH + `agy` only** for Project Mode |
| Local Runtime | Alpine `proot` + multiple CLIs | None (remote only) | Minimal Debian `arm64` (`glibc`) `proot` + official `agy` |
| Remote Coding | None | Self-hosted WebSocket/ACP gateway | Direct SSH `exec` → `agy acp --stdio` + `agy --remote-agent` |
| On-Device Phone Tools | Local MCP + Accessibility | None (desktop host tools) | Built-in `agynt-android-mcp` (calendar, clipboard, share, notes, reminders, optional A11y) |

### Core Design Goals
1. **Zero-gateway onboarding:** Install APK → automatic Debian `arm64` rootfs & official `agy` install → Google OAuth via browser → chatting in under 3 minutes with no desktop/VPS required.
2. **Single unified ACP engine:** Assistant Mode (local), Project Mode (remote SSH), and Cloud Mode (`--remote-agent`) all drive the exact same Android UI through a single `AcpTransport` abstraction.
3. **Hermes-style personal continuity:** Persistent, human-editable markdown memory (`SOUL.md`, `USER.md`, `MEMORY.md`, daily logs) plus opt-in local routines and conversational handoff from Assistant Mode to remote coding sessions.
4. **Strict Antigravity ToS compliance:** Unmodified `agy`, runtime download only, zero OAuth scraping, single-user use.

---

## 2. Verified Technical Baseline (2026-12-29)

| Component | Verified Fact | Architectural Implication |
|---|---|---|
| `agy` Binary (`1.6.5`) | Single `360 MB` ELF binary; dynamically linked strictly to glibc (`libc`, `libm`, `libpthread`, `libdl`, `librt`, `libresolv`) | No external Node/Python runtime needed just to execute `agy`. |
| Minimum `GLIBC` Floor | `GLIBC_2.26` | Any modern Debian `arm64` rootfs (Bookworm `2.36` / Trixie `2.41`) satisfies linking cleanly without `gcompat`/musl workarounds. |
| ARM64 Linux Distribution | Official `https://antigravity.google/cli/install.sh` auto-detects `aarch64`/`arm64` | Safe to install at runtime inside `proot` without bundling Google's binary. |
| Headless Login | `agy login --no-browser` prints official OAuth URL and accepts pasted authorization code; `agy login --status` checks auth | Clean Chrome Custom Tab / system browser sign-in without touching OAuth tokens. |
| Self-Update Footprint | `agy update` leaves a `~360 MB` `agy.<id>.old` sibling backup file | Agynt MUST detect and prune stale `agy.*.old` files after verifying the new binary works. |
| Remote Persistence | `agy server start` runs a shared local daemon; `agy -p --server --output-format stream-json --conversation <id>` attaches to it | Enables disconnect-safe remote coding jobs on hosts without any custom gateway. |
| Cloud Workspaces | `agy --remote-agent [--project <name>]` launches Google-hosted cloud coding VMs | Gives users without a Linux box a built-in Project Mode backend. |
| Dev Toolchain | JDK 21, Android SDK, `compileSdk 37.2`, `targetSdk 36`, `minSdk 26`, Kotlin + Jetpack Compose + Material 3 Expressive (`1.5.0`) | Matches Gravity Well toolchain so proven Compose/ACP modules port smoothly. |

---

## 3. Numbered Architectural Decisions (`D1..D16`)

### D1 — Antigravity ToS & Redistribution Guardrails
- Agynt invokes **only** the unmodified `agy` binary through officially supported interfaces:
  - `agy acp --stdio` (interactive Assistant Mode locally, interactive Project Mode over SSH)
  - `agy -p` / `agy -p --server --output-format stream-json` (background/scheduled tasks & disconnect-safe remote handoff)
  - `agy login --no-browser` / `agy login --status` / `agy logout`
  - `agy conversations list`, `agy usage`, `agy update`, `agy mcp`, `agy plugin`, `agy --remote-agent`
- **No binary bundling:** Neither the git repository nor any built APK may contain the `agy` binary. First-run onboarding downloads and runs Google's official installer inside the app's private `proot` rootfs (with user consent and visible progress).
- **Zero credential extraction:** Agynt MUST NEVER read, copy, log, transmit, or reuse `~/.gemini/oauth_creds.json` or any Google OAuth access/refresh tokens. Authentication happens exclusively inside `agy`.
- **Single-user harness fidelity:** Agynt never strips Antigravity's native agent loop to turn it into a raw OpenAI/Gemini model proxy or multi-user gateway.

### D2 — On-Device Linux Runtime (`proot` + Minimal Debian `arm64`)
- Agynt ships a small native `proot` binary compiled for `arm64-v8a` (and `x86_64` for emulator testing) packaged via `jniLibs` (`libproot.so`, `libproot-loader.so`, following Android 10+ W^X `extractNativeLibs=true` rules so Android's SELinux allows executing from `nativeLibraryDir`).
- On first launch, Agynt downloads (verified via pinned SHA-256 checksum) a minimal **Debian Bookworm/Trixie `arm64` rootfs** (`~30–40 MB` compressed; containing `glibc`, `bash`, `coreutils`, `curl`, `ca-certificates`, `openssh-client`, `git`, `jq`, `ripgrep`) into `filesDir/rootfs/`.
- **Why Debian (`glibc`) instead of Alpine (`musl`):** `agy` links glibc (`libresolv`, `libpthread`, `libc`). Native glibc avoids musl DNS resolver quirks and `gcompat` crashes in large Go/C++ runtimes.
- **Rootfs binding & DNS sync:** Before each `proot` launch, Agynt writes current Android active DNS servers (from `ConnectivityManager.getLinkProperties`) into `rootfs/etc/resolv.conf` (falling back to `1.1.1.1` / `8.8.8.8`) and binds:
  - `filesDir/home` → `/root` (persistent `$HOME`, `~/.gemini/antigravity-cli/`, `~/agynt/`)
  - `cacheDir/tmp` → `/tmp`
  - `/dev`, `/proc` (synthetic `/proc/stat`, `/proc/uptime`, `/proc/version` binds where Android restricts `/proc` reads)
- **No nested `--sandbox`:** Because unprivileged Android `proot` cannot create user namespaces, local `agy acp` runs without `--sandbox`; containment comes from Android's UID/SELinux app sandbox, `proot` filesystem boundaries (no `/sdcard` bind unless explicitly opted in), and Agynt's ACP permission broker.
- **Storage hygiene:** After any `agy update` succeeds (`agy --version` exits 0), Agynt deletes `rootfs/root/.local/bin/agy.*.old` so mobile storage stays around `~500 MB` instead of `~860 MB+`.

### D3 — Unified `AcpTransport` Abstraction
Every conversation in Agynt binds to one `ExecutionTarget` and runs through a single Kotlin interface:

```kotlin
sealed interface ExecutionTarget {
    data class LocalAssistant(val workspacePath: String = "/root/agynt") : ExecutionTarget
    data class RemoteSsh(
        val hostId: String,
        val workspacePath: String,
        val mode: RemoteAttachMode = RemoteAttachMode.ACP_DIRECT,
    ) : ExecutionTarget
    data class CloudRemoteAgent(val projectName: String?) : ExecutionTarget
}

interface AcpTransport {
    val state: StateFlow<TransportState>
    val incomingFrames: SharedFlow<JsonObject>
    suspend fun connect()
    suspend fun send(frame: JsonObject)
    suspend fun disconnect(graceful: Boolean = true)
}
```

Three concrete implementations share the exact same `AcpSessionController` (JSON-RPC 2.0 request/response correlation, streaming text/thought deltas, tool call cards, permission broker, elicitation broker, FIFO follow-up queue):
1. **`LocalProotAcpTransport`**: Spawns `libproot.so ... /root/.local/bin/agy acp --stdio --agent agynt` via `ProcessBuilder` with an allowlisted environment.
2. **`SshExecAcpTransport`**: Opens an SSH `exec` channel via `JSch` (`com.github.mwiede:jsch`) running `cd <shell-quoted-cwd> && agy acp --stdio` (with optional `--add-dir` / `--agent`). (`DetachedSshTurnCoordinator` is a dedicated coordinator, not an `AcpTransport` adapter, that manages detached `agy server` turns alongside the SSH transport.)
3. **`CloudRemoteAgentTransport`** *(Wave 5)*: Runs local `proot` `agy -p --remote-agent --input-format stream-json --output-format stream-json` (or `agy acp` if Google adds `--remote-agent` support to ACP), adapting stream-json events into the same session timeline model.

### D4 — Dual Modes & Conversational Handoff
Agynt exposes two clear, first-class modes without hiding either behind developer jargon:

1. **Assistant Mode (Default — Local on Phone)**
   - Runs in `/root/agynt/` with the built-in `agynt` personal-assistant agent profile.
   - Calm, uncluttered chat UI: thinking/tool cards collapsed to compact single-line chips by default; no git diff toolbar or file-tree chrome unless explicitly opened.
   - Connected automatically to `agynt-android-mcp` for phone context and actions.
2. **Project Mode (Remote SSH or Cloud)**
   - Organized by saved **Remote Hosts** (`workstation`, `vps`, `macbook`) and **Projects** (remote directories or `--remote-agent` repos).
   - Unlocks coding-friendly affordances when active: unified/word diff viewer, `Files Changed` summary card, `@file` remote autocomplete (via SFTP/SSH `rg`), workspace selector, and model/effort/mode selector (`default`, `accept-edits`, `plan`).
3. **Conversational Handoff (Assistant → Project Mode)**
   - The local Assistant has a built-in MCP tool `dispatch_remote_task(host_id, workspace, prompt, execution_mode)` (part of `agynt-android-mcp`).
   - When the user says in Assistant Mode: *"Have my workstation investigate the flaky test in my-app"*, the local assistant prompts for confirmation (if needed), creates a new Project Mode session targeting that host/workspace, and inserts a live **Linked Project Card** right inside the Assistant chat that opens the Project Mode thread in one tap.

### D5 — Hermes-Inspired Personal Memory & Workspace (`/root/agynt/`)
Inside `filesDir/home/agynt/` (mounted as `/root/agynt` in `proot`), Agynt initializes a structured, transparent, human-editable assistant home:

```text
/root/agynt/
├── SOUL.md              # Assistant persona, tone, boundaries, proactive style
├── USER.md              # User profile, preferences, timezone, key relationships/projects
├── MEMORY.md            # Curated durable facts (auto-updated with user visibility)
├── daily/
│   └── YYYY-MM-DD.md    # Rolling daily conversation/capture logs
├── notes/               # Quick notes & captured share-sheet clippings
├── skills/              # Personal assistant skills (installed into agy)
└── routines/            # Local scheduled prompt definitions (JSON/Markdown)
```

- **Built-in `agynt` Agent Profile** (`/root/.gemini/config/agents/agynt.md`): Instructs `agy` to read `SOUL.md`, `USER.md`, and `MEMORY.md` at session start, maintain concise durable memory updates, ask before destructive phone actions, and offer Project Mode handoff when a task needs desktop/repo access.
- **In-App Memory Editor:** Users can browse, search, edit, or delete any memory file directly from Agynt's **Memory** sheet—no opaque vector black box.
- **Optional Sync / Backup:** Export/import `/root/agynt/` as a zip archive via Android Storage Access Framework, or push/pull via `git` / SFTP to a user's remote host.

### D6 — On-Device Android MCP Server (`agynt-android-mcp`)
To give local `agy` true personal-assistant powers without root or custom `agy` modifications, Agynt runs an embedded **loopback-only MCP HTTP/Streamable-HTTP server** (`127.0.0.1:<ephemeral-port>`) inside the Android app process, registered in `/root/.gemini/config/mcp_config.json` with a **per-launch 256-bit random `Authorization: Bearer <local-mcp-token>` header**.

- **Security:** Bound strictly to `127.0.0.1`, regenerated on every app cold start, and never reachable off-device.

#### Tool Tiers & Consent Matrix

| Tier | Tools | Android Permission | Execution Policy |
|---|---|---|---|
| **Tier 1 — Read & Personal Context** | `device_status` (battery, network, time/tz)<br>`clipboard_read`<br>`notes_search` / `notes_append`<br>`reminders_list` / `reminders_create`<br>`calendar_list_events`<br>`share_inbox_list` (items shared into Agynt)<br>`remote_hosts_list` (configured host labels/workspaces — never keys)<br>*(Note: `contacts_lookup` is deferred past v1)* | Minimal / standard runtime permissions requested lazily on enable | Auto-allowed once tool group is enabled in Settings |
| **Tier 2 — External & State-Changing Actions** | `calendar_create_event` *(Note: `calendar_update_event` is deferred past v1)*<br>`clipboard_write`<br>`intent_open_url` / `intent_compose_email` / `intent_compose_sms`<br>`notification_post`<br>`dispatch_remote_task` (hands off to Project Mode) | Runtime permissions + explicit Android Intent chooser where applicable | **Mandatory docked Approval Card** (cannot be bypassed by `auto` mode for send/create/dispatch actions unless user explicitly adds a scoped allow-rule) |
| **Tier 3 — Phone UI Automation (Opt-In, Off by Default)** | `screen_read_tree` (Accessibility UI hierarchy summary)<br>`screen_tap(node_id)`<br>`screen_type(node_id, text)`<br>`screen_scroll(direction)`<br>`app_launch(package)` | Android `AccessibilityService` (explicitly enabled by user with clear privacy disclosure) | Read allowed when enabled; **any tap, type, scroll, or app launch enforces mandatory one-time approval (no saved allow rules)** |

### D7 — Zero-Gateway Remote Project Mode via Embedded SSH
- **SSH Library:** `JSch` (`com.github.mwiede:jsch`) with BouncyCastle (`bcprov-jdk18on`) EdDSA (`ed25519`) support (pure JVM/Android, no native OpenSSH JNI complications).
- **Supported Auth Methods:**
  1. **Agynt-generated Ed25519 keypair** (1-tap generate inside Agynt → copy `ssh-ed25519 ...` public key or display QR to paste into remote `~/.ssh/authorized_keys`).
  2. **Imported private key** (Ed25519 / RSA / ECDSA, optional passphrase, immediately encrypted into `AndroidKeyStore`).
  3. **Tailscale SSH** (passwordless/keyless auth over Tailscale tailnet when Tailscale VPN is active on Android).
- **Host Key Verification (TOFU):** On first connect to a host, Agynt displays the SHA-256 host key fingerprint (`SHA256:...`) for user approval and pins it in `remote_hosts.host_key_sha256`. Any subsequent mismatch hard-blocks the connection with a prominent MITM warning and requires explicit re-verification.
- **Zero-Gateway Host Discovery (3-Leg SSH Onboarding):**
  1. **SSH Handshake & Host Key Check:** Verify connectivity and pin fingerprint.
  2. **Antigravity Probe:** Execute `command -v agy && agy --version && agy login --status` (detecting common install paths including `~/.local/bin/agy`).
  3. **ACP Handshake:** Open `agy acp --stdio`, send `initialize`, verify protocol/capabilities, and cleanly close.
- **Auxiliary Remote Operations (Zero Gateway):**
  - Workspace folder browser & `@file` search: SFTP directory listing + one-shot `rg --files` / `git status --porcelain` / `git diff` over SSH `exec`.
  - Saved remote sessions: `agy conversations list` over SSH `exec` + ACP `session/load`.
  - Quota check: `agy -p /usage --output-format json` over SSH `exec` (cached 60s).

### D8 — Mobile Disconnect Resilience & `agy server` Mode
Because mobile networks switch between Wi-Fi and 5G—and Android backgrounds idle apps—Agynt handles transport interruptions explicitly:

1. **Active-Turn Foreground Service:** While any local or remote turn is streaming, `AgyntSessionService` runs as a Foreground Service (`foregroundServiceType="dataSync"`) displaying a live progress notification (`Streaming...` / `Waiting for approval`) to prevent Android from freezing sockets or killing `proot`.
2. **SSH Keepalive & Reconnect:** Configure SSH `keepAliveInterval = 15s`. On unexpected disconnect during `ACP_DIRECT` mode:
   - Transition session state to `Reconnecting` with exponential backoff (`1s, 2s, 4s, 8s, 15s`).
   - Re-open `agy acp --stdio` and issue `session/load(sessionId)` to restore full conversation history.
   - Surface a clear inline banner if a turn was interrupted mid-flight with a 1-tap `Continue` button.
3. **Optional Disconnect-Proof Remote Execution (`SERVER_DETACHED` mode):**
   - For long unattended coding tasks (e.g., *"refactor the test suite and run pytest"*), Project Mode offers a **"Run in background on host"** toggle.
   - Agynt checks/starts `agy server start` on the remote host (Antigravity's built-in daemon, still zero custom gateway) and runs `agy -p --server --output-format stream-json --conversation <id> <prompt>`.
   - Even if the phone loses signal or enters airplane mode, the turn finishes on the remote host inside `agy server`, and re-opening the thread fetches the completed conversation via `session/load`.

### D9 — Dynamic Permission Broker & Elicitation Cards
- Reuses Gravity Well's proven non-blocking **docked Approval Gate** and **Elicitation Question Card** above the composer so the user can always scroll the chat/diff while deciding.
- Inspects ACP's dynamic `options` array (`allow_once`, `allow_always`, `reject_once`, etc.) rather than hardcoding IDs.
- Persists user-approved Agynt MCP rules in SQLite (`permission_rules` table) with an explicit **Permissions & Rules** screen where any rule can be revoked in one tap.

### D10 — Proactive Routines & Zero-Gateway Push Notifications
- **On-Device Assistant Routines (Zero Server):**
  - Users can schedule recurring personal-assistant check-ins (e.g., *07:30 Morning Briefing* reading today's calendar + notes + weather/RSS, or *21:00 Daily Memory Tidy*) via Android `WorkManager` / `AlarmManager`.
  - At trigger time, a short-lived Foreground Worker spins up local `agy -p --agent agynt --output-format json` inside `proot`, suppresses `[SILENT]` outputs, posts a clean Android notification with a summary, and saves the run to the **Inbox** with 1-tap **Continue in Chat**.
  - Respects configurable battery/charging and Wi-Fi constraints.
- **Optional Remote Host Alerts (Zero Custom Gateway):**
  - Agynt provides a 1-tap copyable Antigravity hook snippet that posts task-completion alerts to the user's chosen **UnifiedPush / `ntfy.sh`** topic. Agynt subscribes via UnifiedPush to wake the phone when a long remote `agy server` job completes.

### D11 — Voice-First & Everyday Capture Surfaces
- **Hands-Free Voice Mode:** Two-way speech-to-text (`SpeechRecognizer` / optional Whisper/on-device STT) + streaming TTS with tap-to-interrupt barge-in—designed as a primary button in Assistant Mode, not buried in a sub-menu.
- **Android Share Sheet Target (`"Send to Agynt"`):** Share any URL, text selection, image, or PDF from any Android app directly into a new Assistant chat, an active thread, or `/root/agynt/notes/`.
- **Quick Settings Tile & Home Widgets:**
  - Quick Settings Tile: **Ask Agynt** (opens voice or text quick-capture overlay).
  - Home-screen widgets (Glance / RemoteViews): **Quick Ask** (text + voice), **Active Tasks** (local + remote status), and **Quota Gauge**.

### D12 — Security, KeyStore Vault & Network Policy
- `applicationId = "us.snakepit.agynt"`, debug suffix `.debug`.
- Release `AndroidManifest.xml` enforces `android:usesCleartextTraffic="false"`, with `res/xml/network_security_config.xml` allowing cleartext **exclusively** for `127.0.0.1` / `localhost` (required only for the local loopback `agynt-android-mcp` server). All remote connections use HTTPS (rootfs/installer downloads) or SSH (Project Mode).
- **AndroidKeyStore Vault (`AES/GCM/NoPadding`):**
  - Encrypts all SSH private keys, SSH key passphrases, and optional UnifiedPush/ntfy auth tokens in `filesDir/vault.json` (never in SQLite, never in Android Auto Backup `android:allowBackup="false"`).
  - Uses KeyStore-generated random 12-byte IVs (`setRandomizedEncryptionRequired(true)`).
- **Log Redaction:** All in-app diagnostic logs run through a redaction filter masking Bearer headers, SSH key PEM blocks, `AIza*`, `ya29.*`, `sk-*`, and `*_TOKEN`/`*_KEY`/`*_SECRET`.
- **Child Environment Scrub & Loopback MCP Config:** Local `proot` `agy` receives only an explicit minimal env (`HOME`, `PATH`, `LANG`, `TERM`, `TMPDIR`). Loopback `agynt-android-mcp` URL and per-launch Bearer token are written with `0600` permissions into `/root/.gemini/config/mcp_config.json`.

### D13 — Android `SQLiteOpenHelper` (`WAL`) Cache & State Schema
Database: `agynt.db` (`SCHEMA_VERSION = 6`; additive migrations v1–v6 add `reminders`, `share_inbox`, `routine_runs`, `mcp_servers`, `personas`, `search_index` FTS5/FTS4, `remote_hosts.share_memory_by_default`, and secondary indexes), `PRAGMA journal_mode=WAL`, `PRAGMA foreign_keys=ON`. **Zero private keys, passphrases, or OAuth tokens ever touch SQLite.**

```sql
CREATE TABLE IF NOT EXISTS remote_hosts (
    host_id              TEXT PRIMARY KEY,
    label                TEXT NOT NULL,
    hostname             TEXT NOT NULL,
    port                 INTEGER NOT NULL DEFAULT 22,
    username             TEXT NOT NULL,
    auth_type            TEXT NOT NULL, -- 'ed25519_generated' | 'imported_key' | 'tailscale_ssh'
    vault_key_ref        TEXT,          -- reference ID in KeyStore vault (NULL for tailscale_ssh)
    host_key_sha256      TEXT,          -- TOFU-pinned SSH server fingerprint
    agy_bin_path         TEXT NOT NULL DEFAULT '~/.local/bin/agy',
    default_workspace    TEXT NOT NULL DEFAULT '~',
    agy_version          TEXT,
    last_verified_at     TEXT,
    created_at           TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS pinned_projects (
    project_id           TEXT PRIMARY KEY,
    target_type          TEXT NOT NULL, -- 'remote_ssh' | 'cloud_remote_agent'
    host_id              TEXT,          -- FK remote_hosts(host_id), NULL for cloud
    label                TEXT NOT NULL,
    workspace_path       TEXT NOT NULL, -- remote dir or cloud project name
    default_agent        TEXT,
    default_model        TEXT,
    default_attach_mode  TEXT NOT NULL DEFAULT 'acp_direct', -- 'acp_direct' | 'server_detached'
    last_used_at         TEXT NOT NULL,
    FOREIGN KEY (host_id) REFERENCES remote_hosts(host_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS conversations (
    conversation_id      TEXT PRIMARY KEY,
    mode                 TEXT NOT NULL, -- 'assistant_local' | 'project_ssh' | 'project_cloud'
    host_id              TEXT,
    project_id           TEXT,
    acp_session_id       TEXT,          -- underlying agy session UUID for session/load
    workspace_path       TEXT NOT NULL,
    title                TEXT NOT NULL,
    preview              TEXT NOT NULL DEFAULT '',
    status               TEXT NOT NULL DEFAULT 'idle', -- 'idle'|'streaming'|'awaiting_approval'|'reconnecting'|'error'
    model_id             TEXT,
    thought_level        TEXT,
    agent_id             TEXT,
    parent_conversation_id TEXT,        -- set when handed off from Assistant Mode
    is_pinned            INTEGER NOT NULL DEFAULT 0,
    updated_at           TEXT NOT NULL,
    created_at           TEXT NOT NULL,
    FOREIGN KEY (host_id) REFERENCES remote_hosts(host_id) ON DELETE SET NULL
);

CREATE INDEX IF NOT EXISTS idx_conversations_mode_updated
    ON conversations(mode, is_pinned DESC, updated_at DESC);

CREATE TABLE IF NOT EXISTS messages (
    id                   INTEGER PRIMARY KEY AUTOINCREMENT,
    conversation_id      TEXT NOT NULL,
    seq                  INTEGER NOT NULL,
    role                 TEXT NOT NULL, -- 'user' | 'assistant' | 'tool' | 'thought' | 'handoff' | 'system'
    content_markdown     TEXT NOT NULL DEFAULT '',
    metadata_json        TEXT NOT NULL DEFAULT '{}', -- tool args/result/diff, handoff link, attachments
    created_at           TEXT NOT NULL,
    FOREIGN KEY (conversation_id) REFERENCES conversations(conversation_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_messages_conv_seq
    ON messages(conversation_id, seq ASC);

CREATE TABLE IF NOT EXISTS composer_drafts (
    conversation_id      TEXT PRIMARY KEY,
    draft_text           TEXT NOT NULL DEFAULT '',
    attachments_json     TEXT NOT NULL DEFAULT '[]',
    updated_at           TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS permission_rules (
    rule_id              TEXT PRIMARY KEY,
    scope                TEXT NOT NULL, -- 'local_mcp' | 'local_agy' | 'remote_host:<id>'
    tool_name            TEXT NOT NULL,
    matcher_json         TEXT NOT NULL DEFAULT '{}',
    decision             TEXT NOT NULL, -- 'allow' | 'deny'
    created_at           TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS routines (
    routine_id           TEXT PRIMARY KEY,
    title                TEXT NOT NULL,
    prompt               TEXT NOT NULL,
    target_mode          TEXT NOT NULL DEFAULT 'assistant_local', -- 'assistant_local' | 'project_ssh'
    project_id           TEXT,
    cron_or_schedule     TEXT NOT NULL,
    enabled              INTEGER NOT NULL DEFAULT 1,
    require_wifi         INTEGER NOT NULL DEFAULT 0,
    require_charging     INTEGER NOT NULL DEFAULT 0,
    last_run_at          TEXT,
    last_status          TEXT,
    last_summary         TEXT,
    last_conversation_id TEXT,
    created_at           TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS inbox_items (
    item_id              TEXT PRIMARY KEY,
    source               TEXT NOT NULL, -- 'routine' | 'remote_handoff' | 'push_hook'
    title                TEXT NOT NULL,
    summary_markdown     TEXT NOT NULL,
    conversation_id      TEXT,
    is_read              INTEGER NOT NULL DEFAULT 0,
    created_at           TEXT NOT NULL
);
```

### D14 — Android Lifecycle, Phantom Process Killer & Battery Budget
- **Lazy local `proot` lifecycle:** Do **not** keep `agy acp` running 24/7. Start the local `proot` process on first chat open / share / routine trigger, and gracefully close stdin (`session/close` → EOF) after an idle timeout (default `10 min` when app is backgrounded, configurable).
- **Phantom Process Killer protection:** Run `AgyntSessionService` as a Foreground Service whenever a turn is in progress or an approval card is pending; surface a non-intrusive diagnostic hint if Android kills the worker unexpectedly.
- **Storage & Memory Guardrails:** Display disk breakdown in Settings (`Debian rootfs`, `agy binary`, `Conversations & memory`, `Cache`) with 1-tap `Prune old agy backups` and `Compact conversations` (`agy conversations compact`).

### D15 — Strategic Reuse from Gravity Well
Because Agynt shares the same Kotlin + Jetpack Compose + Material 3 Expressive toolchain as [Gravity Well](https://github.com/jcrabapple/gravity-well), the following battle-tested components should be adapted rather than rewritten from scratch:
- ACP JSON-RPC 2.0 frame parser, config option state (`model`, `thought_level`, `mode`), and dynamic permission/elicitation state machines.
- Streaming Markdown renderer (code copy, inline code spans, collapsible thinking/tool cards, Unified/Word diff viewer for Project Mode).
- Docked non-blocking `PermissionGateBar` and `ElicitationCard`.
- Voice Mode two-way STT/TTS barge-in controller.
- `AndroidKeyStore` AES-GCM vault helper and `NotificationManager` Android 13+ permission-safe wrapper.

### D16 — Testing & F-Droid / Distribution Readiness
- **Zero proprietary `agy` blobs in repo or APK:** Enables distribution via GitHub Releases or personal sideloading cleanly. Note that `android/app/src/main/jniLibs/` tracks 8 prebuilt Termux `.so` files (`proot`, `talloc`, `libandroid-shmem`) for W^X execution; official F-Droid inclusion requires replacing those prebuilt `.so` binaries with an Android NDK source-build recipe in `metadata/us.snakepit.agynt.yml`.
- **Test Pyramid:**
  1. **JVM Unit Tests:** `AcpSessionController`, `SshExecAcpTransport` (against an embedded Apache MINA SSHD mock server in tests!), `AgyntAndroidMcpServer` (Tier 1/2/3 gating & bearer token auth), `VaultManager`, SQLite migrations, and routine scheduler.
  2. **Compose UI Tests:** Onboarding wizard, Assistant/Project mode switch, docked approval cards, Memory editor, SSH host key TOFU dialog.
  3. **On-Device ARM64 Smoke Test:** End-to-end `proot` bootstrap → `agy --version` → `agy acp --stdio` `initialize` → real prompt round-trip + SSH Project Mode round-trip against a Linux host.

---

## 4. Onboarding Flow (First Launch)

1. **Welcome & Privacy Promise (Explicit Consent Gate):** Explains local-on-device `agy` execution, runtime download sizes (~35 MB Debian rootfs, ~360 MB official `agy`, ~700–800 MB total disk), and browser-owned Google sign-in; pauses until the user taps **`Begin Setup`** (or **`Resume Setup`** on a partial install) before starting any downloads or `proot` processes. Returning users with both `.rootfs_ready` and non-empty `agy` auto-resume into verification/chat.
2. **Runtime Bootstrap (`~2 min` on Wi-Fi):**
   - Extracts bundled `proot` from `nativeLibraryDir`.
   - Downloads & SHA-256-verifies minimal Debian `arm64` rootfs (`~35 MB`).
   - Runs Google's official `agy` installer inside `proot` (`~360 MB` binary) and verifies `agy --version`.
   - Initializes `/root/agynt/` (`SOUL.md`, `USER.md`, `MEMORY.md`, `agynt` agent profile) and writes `mcp_config.json` pointing to `agynt-android-mcp`.
3. **Google Sign-In:**
   - Runs `agy login --no-browser` inside `proot`, parses the official Google sign-in URL, opens it in a Chrome Custom Tab, and lets the user paste/return the authorization code directly to `agy`.
   - Verifies `agy login --status` exits `0`.
4. **Optional Setup (Skippable):**
   - Enable desired Android MCP capabilities (Calendar, Reminders, Share Sheet, optional Accessibility).
   - Add a Remote SSH Host for Project Mode (or skip and add later from Settings).
5. **Ready:** Drops directly into Assistant Mode welcome canvas.

---

## 5. Non-Goals (Explicitly Out of Scope for v1)

- Bundling `agy` or any third-party proprietary AI CLI binaries inside the APK.
- Reverse-engineering Google's proprietary Remote Control WebRTC relay or `agy --hub` internal web endpoints.
- Multi-user shared hosting or exposing `agynt-android-mcp` beyond `127.0.0.1`.
- Replacing full desktop IDEs—Project Mode focuses on mobile triage, prompting, approvals, diff review, and background task orchestration.
