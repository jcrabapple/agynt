# Agynt — Design Specification (`DESIGN.md`)

> **Status:** Spec Locked (Wave 0)  
> **Design System:** Material 3 Expressive (`Obsidian` OLED default + `Warm Parchment Light` option)  
> **Core Principle:** *Personal assistant first, engineering power on tap.*

---

## 1. Visual Philosophy & Differentiation from Gravity Well

While [Gravity Well](../gravity-well/DESIGN.md) is an engineering command console designed around repositories, diffs, and host telemetry, **Agynt** is an everyday companion you open 20 times a day—to think out loud, capture a note, check your day, or kick off a task on your home machine.

1. **Calm, Conversational Default (Assistant Mode):**
   - Full-bleed Obsidian OLED canvas (`#050608`) with generous breathing room, crisp editorial prose (`16.sp / 24.sp`), and right-aligned soft user bubbles.
   - Tool executions and reasoning stay tucked into whisper-quiet single-line expandable pills (`Checked calendar · 3 events`) instead of dense terminal logs.
   - **Voice button** sits directly beside Send in the bottom capsule—first-class, not hidden inside `+`.
2. **Clear, Unmistakable Mode Identity (Assistant vs. Project Mode):**
   - A compact top pill toggles or identifies context at a glance:
     - **Assistant Mode** (`On Device` · warm amber/cyan soft dot) — clean chat, memory, voice, phone tools.
     - **Project Mode** (`workstation · feedecho` or `Cloud · repo` · emerald/violet live pill) — automatically surfaces coding affordances (Files Changed summary, diff viewer, `@file` picker, model/effort switcher, background-run toggle).
3. **Zero Modal Fatigue:**
   - Tool approvals (both Android MCP actions and remote SSH `agy` commands) dock cleanly directly above the composer so the conversation remains readable and scrollable.
   - Buddy-style **Action Guard Cards** for external/destructive Android actions use clear plain-English summaries (*"Create calendar event: Dentist — Tue 2:00 PM"*) rather than raw JSON payloads (with raw payload 1 tap away under `Details`).

---

## 2. Navigation Architecture

Phone layout uses a calm **3-tab floating pill bottom bar** (tablet `>=600.dp` uses a rail + two-pane detail layout):

| Tab | Purpose | Key Surfaces |
|---|---|---|
| **Chat** | Primary hub for Assistant conversations & pinned quick-start | Welcome canvas (new local Assistant chat), recent threads grouped or filterable by `All / Assistant / Projects`, Quick Capture / Voice FAB |
| **Projects** | Remote SSH hosts, pinned workspaces & Cloud `--remote-agent` repos | Host status cards (latency, `agy` version, SSH badge), 1-tap start new Project chat, Active / Background remote jobs, Add Host wizard |
| **Mind** | Personal assistant continuity & controls | **Memory** (`SOUL.md`, `USER.md`, `MEMORY.md`, daily logs), **Inbox & Routines** (scheduled briefings + handoff results), **Phone Tools** (Android MCP toggles & revocable rules), **Settings** (runtime storage, `agy` updates, SSH keys, theme) |

---

## 3. Core Screens

### 3.1 First-Run Bootstrap Wizard
- **Step 1 — Welcome & Consent Gate:** Explains what setup installs (`~35 MB` Debian `arm64` runtime, `~360 MB` official `agy` from Google, browser-owned sign-in, `~700–800 MB` total disk) and pauses until the user taps **`Begin Setup`** (or **`Resume Setup`** on a partial install) before any downloads begin.
- **Step 2 — Installing Runtime:** Single morphing M3 Expressive `LoadingIndicator` with 4 visible progress legs:
  1. `Preparing Debian arm64 environment`
  2. `Downloading official Antigravity CLI`
  3. `Setting up personal workspace & memory`
  4. `Signing in with Google` (opens Chrome Custom Tab for `agy login --no-browser`)
- **Step 3 — Make It Yours (Optional):** Pick assistant name/tone (seeds `SOUL.md`), toggle desired Phone Tools, optionally add first SSH host.

