# SelfAnalyst

**English** | [简体中文](README.zh-CN.md)

[Download for Windows](https://github.com/chunleik/self-analyst/releases) · [Website](https://chunleik.github.io/self-analyst/en/) · [v0.6.1 release notes](docs/releases/v0.6.1.md)

SelfAnalyst builds a local timeline of the apps you use, window titles, and time spent.
Review your day without a model, or connect one to ask **“What did I work on this week?”**
and turn the answer into a report.

![SelfAnalyst desktop chat interface](docs/mockups/desktop-chat-screenshot-en.png)

## Features

- **Review your day.** Explore the [dashboard timeline](docs/activity-statistics.md) by date.
  Each day starts at 04:00 local time. The dashboard labels partial summaries and lets you
  [repair failed summaries](docs/summary-repair.md) locally, even without a model.
- **Ask about your work.** Follow up on a timeline entry or attach PNG/JPEG images in chat.
  Select, paste, or drop up to 4 images per message, each up to 5 MiB and 20 megapixels (20 MiB total).
- **Create reports.** Ask for a spreadsheet, a Word report, or a slide deck. Refine it in chat
  and save a copy from the [file card](docs/document-generation.md).
- **Organize projects.** Link activities across days to projects, topics, and goals.
  Ask the assistant to correct or forget something it saved in long-term memory.
- **Connect tools and mail.** Review [MCP tools](docs/integrations.md) and approve calls in
  **Settings → Connections and tools**. Mail stays disabled until you authorize it.
  [Mail presets](docs/mail-integration.md) cover QQ, 163, 126, and personal Gmail accounts
  eligible for app passwords.

### Added to `main` after v0.6.1

These features are **not included in the v0.6.1 download**.

- **[File attachments](openspec/specs/chat-file-attachments/spec.md)** — Send text, Markdown, code,
  PDF, DOCX, XLSX, or PPTX alongside images. Attach up to 4 files per message, 10 MiB each and
  25 MiB total. You can send a file alone and ask follow-up questions in the same chat.
- **[Scheduled tasks](openspec/specs/scheduled-tasks/spec.md)** — Try “Summarize my work every
  Friday at 5 PM.” Confirm the schedule and keep the app running to receive results in chat.
  External MCP tools require approval per task. Unattended runs cannot access mail or use write tools.
- **[Knowledge](docs/personal-ontology.md)** — Use the inline AI Organizer over `DAY`-level summaries with deterministic pre-clustering and full-history fan-out, offline high-confidence confirmation, manual rule-based batch pre-organization, and persistent deferred items; all batches can be previewed and undone. The tab is hidden by default.
  Select **Show Knowledge tab** in **Settings → Advanced configuration** or set `desktop.knowledge.enabled = true`.

## Quick start

1. Download the installer or ZIP from [GitHub Releases](https://github.com/chunleik/self-analyst/releases)
   for **Windows 10/11**. Install the app or extract the ZIP and run `SelfAnalyst.exe`.
   Both include Java. There is no macOS package yet.
2. Open **Dashboard** to review activity as it accumulates. Use **Settings → Privacy** to exclude
   sensitive apps and sites. Closing the window leaves the app running. Quit from the system tray.
3. For chat and AI summaries, open **Settings → Model settings**. Enter an **API Key**, choose
   **ChatGPT sign-in** (preview) and authorize in your browser, or choose **CLI Mode** to invoke an installed local
   Codex CLI, Antigravity CLI (`agy`), or Claude Code CLI. Select a model (optional in CLI mode) and click **Save and apply**.
4. In **Chat**, try “What took the most time today?” Then ask “Turn that into a short work log.”

ChatGPT sign-in depends on account eligibility and model access. A subscription provides no API credit.
Signing in alone does not verify that the selected model can respond.
CLI mode reuses the installed CLI's own sign-in and quota, runs each invocation inside an empty sandbox directory with built-in CLI file/shell tools disabled, and never reads third-party credential files.
The optional generation test consumes service usage. See [model settings](docs/llm-settings.md).

> **Before upgrading**, quit the app and [back up your data](docs/runtime-storage.md).
> Both packages default to `%LOCALAPPDATA%\com.selfanalyst.desktop`. Migrating an older Wiki
> database to schema 6 (keeping only `HALF_DAY`/`DAY`/`WEEK`/`MONTH` active levels with a verified
> `llm-wiki.db.before-level-prune-v6.bak` backup) prevents older versions from opening it. Keep a
> compatible backup for downgrades.

## Privacy and data boundaries

Activity history stays on your computer. When you use a model, the app sends relevant inputs to
your configured service. Review the [privacy statement](PRIVACY.md) before sharing sensitive data.

| Source | What happens |
| --- | --- |
| Window activity | Content events store selected title fields only. Background capture saves no screen images, body text, control trees, OCR, or audio. |
| Watched folders | Only folders you select are monitored. The collector records file metadata without reading contents, apart from parsing `.gitignore`. |
| Chat attachments | Images you send can reach the model. On `main`, the app extracts file text locally and can send text, previews, or requested excerpts to the model. App exclusions do not redact attachments. |
| Mail | Body access requires separate permission. Sharing mail with a model requires consent. Mail may remain in chat history and is excluded from automatic long-term memory. Drafts and sending are off by default and require approval for each message. |

In **Settings → Privacy**, **Do not collect** stops new window and content events for an app.
**Hide from model only** keeps local records. Both exclude matching past and future events from new
model requests. Site rules hide matching titles and hosts while browser collection continues.
Saved rules do not erase history, rewrite summaries, or change requests already in progress.
Time totals may still include hidden activity. Private windows without a recognizable marker
can go undetected, so add sensitive sites explicitly.

ChatGPT tokens are stored separately from TOML in an owner-only file without application-level
encryption. Other processes running as the same user can read it. Mail credentials use Windows
Credential Manager. Optional [Langfuse tracing](docs/developer-observability.md) is off by default.

## Configuration

The default file is `data/config/config.toml` under the runtime directory. Explicit TOML settings
override environment variables, which override defaults. After external edits, save through the
app or restart the backend. The settings panel shows which changes require a restart.

| Configuration key | Environment variable | Default |
| --- | --- | --- |
| `llm.base-url` | `LLM_BASE_URL` | `https://api.openai.com/v1` |
| `llm.model` | `LLM_MODEL` | `gpt-4o` |
| `llm.api-key` | `OPENAI_API_KEY` | Empty |
| `llm.provider` | `LLM_PROVIDER` | `api-key` |
| `llm.cli-backend` | `LLM_CLI_BACKEND` | `codex` |
| `llm.cli-command` | `LLM_CLI_COMMAND` | Empty |
| `llm.cli-model` | `LLM_CLI_MODEL` | Empty |
| `llm.proxy` | `LLM_PROXY` | `system` |
| `events.mode` | `EVENTS_MODE` | `embedded` |
| `events.port` | — | `5700` |

Saved model settings apply to new chats and summary jobs. OpenAI-compatible Base URLs support `/v1` as well as non-`/v1` prefixes such as Google AI Studio (`https://generativelanguage.googleapis.com/v1beta/openai`). `llm.proxy` follows the OS or `HTTPS_PROXY`/`HTTP_PROXY` environment proxy by default, or accepts `direct` or `http://host:port` for API Key, ChatGPT, CLI subprocess proxy env, and Embedding remote requests (loopback targets always connect directly). ChatGPT uses its own account and model, CLI mode uses its own built-in preset, optional absolute executable override, and optional model, and Embeddings always use a separate API key configuration. To switch languages, set `app.language` to
`auto` (default), `en`, or `zh` and restart. See the [configuration reference](openspec/specs/user-configuration/spec.md).

## Development

Run these commands from the repository root with JDK 21, Maven 3.9+, and Node.js 20+.
The Windows desktop shell and accessibility sidecar also require stable Rust and Cargo.

```powershell
mvn test                         # JUnit and desktop UI tests
mvn package -DskipTests          # Build JARs
cargo test --manifest-path self-analyst-axsidecar/Cargo.toml
cargo check --manifest-path self-analyst-desktop/src-tauri/Cargo.toml
```

The [Windows release workflow](.github/workflows/windows-release.yml) builds the ZIP and NSIS
installer and generates SHA-256 checksums. See the [build scripts](scripts/README.md) for local builds.

| Module | Responsibility |
| --- | --- |
| `self-analyst-app` | Startup, agent, desktop API and UI |
| `self-analyst-events` | Embedded event service, storage and migration |
| `self-analyst-content` | Foreground windows and context titles |
| `self-analyst-file` | File metadata in selected folders |
| `self-analyst-mail` | Mail access and delivery |
| `self-analyst-wiki` | Activity summaries and indexing |
| `self-analyst-ontology` | Entities, relationships and local knowledge queries |
| `self-analyst-axsidecar` | Windows UI Automation sidecar |
| `self-analyst-desktop` | Tauri desktop shell |

## Documentation

Project guides and specifications are maintained in Simplified Chinese.

[Documentation index](docs/README.md) · [Architecture](docs/architecture.md) ·
[Testing](docs/testing.md) · [Summary quality](docs/summary-quality-evaluation.md) ·
[Website deployment](docs/website.md)

## Contributing

Bug reports, suggestions, and pull requests are welcome. Start with the [contribution guide](CONTRIBUTING.md)
and [code of conduct](CODE_OF_CONDUCT.md). [OpenSpec](openspec/specs/) defines current behavior.
Report vulnerabilities privately using the [security policy](SECURITY.md).

## License

[Apache License 2.0](LICENSE) · [NOTICE](NOTICE) · [Third-party notices](THIRD-PARTY-NOTICES.md)
