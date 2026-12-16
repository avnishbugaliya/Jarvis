# Jarvis Voice Assistant (Android)

A pure monochrome, voice-first Android assistant featuring a native 3D Fibonacci dot-sphere orb, offline Vosk wake-word detection, ultra-low-latency Gemini Live bidirectional audio streaming, and safety-guarded phone automation.

## User Review & Critical Decisions

> [!IMPORTANT]
> The decisions confirmed during clarification are locked in below, alongside two environment notes for your review before build execution begins.

- **Orb Interaction (Confirmed)**: Wake word only—tapping the centered 3D orb is purely visual and does not trigger or stop a call. Live sessions start automatically when the offline wake word detector hears *"hey jarvis"*, *"ok jarvis"*, or *"jarvis"* (with the hidden debug panel accessible by long-pressing the status line).
- **Offline Wake-Word Provisioning (Confirmed)**: The `vosk-model-small-en-us-0.15` model (~40 MB) will be bundled directly inside APK assets with compression disabled for model binaries and unpacked once to internal storage on first run.
- **Settings Scope & Persona Context (Confirmed)**: Settings remains strictly five rows separated by `1 px` hairline dividers. The system prompt defaults language to `"auto"` (matching whatever language or mixed phrasing like Hinglish the user speaks) and leaves user name as `"(not set)"`.
- **Toolchain & Verification Scope**: The project retains the environment's pre-verified AGP and Kotlin toolchain compatibility settings with `minSdk = 26`, and verification will produce the signed debug APK (`Jarvis-debug.apk`) and verify zero hardcoded API keys (no physical phone/ADB device is attached in the cloud container).

---

## 1. Overview & Core Concept

- **What It Does**: Jarvis runs quietly as a foreground microphone service listening offline for its wake phrase. Upon detection, it hands the microphone exclusively to a real-time Gemini Live WebSocket session, speaks with a warm, concise female voice (default **Kore**), and executes phone actions either through direct Android intents/APIs or a verified look-act-check accessibility loop.
- **Target Audience / Persona**: Users who want a distraction-free, voice-driven Android assistant using their own Gemini API key with zero accounts, zero cloud backend, and zero visual clutter.
- **Key Value**: Hands-free, sub-second voice conversation paired with deterministic safety-gated phone control—presented in an austere, high-contrast black-and-white interface.

---

## 2. User Experience & Visual Design

### Key User Flows

1. **First Launch & Onboarding Readiness**:
   - Opens to the pure black Home screen displaying the centered 3D orb in `STANDBY` state and `"add your api key in settings"` in spaced monospace lowercase beneath it.
   - Top-right displays the plain text link `"settings"` (no icon).
   - Grants microphone, notification, and optional battery optimization / contacts / call permissions through clean system prompts without dead-end affordances.
2. **Settings Configuration (5-Row Monochrome List)**:
   - **Row 1 — `api key`**: Shows `"not set"` or `"........"` + last 4 characters. Tapping opens a monochrome entry view (`paste`, `clear`, `save`, `cancel`) plus a live `"test"` action that connects to Gemini Live, awaits `setupComplete` (9s timeout), and displays `"ok"` or `"failed"`.
   - **Row 2 — `voice`**: Shows active voice (default `kore`). Opens the 8-voice picker (`Aoede`, `Charon`, `Kore`, `Fenrir`, `Puck`, `Leda`, `Orus`, `Zephyr`) where each row includes a live `"play"` preview button.
   - **Row 3 — `wake word`**: Monochrome toggle switch (default on) starting or stopping the offline foreground listener.
   - **Row 4 — `theme`**: `black` / `white` toggle that immediately inverts background, foreground, divider tokens, and system bar icon contrast.
   - **Row 5 — `phone control`**: Refreshes on `ON_RESUME` to show `"on"` or `"off"` for the accessibility service. Tapping when `"off"` opens an explainer detailing why access is needed and Android 13+ restricted-settings steps (*App info → three dots → Allow restricted settings*), with direct `"app info"` and `"open accessibility"` actions.
