# AssistAI documentation

AssistAI lets an MCP client work with the projects in a running Eclipse workspace. It can use the Java index, editor buffers, builders, launch configurations and local history. You can connect an external agent, use the built-in chat, or use both.

| What you want to do | Where to start |
| --- | --- |
| Connect an agent or try chat | [Installation and first connection](getting-started.md) |
| Choose which tools can run, set confirmations or filter files | [Configuration and access](configuration.md) |
| Upgrade an existing workspace or diagnose a connection | [Upgrades and troubleshooting](troubleshooting.md) |
| Understand which plug-in owns a feature | [Architecture and request flow](architecture.md) |
| Build, run tests or add a tool | [Contributor guide](development.md) |
| Look up a tool, argument or response type | [Generated MCP API reference](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md) |

## Choose an installation

| Eclipse feature | Includes | What you configure |
| --- | --- | --- |
| **AssistAI MCP Server** | Built-in tools and the HTTP server | Endpoints for your external MCP client |
| **Assist AI** | The server feature plus chat, Java editor commands and completion | A model for chat and, optionally, HTTP for external agents |

The server runs inside Eclipse. It needs no model credentials of its own. Chat can call built-in tools with HTTP disabled. Servers added under **External MCP Servers** are available only to chat.

## Find the right server

Start with the servers that cover your task. Follow a server link for its full tool list and argument types. Even a server used for inspection may offer tools that change the workspace. [Disable individual tools](configuration.md#choose-built-in-tools) if you need to limit access.

| Task | Server | Example tools |
| --- | --- | --- |
| Explore Java code, build projects or run JUnit | [eclipse-ide](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-ide) | `findReferences`, `getCompilationErrors`, `runJUnitTests` |
| Edit files or refactor Java | [eclipse-coder](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-coder) | `applyTextEdits`, `refactorRenameJavaType` |
| Inspect local file history and cached resources | [eclipse-context](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-context) | `compareWithHistory`, `listCachedResources` |
| Review repository changes | [eclipse-git](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-git) | `gitStatus`, `gitDiff` |
| Inspect the target platform or test plug-ins | [eclipse-pde](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-pde) | `getActiveTarget`, `runJUnitPluginTests` |
| Launch and debug applications | [eclipse-runner](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-runner) | `listLaunchConfigurations`, `getStackTrace` |
| Inspect monitored traffic | [eclipse-tcpip-monitor](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#eclipse-tcpip-monitor) | `listMonitors`, `searchMessages` |
| Save and retrieve workspace notes | [memory](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#memory) | `remember`, `recall` |
| Check times across zones | [time](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#time) | `currentTime`, `convertTimeZone` |
| Search the web or read a page | [duck-duck-search](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#duck-duck-search), [webpage-reader](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#webpage-reader) | `webSearch`, `readWebPage` |

## Try a read-only request

After [connecting to `eclipse-ide`](getting-started.md#connect-an-external-agent), ask your client to do the following.

> List the open Java projects in this workspace. Pick one and show its source folders. Use only listProjects and getProjectProperties. Leave the workspace unchanged.

Compare the project names with Project Explorer. If the result describes another workspace, check which Eclipse instance owns the configured port before requesting edits.
