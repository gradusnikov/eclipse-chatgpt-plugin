[AssistAI documentation](README.md) / Configuration

# Configuration and access

Open **Window → Preferences → AssistAI** in the workspace you want to configure. The top-level page sets the memory store file. The child pages control how tools and models use the workspace.

| Page | What it controls | Installation |
| --- | --- | --- |
| **HTTP MCP Server** | Listener, token, tool prefix, HTTP results, confirmations, editors and long operations | Both |
| **MCP Servers** | Enabled built-in servers and tools for HTTP and chat | Both |
| **File Access** | Project ignore file name and workspace-wide exclusions | Both |
| **Models** | API endpoints, credentials, capabilities and result format per model | With chat |
| **Chat** | Selected model, code completion model and timeout | With chat |
| **Prompts** | Templates for chat and editor commands | With chat |
| **External MCP Servers** | Local processes that provide additional tools to chat | With chat |

## Network access

HTTP starts disabled on a fresh workspace. The default URL for the IDE server is `http://localhost:8080/mcp/eclipse-ide`. The **Hostname** field affects the URL Eclipse displays. The [Tomcat configuration](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/http/HttpMcpServerRegistry.java) sets the host name without setting a connector bind address. **Do not assume that entering `localhost` restricts the listening socket to loopback.** Check the listening interfaces and firewall rules before enabling HTTP.

The [authentication valve](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/http/BearerTokenAuthenticationValve.java) checks the connecting address. With a token configured, requests from other machines need `Authorization: Bearer <token>`. Loopback requests bypass this check. A local reverse proxy can therefore make remote requests appear local. Enforce authentication at that proxy if you use one.

- Eclipse generates a token on first setup. **Copy** retrieves it. **Generate** saves a replacement immediately. Apply the server settings and update clients that use the old token.
- An empty token disables bearer authentication. It stays empty after restart if you intentionally cleared it after initialization.
- The listener uses plain HTTP. Keep traffic on a trusted connection and avoid putting credentials into repository files or logs.

## Choose built-in tools

In **MCP Servers**, select a server and clear the checkboxes for tools you do not want to offer. Changes are saved immediately. Nearby changes are grouped into a background restart. Reconnect or refresh your client's tool list when the new endpoints appear.

**HTTP status** describes the external endpoint. Chat connects in memory and works with HTTP switched off. Disabling a built-in server on this page removes it from both paths.

**Tool Prefix** changes the names advertised over HTTP. For example, `ide_` turns `listProjects` into `ide_listProjects`. The endpoint URL stays the same.

## Confirmations

Some tools declare a confirmation question. Look for *confirm* in the [API reference](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md). Under **HTTP MCP Server**, choose how to handle these calls. The built-in chat uses the same policy for its built-in tools.

| Choice | Client can present the question | Client cannot present it |
| --- | --- | --- |
| Ask when supported, otherwise run (default) | Ask | Run |
| Ask when supported, otherwise refuse | Ask | Refuse |
| Never ask | Run | Run |

The default answer timeout is 120 seconds. When the client presents a question, declining, dismissing or timing out prevents the tool from running. If you require explicit approval for every marked tool, use **otherwise refuse**. Tools without a confirmation question are unaffected.

## Editors and long operations

Under **HTTP MCP Server → Editors**, choose how Eclipse displays files after an MCP edit. The default opens the edited file and brings it to the front. Clear **Bring edited files to front** to keep working in the current editor. To limit tabs, choose **Keep at most N open** and set a maximum, or choose **Only update editors that are already open**. The limit applies to editors opened by MCP. Pinned editors and editors with unsaved changes stay open.

Under **Long Operations**, enable **Show long MCP operations in the Progress view** to see and cancel work such as builds and test runs in Eclipse. The option is off by default. Changes apply to the next long tool call.

## Result formats

Set **Tool Results** for HTTP clients and **Models → Response Format** for each chat model separately. For a tool with a structured result, the two settings have different effects.

| Setting | HTTP result | Text sent to the chat model when both representations exist |
| --- | --- | --- |
| Plain | A readable text block and `structuredContent` | Readable text |
| JSON | `structuredContent` without the text block | JSON |
| Both | Text and `structuredContent`, plus an output schema in `tools/list` where defined | Readable text and JSON |

Text-only and image-only tools retain their usual content. A client that needs machine-readable data should use `structuredContent` directly. The text rendering can abbreviate large fields.

## File access

Place an ignore file at the project root. Eclipse looks for the configured filename first, then `.aiignore` and finally the legacy `.aiexclude`. A root-level `.noai` excludes the whole project from operations that consult [AiIgnoreService](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/services/AiIgnoreService.java).

A project might use this `.aiignore` file.

```gitignore
local-config/*.json
*.p12
**/generated/
!local-config/example.json
```

Workspace patterns apply before project rules. The last matching rule wins. Use `!` carefully because a project can re-include files excluded by a workspace pattern. The default workspace patterns cover `*.pem`, `*.key`, `*.env`, `.env.*`, `credentials.json` and `secrets.properties`.

These rules govern AssistAI operations that check file access. External processes, launched programs and text pasted into a conversation can access or disclose data independently.

## External servers for chat

1. Open **External MCP Servers → Add**. Choose a unique name, such as `team-docs`. Avoid `__` because the chat uses it to separate the server name from the tool name.
2. Enter the executable and arguments for a trusted stdio MCP server. Quote paths containing spaces. For example, an installed server might accept `"/opt/team tools/docs-server" --root "${workspace_loc}"`.
3. Add any required environment variables and choose **Apply** or **OK**. Eclipse starts the process in the background. Check its status on the page.

The command and environment values support `${workspace_loc}`, `${project_loc}`, `${container_loc}` and `${resource_loc}`. The last three depend on the active selection when the server starts. An unresolved variable can remain literal. See [EclipseVariableUtilities](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/tools/EclipseVariableUtilities.java).

Only chat launches these processes. Their tools never appear on the HTTP listener. Treat them as local programs with the permissions of the account running Eclipse.
