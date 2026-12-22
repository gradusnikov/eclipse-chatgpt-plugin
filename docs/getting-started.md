[AssistAI documentation](README.md) / Getting started

# Installation and first connection

Use an Eclipse IDE with Java 21 support and the Java, Git, Maven and plug-in development components required by the [server manifest](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/META-INF/MANIFEST.MF). Open the workspace you intend to use. Each running Eclipse instance serves its own workspace.

## Install from an update site

1. Open **Help → Install New Software… → Add…**.
2. For a [local build](development.md#build-the-update-site), choose **Archive…** and select the repository ZIP from `releng/com.github.gradusnikov.eclipse.assistai.repository/target/`. Alternatively, enter the [published update site](https://gradusnikov.github.io/eclipse-chatgpt-plugin/) as the location. The published site reflects the deployed release and may predate the split.
3. Choose **AssistAI MCP Server** to connect external clients, or **Assist AI** to include the built-in chat. The latter already includes the server.
4. Review the installation details and restart Eclipse when prompted. Open **Window → Preferences → AssistAI**. Both installations provide **HTTP MCP Server**, **MCP Servers** and **File Access**.

If you only want the built-in chat, [configure a model](#use-the-built-in-chat) and leave HTTP disabled.

## Connect an external agent

1. In **AssistAI → MCP Servers**, make sure `eclipse-ide` and its `listProjects` tool are enabled. Turn off servers and tools you do not plan to use.
2. In **AssistAI → HTTP MCP Server**, check **Enable HTTP MCP Server**. Fresh workspaces default to `localhost` and port `8080`. Select an unused port if you run multiple workspaces.
3. Review [network access and confirmations](configuration.md#network-access) before enabling the listener. Copy the existing token. **Generate** replaces it.
4. Choose **Apply**. Wait for **HTTP Server is running** and copy the URL for `eclipse-ide` from **Enabled Endpoints**.
5. In your MCP client, add a Streamable HTTP server with that URL. Send the header `Authorization: Bearer <token>` with your token in place of `<token>`. Keep the token out of shared configuration and version control.

For clients that accept an `mcpServers` JSON object, a configuration can look like this. Replace the placeholder locally and use the exact URL from Eclipse.

```json
{
  "mcpServers": {
    "eclipse-ide": {
      "type": "http",
      "url": "http://localhost:8080/mcp/eclipse-ide",
      "headers": {
        "Authorization": "Bearer YOUR_TOKEN"
      }
    }
  }
}
```

Each built-in server has its own URL. Add `/mcp/eclipse-coder` if you also need editing, or `/mcp/eclipse-git` for repository operations. Use [the server index](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md#servers) to find the other names.

### Verify with a read-only call

Open the client's tool list and find `listProjects`. Call it with an empty argument object (`{}`). The result should identify projects in the open Eclipse workspace. Use the returned `projectName` in subsequent requests.

For example, the following arguments to `readProjectResource` read the first ten lines of the server's plug-in descriptor when the AssistAI projects are imported. For another project, substitute its name and a project-relative path.

```json
{
  "projectName": "com.github.gradusnikov.eclipse.plugin.assistai.mcp",
  "resourcePath": "plugin.xml",
  "startLine": 1,
  "endLine": 10
}
```

You should see the opening `<plugin>` element and a preference-page contribution. A successful read confirms that the client can reach Eclipse, discover tools and resolve resources. See [connection diagnostics](troubleshooting.md#connection-problems) if any step fails.

## Use the built-in chat

1. Open **AssistAI → Models**. Select an existing entry or click **Add**. Set the provider URL, API key if required, and model name. **Query available models** can populate the name list for supported endpoints.
2. Enable **With Function Calls** for a model that supports tools. Enable **With Vision** only when the model accepts images. Apply the changes.
3. Under **AssistAI → Chat**, choose the **Selected Model**. You can choose a separate completion model or keep **Use Chat Model**.
4. Open **Window → Show View → Other…** and search for **AI Chat**. Ask the model to list the open projects. Check the result against Project Explorer.
5. To try the editor integration, select code in a Java editor and choose **Assist AI → Discuss** from the context menu. **Alt+/** requests code completion when enabled.

The chat can also [launch external MCP servers](configuration.md#external-servers-for-chat) over standard input and output. Those processes are private to the chat.
