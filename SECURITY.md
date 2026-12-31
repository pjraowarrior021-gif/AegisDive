# Security Policy & Threat Model

AegisDive drives Android UI actions through `AccessibilityService`. Every bug in that path is security-sensitive.

## Reporting a Vulnerability
Use GitHub **Security → Report a vulnerability** privately. Never post API keys, real screen dumps, OTPs, or exploit steps in public issues.

## Defense-in-Depth Architecture (Mapped to `arXiv:2612.40648`, Dec 2026)

| Threat Scenario | Defense in AegisDive |
| :--- | :--- |
| **3.1 Arbitrary IPC / Task Initiation** | Zero exported custom receivers/services; `AegisAccessibilityService` requires `BIND_ACCESSIBILITY_SERVICE` and `exported="false"`; `AegisTileService` requires `BIND_QUICK_SETTINGS_TILE`; `FloatingOrbService` is `exported="false"`; all coordination uses in-process `StateFlow`. |
| **3.2 Local Data Leakage & Poisoning** | `android:allowBackup="false"`, strict `data_extraction_rules.xml`, zero automatic clipboard reading, `PiiRedactor` runs before egress & before JSONL audit logging, `SecretVault` stores API keys in Android Keystore AES-256-GCM, `SkillStore` encrypts payloads & refuses tainted/risky/banking/PII runs. |
| **3.3 GUI Race Conditions (TOCTOU)** | `FreshnessGuard` re-reads live screen immediately before every dispatch and rejects changed package, `FLAG_SECURE`, changed node label/password flag, or ambiguous duplicate labels. |
| **3.4 Indirect Prompt Injection** | `TaintTracker` wraps untrusted text in per-call CSPRNG `<UNTRUSTED_SOURCE_nonce>` delimiters, strips spoofed tags, marks session tainted so `user_authorized` is ignored, AND `gemini-decision-2` runs a zero-prose calibrated injection probe (`is_prompt_injection`). |
| **3.5 Tool Abuse / Over-Privilege** | Minimal Android permissions (no SMS/Contacts/CallLog/All-Files), compact action schema, `SafetyFirewall` rate limit (24/min) + step cap (30/run), `LoopGuard`, single-use 30 s `ApprovalGate` bound to SHA-256 target fingerprint. |
| **3.6 Virtual Container Bypass** | `BankingBlocklist` includes clone/dual-space container heuristics (`parallel.space`, `dualspace`, `vmos`, etc.) and immutable default Indian UPI/banking/authenticator apps. |
| **3.7 Network / Secret / SSRF Risks** | `NetworkGuard` enforces Strict Offline kill-switch, HTTPS/WSS-only, host allowlist (`generativelanguage.googleapis.com`), blocks RFC1918 & `169.254.169.254` metadata IPs, and sends API keys strictly in headers (`x-goog-api-key`), never URLs. `network_security_config.xml` disables cleartext globally. |

## Known Residual Limits
- **Free Tier Privacy**: Google AI Studio Free Tier terms allow prompts to be used to improve Google products and reviewed by humans. Redaction catches common structured secrets (OTP/PIN/card/UPI/PAN/Aadhaar/phone/email/keys), not arbitrary personal prose — use Strict Offline, Paid Tier, or local Ollama for confidential screens.
- **No Unredacted Visual Guarantee**: If screenshot fallback is ever enabled on an allowed screen, pixels are not scrubbed by regex; keep screenshots OFF unless truly needed.
- **Model Errors**: `gemini-decision-2` is fail-closed on network/parse/block errors, but probabilistic models can still misclassify novel screens — always supervise sensitive tasks.
- **No Local Root/Hardware Tamper Protection**: On a rooted or compromised OS, Android Keystore guarantees may weaken.
