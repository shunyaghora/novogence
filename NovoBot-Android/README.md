# NovoBot for Android

Local-first Android AI Assistant & Automated Phone-Use App by **NOVOGENCE**.

## Features
- **Automated Phone-Use (Accessibility Engine):** Inspect on-screen UI hierarchies, capture Set-of-Mark annotated screenshots, tap, long-press, type, scroll, swipe, pinch, two-finger rotate/swipe, launch apps/URIs, and run batched multi-step flows across screens with an unobtrusive floating Pause/Stop HUD and RiskGuard safety confirmations.
- **Default Temporary Mode (Save on Demand):** Every chat and phone-use session starts in ephemeral Temporary Mode and is never persisted to disk until you explicitly tap **Save Session**.
- **Two-Way Voice Exchange & Hands-Free Mode:** Full Speech-to-Text (STT) input, Text-to-Speech (TTS) reply playback, and continuous Hands-Free Mode with live listening/thinking/speaking states and quick Mute/Stop controls.
- **System Default Digital Assistant:** Eligible as Android's default digital assistant (`VoiceInteractionService`, `VoiceInteractionSessionService`, `ACTION_ASSIST`) to launch directly into Hands-Free voice mode.
- **LLM Reasoning Level Control (`Off` Option):** Explicitly set reasoning effort to `Off`, `Low`, `Medium`, `High`, or `Auto` for fast, low-latency replies and phone-use actions.
- **Strict Local-First Privacy:** Outbound network communication is strictly limited to your configured local OpenAI-compatible LLM endpoints and explicitly enabled MCP servers.
- **Local Document & Vision Parsing + Markdown Skills:** On-device parsing for PDF, DOCX, XLSX, PPTX, CSV, code, and images, plus `.md` Skills and MCP server support.
