# NovoChat for Android

A standalone native Android AI Chatbot application (Kotlin + Jetpack Compose + Material 3) built with full feature parity to **NovoChat for macOS**, designed to chat with your remote **LM Studio** server or any **OpenAI-compatible API**.

## Features

- **Remote LM Studio & OpenAI-Compatible APIs**: Configure multiple API connections with custom Base URL (auto `/v1` normalization), Bearer API key (AES-256-GCM Android Keystore encryption), custom HTTP headers (for reverse proxies / Cloudflare Access), and opt-in self-signed TLS support for LAN HTTPS servers.
- **Model Selector & Default Model**: Live model discovery via `GET /v1/models`, searchable model picker with provider switcher, manual model ID fallback, and one-tap **Set Default (`★`)** persistence.
- **Temporary Mode by Default**: Every new chat opens in **Temporary Mode** (strictly in-memory, nothing written to disk). Tap **Save Chat** to persist a conversation with a custom or AI-generated title into local SQLite storage (`chats.sqlite`). Includes full-text search across titles and messages, Pin/Unpin, Rename, Delete, and Markdown/JSON export.
- **100% On-Device Document & Image Parsing**:
  - Attach documents or pick photos directly from your phone.
  - **Images** (`.png`, `.jpg`, `.webp`, `.heic`, `.gif`, `.bmp`): Locally resized and sent as multimodal Base64 `image_url` payloads, with optional on-device **ML Kit OCR** for text-only models.
  - **Documents**: Local parsing via **PDFBox-Android** (with on-device `PdfRenderer` + ML Kit OCR fallback for scanned PDFs), local `.docx` / `.xlsx` / `.pptx` / `.odt` XML parsing, RTF text extraction, HTML text extraction, CSV/TSV Markdown tables, Markdown, JSON, and source code.
- **DuckDuckGo Local Web Search**: Built-in `web_search` and `fetch_webpage` tools running 100% locally with zero API keys, plus automatic pre-fetch fallback for models that do not support native tool calling.
- **Configurable MCP Servers**: Native Kotlin JSON-RPC 2.0 client supporting **Streamable HTTP / SSE** MCP servers (with `Mcp-Session-Id` & custom headers) and **Stdio**, standard `mcpServers` JSON import/export, per-tool checkboxes, optional in-chat tool execution approval prompts, and logs inspection.
- **Markdown Skills (`.md`)**: Create, edit, import, or scan external folders of `.md` / `SKILL.md` instruction files (with YAML frontmatter), toggle skills per chat, set default skills, or invoke any skill inline with `/skill-name`.
- **Rich Chat UI**: Streaming SSE responses, collapsible `<think>` / `reasoning_content` blocks, collapsible tool-call cards, Markdown headings/blockquotes/tables, and fenced code blocks with one-tap Copy.

## Install Prebuilt APK

Download and sideload the standalone APK from [`releases/NovoChat-v1.0.0.apk`](releases/NovoChat-v1.0.0.apk) on Android 8.0 (API 26) or newer.

## Build from Source

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

## Quick Start with Remote LM Studio

1. Open **Settings → Connections**.
2. Set the **Base URL** to your remote LM Studio server on your LAN or reverse proxy (e.g. `http://192.168.1.50:1234/v1` or `https://lm.yourdomain.com/v1`).
3. Enter your **API Key** (if required).
4. Tap **Test Connection & Fetch Models**, then tap **Set Default (`★`)** next to your preferred model.
5. Start chatting in Temporary Mode — tap **Save Chat** anytime to keep a conversation locally.
