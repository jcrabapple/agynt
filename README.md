# Agynt

A **Hermes-inspired personal AI assistant for Android** powered by **Google Antigravity (`agy`)**—running locally on your phone for zero-setup everyday assistance, with a zero-gateway **Project Mode** that connects directly to your remote Linux/macOS `agy` over SSH (or Google's cloud `--remote-agent`) for heavy coding tasks.

> **Status:** Architecture & Design Specification (`Wave 0 — Spec Locked`)  
> **Application ID:** `us.snakepit.agynt`  
> **Sibling Project:** [Gravity Well](../gravity-well) (coding-console & self-hosted gateway for Antigravity)

---

## Why Agynt?

- **Zero server setup to start:** Like Buddy on F-Droid, Agynt bootstraps a minimal ARM64 Debian (`glibc`) `proot` environment inside the app and runs Google's official `agy` CLI installer on first launch. Sign in once via Google's official browser OAuth (`agy login --no-browser`) and start chatting immediately.
- **Personal assistant first, coding second:** Everyday chat, persistent personal memory (`SOUL.md` / `USER.md` / `MEMORY.md`), voice mode, share-sheet intake, reminders, and opt-in phone-native MCP tools (calendar, clipboard, notifications, optional accessibility)—without cluttering the main screen with IDE chrome.
- **Zero-gateway remote Project Mode:** When you need to work on a real codebase or run heavy desktop/server tools, flip into **Project Mode** (or ask your local assistant to hand off a task). Agynt opens an encrypted SSH `exec` channel directly to `agy acp --stdio` on your remote workstation or VPS—**no custom Python/Node gateway, no systemd daemon, and no reverse proxy required** beyond plain SSH or Tailscale SSH.
- **Cloud fallback with no home server:** Users without a remote workstation can still run coding tasks via Antigravity's built-in `agy --remote-agent` cloud workspaces.

---

## Antigravity Terms of Service Posture

Agynt is designed from day one to stay strictly within Section 6 of the **Google Antigravity Additional Terms of Service**:

1. **Unmodified official runtime only:** Agynt runs the unmodified `agy` binary through officially supported interfaces (`agy acp --stdio`, `agy -p`, `agy login --no-browser`, `agy --remote-agent`).
2. **No binary bundling / redistribution:** The `agy` binary is **never** bundled in the APK or git repo; it is downloaded at runtime on the user's device from Google's official installer (`https://antigravity.google/cli/install.sh`).
3. **Zero credential extraction:** Agynt never reads, copies, parses, or proxies Antigravity OAuth tokens. All authentication stays inside `agy`'s own runtime.
4. **No raw model proxying or multi-user pooling:** Antigravity remains the real agent harness (retaining its own runtime, tool loop, and single-user session identity).

---

## High-Level Architecture

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                         Agynt Android App                               │
│                (Kotlin + Jetpack Compose + Material 3)                  │
│                                                                         │
│  ┌─────────────────────┐   ┌──────────────────────┐   ┌──────────────┐  │
│  │  Assistant Mode UI  │   │   Project Mode UI    │   │ Voice / Share│  │
│  │  Chat · Memory ·    │   │  Workspaces · Diffs  │   │  Sheet ·     │  │
│  │  Approvals · Notes  │   │  Approvals · Files   │   │  Widgets     │  │
│  └──────────┬──────────┘   └──────────┬───────────┘   └──────┬───────┘  │
│             └─────────────────────────┼──────────────────────┘          │
│                                       ▼                                 │
│                        Unified AcpTransport Layer                       │
│                     (ACP JSON-RPC 2.0 over stdio)                       │
│          ┌────────────────────────────┼───────────────────────┐         │
│          ▼                            ▼                       ▼         │
│  ┌──────────────────┐       ┌──────────────────┐     ┌────────────────┐ │
│  │ LocalProotAcp    │       │ SshExecAcp       │     │ CloudRemote    │ │
│  │ Transport        │       │ Transport        │     │ AgentTransport │ │
│  │                  │       │ (sshj / Ed25519) │     │ (--remote-agent│ │
│  │ Debian arm64     │       └────────┬─────────┘     │  in local agy) │ │
│  │ proot rootfs     │                │               └────────────────┘ │
│  │ └─ agy acp       │                │ SSH exec (no custom gateway!)    │
│  │    --stdio       │                ▼                                  │
│  │        ▲         │       ┌────────────────────────────────────┐      │
│  └────────┼─────────┘       │ Remote Linux / macOS Host          │      │
│           │ MCP (127.0.0.1) │  └─ agy acp --stdio (or agy server)│      │
│  ┌────────┴─────────┐       └────────────────────────────────────┘      │
│  │ agynt-android-mcp│                                                   │
│  │ Calendar·Notes·  │                                                   │
│  │ Clipboard·Notify │                                                   │
│  │ ·Handoff·(A11y)  │                                                   │
│  └──────────────────┘                                                   │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## Documentation Index

| Document | Purpose |
|---|---|
| [`docs/SPEC.md`](docs/SPEC.md) | Full architecture specification (`D1..D16`), `AcpTransport` contract, `proot` Debian runtime design, `agynt-android-mcp` tool schema, SSH Project Mode protocol, and SQLite WAL DDL. |
| [`DESIGN.md`](DESIGN.md) | Material 3 Expressive visual design system, Assistant vs. Project mode UX, onboarding flow, approval cards, and typography/color tokens. |
| [`docs/PLAN.md`](docs/PLAN.md) | Phased implementation roadmap (`Wave 0` through `Wave 6`), validation spikes, risk mitigations, and release readiness criteria. |

---

## Planned Repository Structure

```text
agynt/
├── README.md
├── DESIGN.md
├── docs/
│   ├── SPEC.md        # Architecture specification & wire/tool contracts
│   └── PLAN.md        # Phased delivery roadmap & verification gates
└── android/           # Native Kotlin + Jetpack Compose app (us.snakepit.agynt)
    └── (scaffolded in Wave 1)
```