3. **Live Voice Call & Phone Action Loop**:
   - Wake phrase detected → brief synthetic two-tone chime → mic muted for 180 ms to prevent chime echo → `LISTENING` state as 16 kHz PCM streams upward.
   - Model thinks (`THINKING`: rapid `1.65 rad/s` Y-axis rotation, dots shrink to `0.72x`) → speaks (`SPEAKING`: sphere radius and dot sizes pulse with 24 kHz playback amplitude).
   - Barge-in interruption drains and flushes playback immediately and returns to `LISTENING`.
   - After 10,000 ms of non-speaking inactivity, the session closes cleanly and hands the microphone back to the offline wake-word engine.

### Visual Identity & Theme

- **Aesthetic Direction**: Ultra-minimalist monochrome instrument—zero gradients, zero neon glow, zero blur, zero chat bubbles, zero emojis, zero shadowed cards.
- **Color Palette & Mood**:
  - *Dark Theme (Default)*: `#000000` canvas, `#FFFFFF` primary ink/dots, `#808080` secondary labels, `#262626` hairline dividers.
  - *Light Theme (Exact Inverse)*: `#FFFFFF` canvas, `#000000` primary ink/dots, `#808080` secondary labels, `#D9D9D9` hairline dividers.
- **Typography & Hierarchy**:
  - System sans-serif `FontWeight.Light` for body/settings text.
  - System monospace lowercase with `2.4.sp` letter spacing for status labels (`standby`, `listening`, `thinking`, `speaking`, `add your api key in settings`, transient 4.5s socket/mic errors).
- **Adaptive Launcher Icon**:
  - Pure `#000000` vector background paired with a symmetrical `#FFFFFF` and `#808080` perspective Fibonacci dot-sphere centered inside the safe zone.
- **Interactive Feedback & Motion**:
  - Fade-only screen transitions (`220 ms` in / `180 ms` out), zero bounce.
  - Native Compose `Canvas` 3D Fibonacci sphere (700 points, `goldenAngle = PI * (3 - sqrt(5))`, perspective `2.8f / (2.8f - z2 * 0.6f)`), driven at display refresh rate via `withFrameNanos` with smooth exponential damping.
  - Hidden debug strip revealed by long-pressing the status label (state selector, audio level slider, pulse toggle).

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1 — Strict Single Microphone Owner Serialization**:
  - *Chosen Approach*: Centralize all audio transitions in a single controller mutex so Vosk's `AudioRecord` and `Recognizer` synchronously stop and close *before* Gemini Live opens `MicRecorder`, and vice versa when a call ends.
  - *Why*: Android audio HALs frequently fail or mute one stream when two `AudioRecord` instances contend for `VOICE_RECOGNITION` / `VOICE_COMMUNICATION`.
  - *Alternatives Considered*: Keeping Vosk paused or running concurrently—rejected due to hardware mic contention and echo leakage.
- **Decision 2 — Encrypted Local BYOK Storage Without Backend**:
  - *Chosen Approach*: Store the Gemini API key exclusively in `EncryptedSharedPreferences` (`MasterKey` `AES256_GCM`, `AES256_SIV` keys, `AES256_GCM` values) and connect directly over OkHttp WebSocket to `models/gemini-3.1-flash-live-preview`.
  - *Why*: Meets zero-backend, zero-login privacy expectations while keeping credentials encrypted at rest and unlogged in memory/APK.
  - *Alternatives Considered*: Local DataStore or build-time key injection—rejected for security and BYOK requirements.
- **Decision 3 — Code-Enforced Safety & Anti-Stuck Guardrails on Automation**:
  - *Chosen Approach*: Enforce sensitive-app blocking (banking, wallets, authenticators, password managers), password/PIN/Luhn card blocking, explicit `user_confirmed` gates for send/pay/delete/uncalled-contact actions, SHA-256 screen signature staleness checks, 25-step budget, and 3-repeat stuck detection in Kotlin—not just in the system prompt.
  - *Why*: Prompt-only safety can be bypassed by prompt injection from on-screen text; deterministic native enforcement guarantees hard stops.

---

## 4. Technical Architecture & Data Strategy

