# Agynt — Phased Implementation Plan (`PLAN.md`)

> **Strategy:** De-risk the hardest Android-specific pieces first (`proot` + Debian `arm64` glibc + `agy acp --stdio` + `agy login --no-browser`), then layer personal-assistant features (memory + Android MCP) and zero-gateway SSH Project Mode on top of a single unified `AcpTransport`.

---

## Wave 0 — Architecture & Design Lock *(Complete)*
- [x] Verify `agy 1.6.5` binary architecture (`360 MB` ELF, glibc `>=2.26`, official `linux/arm64` installer, `agy login --no-browser`, `agy server`, `agy --remote-agent`).
- [x] Verify Google Antigravity Additional Terms of Service (Section 6) boundaries.
- [x] Author [`README.md`](../README.md), [`docs/SPEC.md`](SPEC.md), and [`DESIGN.md`](../DESIGN.md).

---

## Wave 1 — Android Scaffold & `proot` + `agy` Feasibility Spike *(Complete)*
**Goal:** Prove end-to-end on a real `arm64-v8a` Android device (and `x86_64` emulator) that Agynt can bootstrap Debian `arm64` in `proot`, download/install `agy` from Google's official installer, sign in via `agy login --no-browser`, and complete an `agy acp --stdio` `initialize` + `session/prompt` round-trip.

### Deliverables
1. [x] Scaffold `android/` Gradle project (`us.snakepit.agynt`, Kotlin + Jetpack Compose + Material 3 Expressive, `compileSdk 37.2`, `targetSdk 36`, `minSdk 26`).
2. [x] Package `proot` (`libproot.so` + `libproot-loader.so`) in `jniLibs/arm64-v8a/` (and `x86_64/` for emulator).
3. [x] Implement `ProotRuntimeManager`:
   - Download & SHA-256 verify minimal Debian `arm64` rootfs tarball into `filesDir/rootfs/`.
   - Dynamic `/etc/resolv.conf` sync from `ConnectivityManager`.
   - First-run `agy` installer wrapper (`https://antigravity.google/cli/install.sh`) + `agy --version` health check + `agy.*.old` backup pruner.
4. [x] Implement `AgyAuthFlow`:
   - Spawn `agy login --no-browser` inside `proot`, capture official Google OAuth URL, open Chrome Custom Tab, pipe returned auth code to stdin, verify `agy login --status`.
5. [x] Implement `LocalProotAcpTransport` + minimal `AcpSessionController` (port core JSON-RPC 2.0 state machine from Gravity Well).

### Exit Criteria (Hard Gate)
- Cold install APK on physical ARM64 Android phone → bootstrap succeeds cleanly with zero root and zero ADB tricks.
- `agy acp --stdio` responds to `initialize`, `session/new`, and streams a full `session/prompt` reply.
- Measure and record cold-start time, RSS memory footprint, and total storage used.

---

## Wave 2 — Assistant Mode MVP & Persistent Memory *(Complete)*
**Goal:** Turn the Wave 1 prototype into a genuinely pleasant daily-driver local personal assistant.

### Deliverables
1. [x] Implement `AgyntDbHelper` (`SQLiteOpenHelper` WAL schema from `SPEC.md` D13).
2. [x] Implement `AssistantWorkspaceManager`:
   - Seed `/root/agynt/` (`SOUL.md`, `USER.md`, `MEMORY.md`, `daily/`, `notes/`).
   - Seed built-in `agynt` agent profile (`/root/.gemini/config/agents/agynt.md`).
3. [x] Build Material 3 Expressive **Chat** and **Mind** tabs:
   - Streaming Markdown chat console, collapsed single-line tool/thought chips, docked non-blocking Approval & Elicitation cards.
   - **Memory** browser/editor (`SOUL.md`, `USER.md`, `MEMORY.md`, daily notes) + zip export/import.
4. [x] Implement `AgyntSessionService` (Foreground Service during active turns) + idle `proot` auto-reaper (`10 min` default) + Settings storage/update screen (`agy update` + `.old` cleanup).

### Exit Criteria
- Multi-turn local conversations persist across app restarts via ACP `session/load`.
- Assistant reads and updates `MEMORY.md` visibly; user can edit memory files directly in the Mind tab.
- Local `proot` process cleanly shuts down when idle with zero zombie processes.

---

## Wave 3 — On-Device Android MCP Bridge (`agynt-android-mcp`) *(Complete)*
**Goal:** Give local `agy` safe, approval-gated access to phone context and personal-assistant tools.

### Deliverables
1. [x] Implement loopback-only `AgyntAndroidMcpServer` (`127.0.0.1:<ephemeral-port>`, per-launch random 256-bit Bearer token) and auto-register it in `proot`'s `mcp_config.json`.
2. [x] **Tier 1 Tools (Read / Local):** `device_status`, `clipboard_read`, `notes_search`, `notes_append`, `reminders_list`, `reminders_create` (`AlarmManager`), `calendar_list_events`, `share_inbox_list`.
3. [x] **Tier 2 Tools (Approval-Gated):** `calendar_create_event`, `clipboard_write`, `intent_open_url`, `intent_compose_email`, `intent_compose_sms`, `notification_post`.
4. [x] Build Buddy-style human-readable **Action Guard Cards** + **Phone Tools** settings screen (per-tool-group toggles + revocable `permission_rules`).
5. [x] Implement Android **Share Sheet** receiver (`ACTION_SEND` for text/URL/image/PDF → Ask Agynt or Save to Notes).

