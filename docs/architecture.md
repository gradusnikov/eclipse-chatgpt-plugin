[AssistAI documentation](README.md) / Architecture

# Architecture and request flow

AssistAI runs in the Eclipse workbench. The [chat bundle](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/META-INF/MANIFEST.MF) requires the [MCP bundle](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/META-INF/MANIFEST.MF). The server can run on its own in Eclipse. It uses Eclipse APIs directly for operations such as reading unsaved editor buffers, resolving Java types and launching tests.

```mermaid
flowchart LR
    Client[External MCP client] -->|HTTP| HTTP
    subgraph Server [MCP bundle]
        HTTP[HTTP registry] --> Tools[Built-in tools]
        Tools --> Services[Workspace services]
    end
    subgraph Chat [Chat bundle]
        View[Chat view] --> Jobs[Conversation jobs]
        Jobs <--> Model[Model client]
        Jobs --> Registry[Chat MCP registry]
    end
    Registry -->|In memory| Tools
    Registry -->|stdio| Process[External MCP process]
    Services --> Eclipse[Workspace and workbench]
```

## Bundle ownership

| Responsibility | Server `.mcp` | Chat `.main` |
| --- | --- | --- |
| Entry points | [Activator](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/Activator.java) and [PluginStartup](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/PluginStartup.java) | [ChatPlugin](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/chat/ChatPlugin.java) |
| Eclipse contributions | [Server plugin.xml](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/plugin.xml) registers startup, shared preferences and the selected JUnit plug-in test launch type | [Chat plugin.xml](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/plugin.xml) and [fragment.e4xmi](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/fragment.e4xmi) register chat preferences, views and editor integration |
| Packaged resources | [Server build](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/build.properties) includes Tomcat and tool skills | [Chat build](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/build.properties) includes the application model, prompts, scripts, styles, icons and fonts |
| Persistent data | Server descriptors, HTTP settings, file rules and the memory path | Models, prompts, chat preferences and [conversation history](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/chat/ChatHistoryRepository.java) |

The [full feature](../features/com.github.gradusnikov.eclipse.feature.assistai/feature.xml) includes the [server feature](../features/com.github.gradusnikov.eclipse.feature.assistai.mcp/feature.xml). Both are published in the [p2 repository](../releng/com.github.gradusnikov.eclipse.assistai.repository/category.xml). Test fragments and support code stay outside the features.

## From an HTTP request to a tool

1. On activation the server [imports legacy preferences](troubleshooting.md#where-settings-live). Early startup waits for an active workbench window before creating [HttpMcpServerRegistry](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/http/HttpMcpServerRegistry.java). With HTTP enabled, the registry creates endpoints for enabled built-ins.
2. The authentication valve applies the [token policy](configuration.md#network-access). [DualProtocolServlet](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/http/DualProtocolServlet.java) routes `/mcp/<server>` by session headers, protocol version and request metadata. The separate `/mcp2/<server>` route is for clients using the per-request protocol.
3. [McpServerFactory](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/McpServerFactory.java) handles session-based requests. [ModernMcpServerFactory](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/modern/ModernMcpServerFactory.java) handles per-request metadata. Both expose annotated Java methods as tools. [ToolExecutor](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/ToolExecutor.java) maps the arguments and invokes the method.
4. A slow call can outlive the initial response. The session-based path tracks [operations](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/operations/OperationRegistry.java). If the response contains an operation ID, use `getOperationStatus` to retrieve the result or `cancelOperation` to request cancellation. The modern path also supports [tasks](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/modern/TaskStore.java).

## From chat to a tool

[SendConversationJob](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/jobs/SendConversationJob.java) sends the conversation to the selected model. Tools use qualified names such as `eclipse-ide__listProjects` so the chat can route a function call to one server. [ExecuteFunctionCallJob](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/jobs/ExecuteFunctionCallJob.java) dispatches the call and [ToolResultTextFormatter](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/jobs/ToolResultTextFormatter.java) prepares the result for the model.

The [chat registry](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/chat/mcp/InMemoryMcpClientRetistry.java) creates [in-memory client and server pairs](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src/com/github/gradusnikov/eclipse/assistai/chat/mcp/InMemoryClientServerFactory.java) for built-ins. It starts user-defined processes separately over stdio. HTTP authentication and the HTTP tool prefix belong to the network path.

## Shared state and restarts

Each plug-in has its own preference store. [McpServerRepository](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/McpServerRepository.java) stores both kinds of server descriptor together in the server store. It merges built-ins by ID so an older workspace also sees newly added servers. Resetting built-ins preserves external entries.

Chat delegates object creation to the server's workbench context so both paths can share services such as [ResourceCache](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/resources/ResourceCache.java). Keep each Java package in one bundle and use public types in exported packages across the boundary.

Each registry has its own [McpServerRestarter](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/McpServerRestarter.java). It groups changes for one second and serializes restarts within that registry. HTTP and chat restarts can overlap. Chat listens for changes to the stored server list, replaces its connections and lets calls already using an old connection finish. It detaches the preference listener on disposal.

When adding a status listener, assume callbacks can arrive from a worker thread. Schedule widget updates on the SWT display, check disposal inside the callback and detach the listener when the page closes.