### Architecture & Component Diagram

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                          Jetpack Compose UI                             │
│  ┌───────────────────────────┐   ┌───────────────────────────────────┐  │
│  │ HomeScreen                │   │ SettingsScreen (5 Hairline Rows)  │  │
│  │ - 3D Fibonacci Orb Canvas │   │ - API Key Entry + Live WS Test    │  │
│  │ - Monospace Status Line   │   │ - 8-Voice Picker + Live Preview   │  │
│  │ - Hidden Debug Strip      │   │ - Wake Switch / Theme / Control   │  │
│  └─────────────┬─────────────┘   └────────────────┬──────────────────┘  │
└────────────────┼──────────────────────────────────┼─────────────────────┘
                 │ StateFlow<UiState>               │ Actions / Prefs
┌────────────────▼──────────────────────────────────▼─────────────────────┐
│                      JarvisController & Preferences                     │
│  - Single-owner mic state machine (STANDBY -> LIVE -> STANDBY)          │
│  - EncryptedSharedPreferences (API key) & app preferences               │
│  - 10s silence watchdog, up to 2 quiet reconnects, 50-entry memory log  │
└───────┬──────────────────────────┬───────────────────────────┬──────────┘
        │                          │                           │
┌───────▼──────────┐    ┌──────────▼───────────┐    ┌──────────▼──────────┐
│ Wake & Service   │    │ Live Audio & Socket  │    │ Tools & Safety      │
│ - ForegroundSvc  │    │ - GeminiLiveClient   │    │ - ToolDispatcher    │
│   (PARTIAL_WAKE) │    │   (text+binary UTF8) │    │ - BlockedApps/Text  │
│ - VoskModelLoader│    │ - MicRecorder (16k)  │    │ - ScreenInspector   │
│ - WakeWordEngine │    │ - PcmPlayer (24k)    │    │ - AccessibilitySvc  │
└──────────────────┘    │ - AudioSessionRouter │    │ - PermissionProxy   │
                        └──────────────────────┘    └─────────────────────┘
```

### Data Model & State

- **Orb & Session State**: `OrbState { STANDBY, LISTENING, THINKING, SPEAKING }` combined with smoothed `audioLevel (0f..1f)`, `statusMessage`, transient `errorMessage` (auto-cleared at 4.5s), and `debugOverride`.
- **Encrypted & User Preferences**: Encrypted API key, selected voice (`Kore` default among 8 voices), wake-word enabled flag (`true` default), theme polarity (`dark` default), and one-time battery prompt flag.
- **In-Memory Action Log**: Bounded ring buffer of the last 50 `(timestamp, tool, ok)` entries; typed text and API keys are never persisted or logged.

### Interactive Component & State Mapping

- **Status Line Long-Press** → Toggles debug override strip (`STANDBY` / `LISTENING` / `THINKING` / `SPEAKING`, audio slider, pulse toggle) to inspect orb physics offline.
- **Wake Word Match** (`WakeWordEngine`) → Stops Vosk & releases `AudioRecord` → acquires `AUDIOFOCUS_GAIN_TRANSIENT` + `MODE_IN_COMMUNICATION` + speakerphone routing → plays connection chime → opens Gemini Live WebSocket with `PromptBuilder` instructions & 16 `functionDeclarations` → starts 16 kHz `MicRecorder` (180 ms initial send mute) and 24 kHz `PcmPlayer`.
- **Incoming WebSocket Frames** → Decodes both text and binary `ByteString.utf8()` frames → dispatches `audio` chunks to `PcmPlayer`, handles `interrupted == true` by incrementing atomic generation and flushing audio immediately, or routes `toolCall` requests to `ToolDispatcher`.
- **Tool Execution & Safety** → Direct tools (`open_app`, `open_url`, `media_control`, `set_volume`, `set_flashlight`, `set_alarm`, `set_timer`, `call_contact`, `set_voice`, `task_done`) execute immediately or request confirmation/permissions via `PermissionProxyActivity`; UI tools (`inspect_screen`, `tap`, `type_text`, `scroll`, `press_key`, `wait`) run on `JarvisAccessibilityService`'s `HandlerThread` with 300 ms settle + 100 ms polling (up to 1.5s), SHA-256 screen signature checks, and `BlockedApps` enforcement before returning structured JSON `toolResponse`.
- **Voice Preview & Mid-Call Switch** → Settings `"play"` saves the voice and runs a short one-shot Gemini Live session saying *"Hi, this is my new voice."* Mid-conversation `set_voice(name)` validates the 8-voice allowlist, saves preference, waits for confirmation audio to finish, and quietly reconnects with the new voice.
