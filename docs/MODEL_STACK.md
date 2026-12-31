# Model Stack & Optional Colab GPU Training

## 1. Zero-Cost Production Stack (Google AI Studio Free Tier, Dec 2026)

| Role | Model | Free-Tier Limits | Notes |
| :--- | :--- | :--- | :--- |
| Layer 0 (Local) | `LocalIntentRouter` | Unlimited (0 ms) | Stop/Ruko, Home/Back/Recents, Alarm/Timer, Mode switch |
| Layer 1 (Firewall) | `SafetyFirewall` | Unlimited (<1 ms) | Deterministic UPI/bank hard-block, `FLAG_SECURE`, OTP/PIN, rate limits |
| Layer 2 (Safety + Router) | **`gemini-decision-2`** (`v1beta`) | **200 RPM · 50K TPM · 10K RPD** | ~123 ms, 0 output tokens, 8 checks in 1 pass, fail-closed |
| Voice Live (Hinglish) | **`gemini-live-1`** (`v1beta`) | **5 RPM · 65K TPM · 20 RPD** | 70+ langs, `Fola` voice, barge-in; reuse 1 session per task |
| Fast Planner | **`gemini-3.5-flash-lite`** (`v1`) | Free tier (`store: false`) | Everyday Type/Agent steps |
| Deep Planner | **`gemini-helium`** (`v1`) | Free tier (`store: false`) | Complex multi-step reasoning |
| Privacy Alt | `gemma-4-31b-it` / Ollama | Local or OpenRouter | Zero Google egress |

## 2. Why Not Train an LLM From Scratch on Colab?
Training a competitive multimodal GUI agent from scratch takes massive curated trajectories and multi-H100 clusters. A single Colab T4/L4 GPU **is** ideal for **two compact complementary models**:
1. **`colab/01_hinglish_safety_classifier.ipynb`**: Fine-tune a tiny multilingual MiniLM/DistilBERT classifier on **synthetic** English + Hinglish payment/OTP/injection phrases → export INT8 ONNX/LiteRT (~20–60 MB) for <5 ms offline Layer-1.5 scoring on Snapdragon 7s Gen 3.
2. **`colab/02_optional_gui_grounder_qlora.ipynb`**: QLoRA fine-tune a small open-weight VLM grounder (`Qwen`/`Gemma`) on public synthetic UI-tree datasets → serve locally on Ollama/vLLM via `OpenAiCompatibleClient`.

> **Data Rule**: Never train on personal screenshots, banking apps, OTPs, chats, or private logs. Synthetic/public data only!
