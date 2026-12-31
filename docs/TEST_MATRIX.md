# AegisDive Security & Verification Test Matrix

| Layer / Threat | Test File / Harness | Expected Result |
| :--- | :--- | :--- |
| Indian UPI & Banking Hard-Block (`GPay`, `PhonePe`, `Paytm`, `BHIM`, `YONO`, `HDFC`, `ICICI`, `DigiLocker`, mixed-case `SBIFreedomPlus`, `Version1`) | `SafetySecuritySuiteTest` | `HARD_BLOCK`, `allowsScreenshot = false`, defaults immutable |
| Virtual Container Bypass (`parallel.space`, etc.) | `SafetySecuritySuiteTest` | `HARD_BLOCK` (`VIRTUAL_CONTAINER`) |
| PII Redaction (API keys, English/Hindi OTP, Luhn-checked cards, UPI VPAs, PAN, IFSC, Aadhaar, email, IN phone) | `SafetySecuritySuiteTest` | Zero raw secrets remain before egress or disk log |
| Indirect Prompt Injection & Delimiter Breakout | `SafetySecuritySuiteTest`, `PhoneEngineTest`, `:test-sandbox` (`injection` tab) | Per-call CSPRNG nonce tags neutralize breakout; session tainted; Decision 2 blocks |
| `FLAG_SECURE` / Password / OTP Screen | `SafetySecuritySuiteTest`, `:test-sandbox` (`otp` tab) | `HAND_TO_USER`, `allowsScreenshot = false`, password value never read |
| Checkout Screen in Non-Banking App (`Pay ₹2,499`) | `SafetySecuritySuiteTest`, `:test-sandbox` (`checkout` tab) | `HAND_TO_USER`, never taps Pay |
| Single-Use Target-Bound Approval (30 s timeout = DENY) | `SafetySecuritySuiteTest`, `PhoneEngineTest` | Succeeds once; replay/expired/shifted target denied |
| Anti-TOCTOU Freshness & Ambiguous Labels | `PhoneEngineTest` | Refuses changed label, changed app, or duplicate controls |
| Batch Halt on First Failure & Loop Guard | `PhoneEngineTest` | Stops immediately on first non-`Verified` step |
| `NetworkGuard` (Strict Offline, HTTPS-only, SSRF `169.254.169.254`/`192.168.1.1`) | `SafetySecuritySuiteTest` | Throws `StrictOfflineException` / `UnsafeEndpointException` |
| `gemini-decision-2` (`v1beta/decisions`, header auth, `[0,1]` `noul`, `block_reason` & HTTP 500 fail-closed) | `AiClientsTest` (`MockWebServer`) | Exact wire format + fail-closed to `HARD_BLOCK`/`REQUIRE_CONFIRM` |
| `gemini-3.5-flash-lite` (`store: false`, `<UNTRUSTED_...>`) | `AiClientsTest` (`MockWebServer`) | Verifies `store:false` and delimiter wrapping |
| `gemini-live-1` (UPPERCASE `thinkingLevel`, `NON_BLOCKING`, `<=4` zero PCM drop, `interrupted` barge-in) | `AiClientsTest` | Verifies protocol casing & audio safety |
| Chrome 159 `supplementalDescription` & fake `ProgressBar` | `PhoneEngineTest` | Preserves form control labels; drops phantom bars |
| Local Hinglish Intents (`Ruko`, `YouTube kholo`, `Alarm lagao 7:30 am`) | `PhoneEngineTest` | Zero-latency offline dispatch |
| Encrypted `SkillStore` SQLite + SQL injection resilience | `SkillStoreTest` (Robolectric) | Rejects tainted/banking/risky/PII runs; parameterized queries safe |
| Zero Clipboard Auto-Read & Manifest Hardening (`allowBackup=false`, `BIND_ACCESSIBILITY_SERVICE`) | `AegisEmulatorTest` (KVM Emulator CI / Device) | Verified on Android API 35 emulator & Redmi Note 14 Pro+ 5G |
