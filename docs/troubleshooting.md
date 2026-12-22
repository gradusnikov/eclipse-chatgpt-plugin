[AssistAI documentation](README.md) / Troubleshooting

# Upgrades and troubleshooting

## Upgrade an existing workspace

Back up the workspace and any custom memory file before upgrading. Install **Assist AI** to keep both chat and the server. Open the same workspace after restarting Eclipse. A new workspace starts with its own preferences.

On the first start of the MCP bundle, [LegacyPreferences](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/preferences/mcp/LegacyPreferences.java) reads the old workspace preferences. This also works when only the server is installed. The import runs before the server creates an authentication token.

| Data | Where to find it after the update |
| --- | --- |
| Host, port, HTTP enablement, token, prefix, confirmations, editor settings and Progress view option | **AssistAI → HTTP MCP Server** |
| Built-in server and tool selections | **AssistAI → MCP Servers** |
| Extra process definitions | **AssistAI → External MCP Servers** when chat is installed |
| File exclusions and memory path | **AssistAI → File Access** and the top-level **AssistAI** page |
| Model definitions, selected model and prompts | **AssistAI → Models**, **Chat** and **Prompts** |
| Chat history | The original chat plug-in state directory, under `history/` |
| Memory contents | The configured file, by default `.assistai/memory.json` under the workspace root |

**Check the HTTP result format once.** An existing HTTP choice takes precedence. For workspaces that only stored a model choice, the importer reads the selected model's `toolResponseFormat`. If the stored selection no longer exists, it uses the first saved model. Missing or unreadable format information falls back to **Plain**. Changing the chat model later leaves the HTTP setting alone.

For a quick check, compare the endpoint and tool selections with the old configuration. Use the existing client credentials and [call `listProjects`](getting-started.md#verify-with-a-read-only-call) before generating any new token. With chat installed, open a previous conversation and check the selected model.

### Where settings live

The workspace preference node `com.github.gradusnikov.eclipse.plugin.assistai.main` still holds chat settings. The server copies its persisted settings to `com.github.gradusnikov.eclipse.plugin.assistai.mcp`, keeping values already present there. Both built-in and external server descriptions live in that node.

The marker `AssistAIImportedServerSettings` records the import. The old values remain in place. The two nodes do not synchronize afterwards, so returning to an older version can expose older settings. Treat preference exports as sensitive because they may contain tokens, model credentials and process environment variables.

## Connection problems

Start with the exact URL shown in **HTTP MCP Server → Enabled Endpoints**. Test from the same machine as the client. A successful local request cannot confirm remote authentication because loopback requests bypass token checks.

| Symptom | What to check |
| --- | --- |
| Connection refused or server fails to start | Confirm that Eclipse has an open workbench window and HTTP is enabled. Check **Error Log** for a port conflict. Give each running workspace its own port. |
| HTTP 401 | Copy the current token and check the `Authorization: Bearer <token>` header. Check whether a proxy forwards it. |
| HTTP 400 during setup | Use `/mcp/<server>`. Reconnect with a fresh session. Mixing a session ID with per-request protocol metadata causes a routing error. |
| Endpoint or tool missing | Check the server and tool boxes under **MCP Servers**. Wait for the restart, refresh the tool list and check **Tool Prefix**. Each endpoint advertises its own tools. |
| A tool was refused without a prompt | Check the confirmation policy and whether the client supports elicitation. A client without that capability cannot display the question. |
| Result looks empty | Inspect `structuredContent`. Choose **Plain** or **Both** if the client displays only text. |
| A project or file is missing | Check the active workspace, project name, project-relative path, `.noai`, project ignore rules and workspace exclusions. |

## Chat problems

- **No Chat page or AI Chat view**. Check **Help → About Eclipse IDE → Installation Details** for the full **Assist AI** feature.
- **No built-in tools**. Check **With Function Calls** for the selected model and the built-in tool selections. Chat connects in memory. It does not need an HTTP token.
- **External process fails to start**. Check the executable path, quoting, environment and current selection used for [variable expansion](configuration.md#external-servers-for-chat). Use a unique server name. An enabled built-in takes priority over an external server with the same name.

When reporting an issue, include the installed feature, Eclipse and Java versions, the failing endpoint or tool, and the relevant **Error Log** entry. Remove credentials, private file contents and model prompts before sharing logs.
