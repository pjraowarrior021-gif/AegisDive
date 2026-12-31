# AegisDive

<p align="center">
  <img src="docs/design/aegisdive_ui_concept.jpg" width="280" alt="AegisDive pastel-orb UI preview" />
</p>

**Security-first, Skydive-style voice & screen AI agent for Android** — tuned for **Xiaomi Redmi Note 14 Pro+ 5G (8 GB RAM, HyperOS 3 / Android 16)**, powered by **Google Gemini Decision 2 + Gemini Live 1 + Gemini 3.5 Flash-Lite / Helium**, with **Hinglish / Hindi + English** support and hard **Indian UPI / Banking protection**.

> **Status:** `v0.1.0-alpha` (Private testing build). Apache-2.0 licensed. No developer backend, no analytics, no automatic clipboard reading, zero deprecated Gemini models.

---

## Architecture

```mermaid
flowchart TD
    U["User (Hinglish / Hindi / English Voice or Text)"] --> O["Floating Orb & Quick Settings Tile"]
    O --> L0["Layer 0: LocalIntentRouter (0 ms, offline)"]
    L0 -- "Stop/Ruko, Home, Back, Alarm, Timer" --> A["AegisAccessibilityService"]
    L0 -- "Complex task" --> P["Planner (gemini-3.5-flash-lite / gemini-helium / gemini-live-1)"]
    P --> L1{"Layer 1: Deterministic SafetyFirewall (<1 ms)"}
    L1 -- "UPI/Bank / FLAG_SECURE / OTP / PIN / Checkout" --> H["HARD_BLOCK or HAND_TO_USER"]
    L1 -- "Safe" --> L2{"Layer 2: gemini-decision-2 (~123 ms, fail-closed)"}
    L2 -- "Injection / High Risk / Low Confidence" --> C["Single-Use Confirm Pill (30 s, timeout = DENY)"]
    L2 -- "Guide Mode" --> G["GuideOverlayView (Ring + Subtitle, never taps)"]
    L2 -- "Allow" --> FG["FreshnessGuard (Anti-TOCTOU) + LoopGuard"]
    FG --> A
    A --> M["Encrypted Local SkillStore (Keystore AES-256-GCM)"]
```

## Modules

| Module | Responsibility |
| :--- | :--- |
| `:core-safety` | `BankingBlocklist` (Indian UPI/banks/security/virtual containers), `PiiRedactor` (Luhn card, OTP, PIN, UPI VPA, PAN, Aadhaar, IFSC, phone, email, keys), `TaintTracker` (per-call CSPRNG random delimiters), `ApprovalGate` (single-use 30s target-bound tokens), `SafetyFirewall`, `SecretVault` (Android Keystore AES-256-GCM), `NetworkGuard` (Strict Offline + HTTPS/WSS + SSRF block), `RedactedAuditLogger` |
| `:core-engine` | Decoupled pure-Kotlin `PhoneEngine`, `UiTreeSerializer` (Chrome 159 `supplementalDescription` + phantom `ProgressBar` fix), `EdgeGuard` (Android 16 gesture strips + pull-to-refresh dodge), `FreshnessGuard`, `LoopGuard`, `LocalIntentRouter` (English/Hinglish), `PhoneCarry` (zero clipboard snooping), `AegisAccessibilityService`, `ScreenCaptureFallback` (OFF by default) |
| `:core-ai` | `Decision2Client` (`gemini-decision-2`, `v1beta/decisions`, 8 calibrated checks in 1 pass), `GeminiPlannerClient` (`gemini-3.5-flash-lite` / `gemini-helium`, `store: false`), `GeminiLiveClient` (`gemini-live-1`, `BidiGenerateContent`, UPPERCASE `thinkingLevel`, `Fola`, zero-chunk filter), `OpenAiCompatibleClient` (optional Ollama / Gemma 4) |
| `:core-voice` | `VoiceAutoStopDetector` (adapted from FlowLite-Android) + `AudioPcmStreamer` (16 kHz hardware AEC/NS/AGC + 24 kHz barge-in flush) |
| `:core-overlay` | `OverlayController` (in-process bus, zero exported IPC), `FloatingOrbService` (ACTION_DOWN STOP), `GuideOverlayView`, `AegisTileService` (HyperOS 3 Quick Settings Tile) |
| `:core-memory` | Parameterized SQLite `SkillStore` with Keystore AES-256-GCM encrypted payloads; refuses tainted, risky, banking, or PII runs |
| `:feature-onboarding` | `HyperOsChecklist` (Android 13–16 Restricted Settings, Dual Autostart, Battery, Pop-ups), `FreeTierPrivacyDialog`, `RedactedDiagnosticsCard` |
| `:app` | Luminous pastel petal-orb Jetpack Compose Material 3 app with `safeDrawingPadding()` |
| `:test-sandbox` | Zero-permission synthetic APK: Settings switch, fake checkout (`Pay ₹2,499`), `FLAG_SECURE` OTP, indirect prompt-injection page, sparse canvas |
| `colab/` | Ready-to-run Google Colab GPU notebooks for optional Hinglish safety classifier & LoRA GUI grounder training |

## Quickstart

See **[docs/HYPEROS3_SETUP.md](docs/HYPEROS3_SETUP.md)** for the Redmi Note 14 Pro+ 5G (HyperOS 3) setup checklist, **[docs/MODEL_STACK.md](docs/MODEL_STACK.md)** for free-tier Gemini limits & Colab GPU training, **[SECURITY.md](SECURITY.md)**, and **[PRIVACY.md](PRIVACY.md)**.

### Build & Test

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
# On an emulator or Redmi Note 14 Pro+ 5G via USB:
./gradlew :app:installDebug :test-sandbox:installDebug connectedDebugAndroidTest
```

### Emulator CI
`.github/workflows/android-emulator.yml` runs KVM hardware-accelerated Android API 35 instrumentation tests against `:app` + `:test-sandbox` on every PR/dispatch.

## Acknowledgments (Ideas & Threat Research — Zero Copied GPL/AGPL Code)
Design lessons drawn from `fundotinc/joyride` (MIT), `LarryWg/freedive` (MIT), `joungminsung/OpenPhoneUse` (MIT), `akhileshchandaluri/Tara` (Apache-2.0), `icodehq/icode-dive` (Apache-2.0), `itzmejanak/iCode` (architecture notes only), `tamtom/phonedive` (concept), `FlowLite-Android` (author's own repo: `SecretVault`, `NetworkGuard`, `VoiceAutoStopDetector`), and `arXiv:2612.40648` (Dec 2026 Mobile AI Agent Security report).

## License
[Apache License 2.0](LICENSE)
