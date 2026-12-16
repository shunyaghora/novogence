# NovoChat

A fast, zero-dependency, native macOS desktop chat application (inspired by Open WebUI) for chatting with a remote **LM Studio** server or any **OpenAI-compatible API**.

## Features

- **Remote LM Studio & OpenAI-Compatible APIs**: Configure multiple API connections with custom Base URL, Bearer API key, custom HTTP headers (for reverse proxies / Cloudflare Access), and opt-in self-signed TLS support for LAN HTTPS servers.
- **Model Selector & Default Model**: Live model discovery via `GET /v1/models`, searchable model picker in the header, manual model ID fallback, and one-click **Set as Default** persistence.
- **Temporary Mode by Default**: Every new chat opens in **Temporary Mode** (strictly in-memory, nothing written to disk). Click **Save Chat (`⌘S`)** to persist a conversation with a custom or AI-generated title into local SQLite storage.
- **100% Local Document & Image Parsing**:
  - Drag-and-drop, attach via picker, or paste (`⌘V`) images and documents directly into chat.
  - **Images** (`.png`, `.jpg`, `.webp`, `.heic`, `.gif`, `.tiff`): Locally resized and sent as multimodal Base64 payloads, with optional on-device **Apple Vision OCR** for text-only models.
  - **Documents**: Local parsing via Apple `PDFKit` (with on-device `Vision` OCR fallback for scanned PDFs), local `.docx` / `.xlsx` XML parsing, `AppKit` `.doc`/`.rtf`/`.odt`, CSV/TSV Markdown tables, HTML text extraction, Markdown, JSON, and source code.
- **DuckDuckGo Local Web Search**: Built-in `web_search` and `fetch_webpage` tools running 100% locally with zero API keys, plus automatic pre-fetch fallback for models that do not support native tool calling.
- **Configurable MCP Servers**: Native Swift JSON-RPC 2.0 client supporting both **Stdio** (local subprocesses like `npx`, `uvx`, `python3`) and **Streamable HTTP / SSE** MCP servers, standard `mcpServers` JSON import/export, per-tool toggles, optional tool execution approval prompts, and stderr log inspection.
- **Markdown Skills (`.md`)**: Create, edit, import, or scan local folders of `.md` / `SKILL.md` instruction files (with optional YAML frontmatter), toggle skills per chat, set default skills, or invoke any skill inline with `/skill-name`.
- **Rich Chat UI**: Streaming responses, collapsible `<think>` / `reasoning_content` blocks, collapsible tool-call cards, Markdown tables, and fenced code blocks with one-click Copy.

## Requirements

- macOS 14.0+ (Apple Silicon or Intel)
- Swift 6.0+ / Xcode Command Line Tools (`xcode-select --install`) — **no Xcode.app, Node.js, or Docker required**.

## Build & Run Locally

```bash
# Run unit tests
./scripts/test.sh

# Build Universal NovoChat.app bundle (Apple Silicon + Intel)
./scripts/build_app.sh

# Launch NovoChat
open build/NovoChat.app

# Optional: Install to /Applications
cp -R build/NovoChat.app /Applications/

# If copying releases/NovoChat.app to another Mac and Gatekeeper flags quarantine:
xattr -cr /Applications/NovoChat.app
```

## Quick Start with Remote LM Studio

1. Open **Settings (`⌘,`) → Connections & Models**.
2. Set the **Base URL** to your remote LM Studio server (e.g. `http://192.168.1.50:1234/v1` or `https://lm.yourdomain.com/v1`).
3. Enter your LM Studio **API Key**.
4. Click **Test Connection & Fetch Models**, then click **Set Default** (`★`) next to your preferred model.
5. Start chatting in Temporary Mode — press `⌘S` anytime you want to save a conversation with a title.

## Local Data Location

- Settings & Saved Chats SQLite DB: `~/Library/Application Support/NovoChat/`
- Temporary chats are never written to disk unless explicitly saved.
