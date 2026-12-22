package com.github.gradusnikov.eclipse.assistai.preferences.mcp;

/**
 * The preferences of the MCP server and of the tools it offers.
 */
public class McpPreferenceConstants
{
    // MCP Server preferences
    public static final String ASSISTAI_DEFINED_MCP_SERVERS = "AssistAIDefinedMCPServers";
    
    // MCP Http
    public static final String ASSISTAI_MCP_HTTP_HOSTNAME = "AssistAIMcpHttpHostname";
    public static final String ASSISTAI_MCP_HTTP_PORT = "AssistAIMcpHttpPort";
    public static final String ASSISTAI_MCP_HTTP_AUTH_TOKEN = "AssistAIMcpHttpToken";
    // Marks that the auth token has been auto-generated once. Without this, an
    // intentionally cleared (empty) token would be regenerated on every startup.
    public static final String ASSISTAI_MCP_HTTP_AUTH_TOKEN_INITIALIZED = "AssistAIMcpHttpTokenInitialized";
    public static final String ASSISTAI_MCP_HTTP_ENABLED = "AssistAIMcpHttpEnabled";
    public static final String ASSISTAI_MCP_HTTP_TOOL_PREFIX = "AssistAIMcpHttpToolPrefix";
    // How tools declaring @Tool(confirm=...) are confirmed: a ConfirmationPolicy name.
    public static final String ASSISTAI_MCP_CONFIRMATION_POLICY = "AssistAIMcpConfirmationPolicy";
    // Seconds to wait for the user to answer a confirmation before refusing the call.
    public static final String ASSISTAI_MCP_CONFIRMATION_TIMEOUT_SECONDS = "AssistAIMcpConfirmationTimeoutSeconds";
    // How the HTTP servers represent tool results: a ToolResponseFormat name.
    public static final String ASSISTAI_MCP_RESPONSE_FORMAT = "AssistAIMcpResponseFormat";
    // Marks that the format was taken over once from the chat model, which used to decide it.
    public static final String ASSISTAI_MCP_RESPONSE_FORMAT_INITIALIZED = "AssistAIMcpResponseFormatInitialized";

    public static final String ASSISTAI_MCP_EDITOR_POLICY = "AssistAIMcpEditorPolicy";
    public static final String ASSISTAI_MCP_EDITOR_KEEP_MAX = "AssistAIMcpEditorKeepMax";
    public static final String ASSISTAI_MCP_EDITOR_BRING_TO_FRONT = "AssistAIMcpEditorBringToFront";
    public static final String ASSISTAI_MCP_PROGRESS_VIEW_JOBS = "AssistAIMcpProgressViewJobs";

    // AI Ignore preferences
    public static final String ASSISTAI_IGNORE_FILENAME = "AssistAIIgnoreFilename";
    public static final String ASSISTAI_GLOBAL_EXCLUDE_PATTERNS = "AssistAIGlobalExcludePatterns";

    // Memory store preferences
    public static final String ASSISTAI_MEMORY_STORE_PROJECT = "AssistAIMemoryStoreProject";
}
