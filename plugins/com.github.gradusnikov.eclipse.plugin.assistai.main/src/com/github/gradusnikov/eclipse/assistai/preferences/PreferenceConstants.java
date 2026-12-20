package com.github.gradusnikov.eclipse.assistai.preferences;

/**
 * Constant definitions for plug-in preferences
 */
public class PreferenceConstants
{
    public static final String ASSISTAI_CHAT_MODEL = "AssistaAISelectedModel";
    public static final String ASSISTAI_DEFINED_MODELS = "AssistAIDefinedModels";
    
    // MCP Server preferences
    public static final String ASSISTAI_DEFINED_MCP_SERVERS = "AssistAIDefinedMCPServers";
    public static final String ASSISTAI_SELECTED_MCP_SERVER = "AssistAISelectedMCPServer";
    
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
    // What happens to the editor of a file an MCP tool changed: a McpEditorPolicy name.
    public static final String ASSISTAI_MCP_EDITOR_POLICY = "AssistAIMcpEditorPolicy";
    // How many editors opened by MCP tools stay open under McpEditorPolicy.KEEP_AT_MOST_N.
    public static final String ASSISTAI_MCP_EDITOR_KEEP_MAX = "AssistAIMcpEditorKeepMax";
    // Whether showing an MCP edit activates its editor.
    public static final String ASSISTAI_MCP_EDITOR_BRING_TO_FRONT = "AssistAIMcpEditorBringToFront";
    // Whether long execution MCP tools run as Eclipse jobs, shown in the Progress view.
    public static final String ASSISTAI_MCP_PROGRESS_VIEW_JOBS = "AssistAIMcpProgressViewJobs";

    // Code Completion preferences
    public static final String ASSISTAI_COMPLETION_ENABLED = "AssistAICompletionEnabled";
    public static final String ASSISTAI_COMPLETION_MODEL = "AssistAICompletionModel";
    public static final String ASSISTAI_COMPLETION_TIMEOUT_SECONDS = "AssistAICompletionTimeoutSeconds";
    public static final String ASSISTAI_COMPLETION_HOTKEY = "AssistAICompletionHotkey";
    
    // Default hotkey: Alt+/ (cross-platform friendly)
    public static final String ASSISTAI_COMPLETION_HOTKEY_DEFAULT = "Alt+/";

    // AI Ignore preferences
    public static final String ASSISTAI_IGNORE_FILENAME = "AssistAIIgnoreFilename";
    public static final String ASSISTAI_GLOBAL_EXCLUDE_PATTERNS = "AssistAIGlobalExcludePatterns";

    // Memory store preferences
    public static final String ASSISTAI_MEMORY_STORE_PROJECT = "AssistAIMemoryStoreProject";
}
