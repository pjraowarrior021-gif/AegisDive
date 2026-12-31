# Privacy Policy (AegisDive)

- **No developer server, no accounts, no analytics, no ads, no crash telemetry.**
- **Zero automatic clipboard access** (never reads or overwrites your clipboard).
- **No keystroke snooping** (`typeViewTextChanged` is intentionally omitted from `accessibility_service_config.xml`).
- **Backups disabled** (`android:allowBackup="false"` and `data_extraction_rules.xml` exclude everything).

## What Leaves Your Phone (Only When Strict Offline Mode is OFF)

| Destination | Data Sent | Safeguards |
| :--- | :--- | :--- |
| `generativelanguage.googleapis.com` (your own BYO key) | Your command + compact UI-tree JSON (with PII redacted) + optional voice audio in Live mode | `store: false` where supported; banking/UPI apps & `FLAG_SECURE` hard-blocked; OTP/PIN/card/UPI/PAN/Aadhaar/email/phone redacted before send; explicit Free Tier consent dialog |
| Custom HTTPS / `127.0.0.1` endpoint (only if configured by you) | Command + redacted UI-tree JSON | `NetworkGuard` enforces HTTPS (except explicit loopback opt-in) & blocks private LAN/metadata SSRF |

## Local Storage
- API keys: **Android Keystore AES-256-GCM** (`MODE_PRIVATE`).
- Shortcuts (`SkillStore`): **SQLite** with encrypted JSON payloads; tainted/risky/banking runs are refused.
- Audit log (`aegis_audit.jsonl`): redacted ring buffer (max 500 entries, clearable anytime inside **Shield** tab).