### Exit Criteria
- Loopback MCP rejects missing/wrong bearer tokens (`401`) and binds strictly to `127.0.0.1`.
- Sharing a URL from Chrome into Agynt summarizes it and optionally saves a note.
- Creating a calendar event triggers a plain-English docked approval card before touching Android's Calendar Provider.
- Unit tests cover every MCP tool schema, auth check, and Tier 2 approval gate.

---

## Wave 4 — Zero-Gateway SSH Project Mode & Conversational Handoff *(Complete)*
**Goal:** Connect directly to any remote Linux/macOS host running `agy` over plain SSH—zero custom gateway required.

### Deliverables
1. [x] Implement `KeyStoreVault` (`AndroidKeyStore` AES-GCM) for Ed25519 SSH key generation, private key import, and passphrase encryption.
2. [x] Implement `SshHostManager` + 3-leg SSH onboarding wizard (TOFU SHA-256 host key pinning → `agy --version` & `agy login --status` probe → `agy acp --stdio` `initialize` probe). Support Ed25519 keys and Tailscale SSH.
3. [x] Implement `SshExecAcpTransport` (`JSch` `exec` channel → `agy acp --stdio` with keepalive + reconnect + `session/load` recovery).
4. [x] Build **Projects** tab & **Project Mode** chat enhancements:
   - Remote host cards, pinned workspaces, remote folder picker (SFTP), `@file` picker (`rg --files`), `Files Changed` card with Unified/Word diff viewer, model/effort/mode switcher.
   - Optional **"Run in background on host"** mode using `agy server` + `agy --server --output-format stream-json -p=<prompt>`.
5. [x] Implement **Conversational Handoff** (`remote_hosts_list` + `dispatch_remote_task` MCP tools in `agynt-android-mcp`):
   - Local Assistant creates a linked Project Mode session and renders a live **Linked Project Card** inline in Assistant chat.

### Exit Criteria
- JVM integration tests pass against an embedded Apache MINA SSHD mock server (including TOFU mismatch rejection and disconnect/reconnect recovery).
- Real Android device connects over Tailscale SSH / OpenSSH to a Linux host with zero custom gateway installed, runs an ACP coding turn, approves a tool call, and reviews a diff.
- Saying *"Check git status in gravity-well on my workstation"* in Assistant Mode hands off cleanly to Project Mode.

---

## Wave 5 — Voice, Routines, Push & Cloud `--remote-agent` *(Complete)*
**Goal:** Complete the Hermes-like personal assistant experience for hands-free and proactive daily use.

### Deliverables
1. [x] Port & refine two-way **Voice Mode** (STT + streaming TTS + tap-to-interrupt barge-in) and **Quick Settings Tile** (`Ask Agynt`).
2. [x] Implement **Local Scheduled Routines** (`AlarmManager` triggering local `agy --agent agynt --dangerously-skip-permissions --output-format json --print-timeout 150s -p=<prompt>` with explicit `[SILENT]` suppression → **Inbox** items + Android notifications + 1-tap `Continue in Chat`).
3. [x] Implement **UnifiedPush / `ntfy.sh`** auto-detection + auto-configuration (`io.heckel.ntfy`) + copyable Antigravity host hook snippet.
4. [x] Implement **`CloudRemoteAgentTransport`** (`agy --remote-agent`) so users without a home Linux machine can use Project Mode against GitHub repos.
5. [x] Add home-screen widgets (**Quick Ask**, **Active Tasks**, **Quota Gauge**).

### Exit Criteria
- Morning briefing routine fires on schedule, reads calendar/notes, posts a clean notification, and opens into chat.
- Voice Mode handles multi-turn barge-in cleanly.

---

## Wave 6 — Optional Tier 3 Accessibility Automation & Release Hardening *(Complete)*
**Goal:** Optional Buddy-style phone control (strictly opt-in) + F-Droid / GitHub release polish.

### Deliverables
1. [x] Optional `AgyntAccessibilityService` (disabled by default, clear privacy explainer) exposing `screen_read_tree`, `screen_tap`, `screen_type`, `screen_scroll`, `app_launch` with mandatory one-time approval gates on sensitive actions and password redaction.
2. [x] Accessibility & touch-target audit (`compose-a11y-check`), expanded `SecretRedactor` (PEM private keys, GitHub tokens), ProGuard/R8 release keep rules, and `scripts/verify_release_apk.sh` confirming zero proprietary binaries or secrets in APKs.
3. [x] F-Droid / Fastlane listing metadata (`fastlane/metadata/android/en-US/`, `metadata/us.snakepit.agynt.yml`) and release build verification (`assembleRelease`). Release signing key setup and tag publishing remain user-controlled.

---

## Key Technical Risks & Mitigations

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| `agy` fails inside `proot` due to syscall/seccomp/netlink quirks on Android | Medium | High | **Wave 1 spike tests this first** on a real ARM64 Android phone before building UI; capture `proot -v` traces and test `/proc` binds & glibc loader fallback (`ld-linux-aarch64.so.1`). |
| Android 12+ Phantom Process Killer terminates `proot` mid-turn | Medium | Medium | Foreground Service (`dataSync`) during active turns + idle auto-shutdown when inactive + clear user guidance if OEM battery killer intervenes. |
| Mobile network drops terminate SSH `agy acp --stdio` turns | High | Medium | 15s SSH keepalive + `session/load` auto-reconnect + opt-in `agy server` detached mode for long remote tasks. |
| Large `agy` binary (`360 MB`) + updates bloat phone storage | High | Low | Auto-prune `agy.*.old` after verified updates + transparent Storage card in Mind/Settings. |
| Google changes `agy` installer URL or CLI flags | Low | Medium | Keep installer URL and CLI arg mapping centralized in a single `AgyCliContract.kt` config module with clear error surfacing. |
