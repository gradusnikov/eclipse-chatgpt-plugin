[AssistAI documentation](README.md) / Development

# Contributor guide

## Build the update site

Run from the repository root. The [parent POM](../pom.xml) builds the target platform, plug-ins, tests, features and p2 repository together. A partial reactor can fail to resolve the target on a new machine.

Use the Maven wrapper, which pins Maven 3.9.16. Install a JDK 21 and register it in `~/.m2/toolchains.xml`. Tycho looks up the execution environment by its `JavaSE-21` ID. Set `jdkHome` to the JDK directory containing `bin/javac`. If the file exists, add the `toolchain` element alongside your other entries.

```xml
<toolchains>
  <toolchain>
    <type>jdk</type>
    <provides>
      <id>JavaSE-21</id>
      <version>21</version>
    </provides>
    <configuration>
      <jdkHome>/absolute/path/to/jdk-21</jdkHome>
    </configuration>
  </toolchain>
</toolchains>
```

On Linux the plug-in tests need a display. Use a graphical session or start Xvfb as in the [build workflow](../.github/workflows/static.yml). The first build downloads the target platform and Maven dependencies.

```bash
./mvnw --batch-mode --no-transfer-progress clean verify
```

For a separate toolchain file, pass `-t /path/to/toolchains.xml` after `./mvnw`. On Windows use `mvnw.cmd`.

Look in `releng/com.github.gradusnikov.eclipse.assistai.repository/target/` for the repository ZIP and the unpacked `repository/` directory. [Install the ZIP](getting-started.md#install-from-an-update-site) to check what users receive.

## Run from Eclipse

1. Use Eclipse with JDT and PDE. Import **Existing Projects into Workspace** from this checkout, searching nested projects. Include both projects under `plugins/`, both under `features/` and all three under `tests/`.
2. Open the [target definition](../releng/com.github.gradusnikov.eclipse.assistai.target/com.github.gradusnikov.eclipse.assistai.target) in the Target Editor. Let it resolve and choose **Set as Active Target Platform**.
3. Create an **Eclipse Application** launch with a separate runtime workspace. Select the workspace plug-ins to exercise, add required target plug-ins and validate the selection. Keep the test fragments out of interactive launches.
4. For a server-only launch include `com.github.gradusnikov.eclipse.plugin.assistai.mcp` and exclude `com.github.gradusnikov.eclipse.plugin.assistai.main`. For chat, include both. Check the [preference pages](configuration.md) and run a [read-only call](getting-started.md#verify-with-a-read-only-call).

## Select tests

Use plain JUnit for isolated Java logic. Name tests requiring the workbench, OSGi, JDT or workspace services `*PDETest.java`. Run these as **JUnit Plug-in Tests** with the UI harness enabled and **Run in UI thread** cleared. The Tycho plug-in test configurations select `*PDETest.java`.

| Test project | What belongs there |
| --- | --- |
| [MCP fragment](../tests/com.github.gradusnikov.eclipse.plugin.assistai.mcp.tests/pom.xml) | Built-in tools, services, protocol handling and [server-only startup](../tests/com.github.gradusnikov.eclipse.plugin.assistai.mcp.tests/src/com/github/gradusnikov/eclipse/assistai/mcp/McpBundlePDETest.java) |
| [Chat fragment](../tests/com.github.gradusnikov.eclipse.plugin.assistai.main.tests/pom.xml) | Model clients, UI, [bundle visibility](../tests/com.github.gradusnikov.eclipse.plugin.assistai.main.tests/src/com/github/gradusnikov/eclipse/assistai/chat/PluginBoundaryPDETest.java) and [chat connections](../tests/com.github.gradusnikov.eclipse.plugin.assistai.main.tests/src/com/github/gradusnikov/eclipse/assistai/chat/mcp/ChatMcpWiringPDETest.java) |
| [Test support](../tests/com.github.gradusnikov.eclipse.plugin.assistai.testsupport) | Fixtures shared by both fragments |

For a quick check of bundle wiring and preference migration, run the following from the root.

```bash
./mvnw verify -Dtest=McpBundlePDETest,LegacyPreferencesPDETest,PluginBoundaryPDETest,ChatMcpWiringPDETest,ResponseFormatMigrationPDETest
```

When targeting a class in only one fragment, add `-DfailIfNoTests=false` and verify the intended class appears in the output. Use `./mvnw verify -Ptestng` to include the optional TestNG launch integration. For failures, inspect the affected fragment's `target/surefire-reports/` and `target/test-workspace/.metadata/.log`.

## Add a built-in tool

Start with [TimeMcpServer](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/servers/TimeMcpServer.java) for a small example. Place a public method on the appropriate server. For example, a read-only time zone tool could use the following method.

```java
@Tool(name = "normalizeZone", description = "Return the normalized Java time zone ID.")
public String normalizeZone(
        @ToolParam(name = "zone", description = "A zone ID such as Europe/Warsaw.") String zone)
{
    return java.time.ZoneId.of(zone).normalized().getId();
}
```

- [ToolParam](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/annotations/ToolParam.java) arguments are required by default. Keep the Java parameter as `String` even when the advertised schema type is `integer` or `boolean`. Handle absent optional values explicitly.
- For structured results, set [Tool](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/annotations/Tool.java) `outputType` to the payload class and return [StructuredToolResult.of(data, text)](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/StructuredToolResult.java). Derive both representations from the same result.
- Use `confirm` for an action requiring a confirmation question and `longExecution = true` for work that may outlive a call. See [request flow](architecture.md#from-an-http-request-to-a-tool).
- For a new server, annotate the class with `@Creatable` and `@McpServer` and register it in [McpServerBuiltins](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/src/com/github/gradusnikov/eclipse/assistai/mcp/McpServerBuiltins.java). Keep server code independent of chat classes and resources.

Test valid and invalid arguments, then regenerate the [API reference](../plugins/com.github.gradusnikov.eclipse.plugin.assistai.mcp/docs/mcp-api.md) with [the generator](.bash tools/generate-mcp-api.sh). Review the generated diff. The regular `McpApiDocPDETest` checks that the reference matches the annotations.

```bash
bash tools/generate-mcp-api.sh
```

## Before changing bundle ownership

Check the manifests, `plugin.xml`, `fragment.e4xmi` contribution URIs, dependency injection and `build.properties` resource lists. Run both launch configurations. Test an upgrade on a copy of an older workspace with a saved token, non-default model format and an open chat view. Follow the [upgrade checks](troubleshooting.md#upgrade-an-existing-workspace) and restart twice to catch repeated imports.