### 3.2 Assistant Chat Screen
- **Header:** Circular back `<`, centered 2-line title + subtle `On Device` subtitle, circular `⋮` menu (Memory, Model/Effort, Hand off to Project, New Chat).
- **Timeline:** Clean Markdown prose, collapsed 1-line tool/thinking chips, inline **Linked Project Cards** when a task has been dispatched to a remote host (shows live status pill + `Open Project →`).
- **Unified Bottom Capsule (`28.dp` radius):**
  - Docked Approval / Question card snaps directly above the input when needed.
  - `[+]` (Attach photo/file, Note/Memory, Hand off to Project, Slash commands) · Composer input · `[Mic / Voice Mode]` · `[Send / Stop]`.

### 3.3 Project Mode Chat Screen
- Inherits the exact same calm Obsidian canvas and docked capsule, adding only when relevant:
  - Subtitle shows `host · workspace` with SSH connection status dot (green connected, amber reconnecting).
  - Contextual `Files Changed` collapsible card with Unified/Word diff sheet.
  - `+` menu adds `@file` remote picker and `Run in background (agy server)` toggle.
  - Header `⋮` exposes `Model & Effort`, `Execution Mode (Ask / Accept Edits / Plan)`, and `Switch Workspace`.

### 3.4 Voice Mode Overlay
- Full-height serene obsidian sheet with reactive audio waveform ring, live transcript, streaming assistant reply, single prominent **Tap to Interrupt** gesture, and **Return to Text** toggle.

### 3.5 Action Guard Card (Docked Approval)
- Distinct amber accent strip (`#F6C358`) with clear human-readable summary:
  - **Local MCP action:** Icon + action sentence + target app/item + `[Details]` expander + `[Deny]` / `[Allow Once]` / `[Always Allow]`.
  - **Remote `agy` tool call:** Command/file path in recessed `stratumWell` monospace + dynamic ACP buttons (`Deny`, `Allow Once`, `Allow in Workspace`).

---

## 4. Theme & Token System

Inherits the strict WCAG 2.2 AA contrast (`>=4.5:1`), `dynamicColor = false`, and `>=48.dp` touch target invariants from Gravity Well:

### Default Preset: `Obsidian` (Dark)
- Canvas (`chassisVoid`): `#050608`
- Recessed well (`stratumWell`): `#0B0D12`
- Surface / Dock (`stratumBase`): `#111217`
- Raised chrome (`stratumRaised`): `#1C1E26`
- Elevated (`stratumElevated`): `#262833`
- Hairline: `#232631`
- Primary ink: `#F3F4F8` · Secondary: `#A6ADBE` · Muted: `#8890A4`
- Primary accent (`signalSky`): `#8AB4F8` (container `#192840`)
- Assistant / Approval warmth (`signalAmber`): `#F6C358` (container `#2B2416`)
- Remote / Live healthy (`signalEmerald`): `#6DD58C` (container `#0F261A`)
- Reasoning / Plan (`signalViolet`): `#C58AF9` (container `#261B38`)
- Destructive / Error (`signalCrimson`): `#F28B82` (container `#2A1617`)

### Secondary Preset: `Warm Daylight` (Light)
- Canvas: `#FCFBFA` · Surface: `#F4F2EE` · Raised: `#EAE6DF`
- Primary ink: `#1C1B19` · Secondary: `#524F4A` · Accent: `#0B57D0`

### Typography
- UI & Prose: System Sans / `Inter` (`16.sp / 24.sp` assistant prose for comfortable reading).
- Code, SSH fingerprints, commands, diffs, quota metrics: Monospace (`JetBrains Mono` / system mono, `tnum`).

---

## 5. Anti-Patterns Refused

- **No IDE clutter in Assistant Mode:** No permanent file tree, git branch bar, or terminal chrome while having a normal personal-assistant conversation.
- **No raw JSON approval modals:** Always render human-readable intent first for Android MCP actions; keep raw parameters 1 tap away.
- **No silent background battery drain:** Always make active local `proot` and SSH sessions visible via status indicator / Foreground Service notification, and auto-sleep idle local runtimes.
- **No black-box memory:** Every remembered fact lives in readable Markdown files the user can edit or delete anytime.
