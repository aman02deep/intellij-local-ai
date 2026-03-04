# Local AI — IntelliJ Plugin

A lightweight, open-source IntelliJ plugin that runs LLMs entirely locally using `llama.cpp`.
Designed for 16 GB RAM machines running heavy Java/AEM workloads.

## Features

- **Local chat** — SSE streaming chat in the IDE side panel.
- **Model Manager** — Built-in `.gguf` downloader with SHA256 integrity, resume, and disk checks.
- **Editor Integration** — FIM inline autocomplete, plus Explain / Javadoc / Refactor right-click actions.
- **Context-Aware** — Built-in BM25 RAG indexer parsing Java, AEM HTL, and Dialog XMLs.
- **Secure by default** — Per-session auth tokens, strict `127.0.0.1` binding.
- **Kill Switch** — Status bar widget to instantly kill background inference servers.

## Installation

### Option 1: Sandbox IDE (For Testing / Development)
Launch a temporary, isolated instance of IntelliJ with the plugin pre-installed. Best for testing out features.
```powershell
$env:JAVA_HOME = "C:\Program Files\JetBrains\IntelliJ IDEA 2025.3.2\jbr"
.\gradlew.bat runIde
```

### Option 2: Permanent Installation (For Daily Use)
Install the plugin into your main regular IntelliJ IDEA instance.

1. Build the distributable ZIP file:
   ```powershell
   $env:JAVA_HOME = "C:\Program Files\JetBrains\IntelliJ IDEA 2025.3.2\jbr"
   .\gradlew.bat buildPlugin
   ```
2. Open your main IntelliJ IDEA.
3. Go to **Settings** (Ctrl+Alt+S) -> **Plugins**.
4. Click the gear icon ⚙️ at the top right of the Plugins window and select **"Install Plugin from Disk..."**.
5. Navigate to `c:\Learning\Projects\intellij-ai-local\build\distributions\` and select the `intellij-ai-local-1.0.0.zip` file.
6. Click **Restart IDE**.

## Getting Started

1. When you first open the IDE, the **Local AI Setup Wizard** will launch automatically.
2. Follow the wizard to select your binary variant (CPU/CUDA/Vulkan).
3. Select or download a `.gguf` model (recommended: `Mistral 7B Q4_K_M`).
4. Keep the default ports unless warned they are in use.
5. Finish the wizard. You can now use the **Local AI** tool window on the right sidebar!

## Default Ports
| Server | Default Port |
|---|---|
| Chat (`llama-server`) | 18080 |
| Embed (Phase 1.5+) | 18081 |

Both ports are configurable in Settings.

## Architecture

See the [implementation plan](.gemini/brain/implementation_plan.md) for the full phased architecture.

## Development

```bash
./gradlew buildPlugin        # Build the distributable plugin ZIP
./gradlew runIde             # Launch a sandboxed IntelliJ with the plugin loaded
```

## Implementation Status

| Phase | Scope | Status |
|---|---|---|
| 1 | Core: process manager, chat UI, HTTP client, port validation | ✅ Complete |
| 1.2 | Security (Tokens), Diagnostics ToolWindow, Setup Wizard | ✅ Complete |
| 1.5 | Model Manager (Downloader), Kill Switch Widget | ✅ Complete |
| 2 | Inline Autocomplete, Editor Context Actions, Priority Queue | ✅ Complete |
| 3 | RAG / BM25 / AEM & Java PSI token extraction | ✅ Complete |
| 4+ | Semantic upgrade (sqlite-vss), Enterprise | ⬜ Out of Scope |
