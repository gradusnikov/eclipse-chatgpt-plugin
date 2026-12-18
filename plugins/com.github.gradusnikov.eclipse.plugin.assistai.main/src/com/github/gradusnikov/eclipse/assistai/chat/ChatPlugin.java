package com.github.gradusnikov.eclipse.assistai.chat;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.preference.IPreferenceStore;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.chat.mcp.ExternalMcpServersPresenter;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.models.ModelListPreferencePresenter;
import com.github.gradusnikov.eclipse.assistai.preferences.prompts.PromptsPreferencePresenter;

/**
 * What the chat needs from its plug-in.
 * <p>
 * The chat and the MCP server still share one plug-in and its {@link Activator}. Keeping the
 * chat's part here means that only this class changes when the chat gets its own (#179).
 */
public final class ChatPlugin
{
    private static final ChatPlugin INSTANCE = new ChatPlugin();

    private ChatPlugin()
    {
    }

    public static ChatPlugin getDefault()
    {
        return INSTANCE;
    }

    public IPreferenceStore getPreferenceStore()
    {
        return Activator.getDefault().getPreferenceStore();
    }

    public ILog getLog()
    {
        return Activator.getDefault().getLog();
    }

    public IPath getStateLocation()
    {
        return Activator.getDefault().getStateLocation();
    }

    public <T> T make( Class<T> type )
    {
        return Activator.getDefault().make( type );
    }

    public PromptsPreferencePresenter getPromptsPreferencePresenter()
    {
        return make( PromptsPreferencePresenter.class );
    }

    public ModelListPreferencePresenter getModelsPreferencePresenter()
    {
        return make( ModelListPreferencePresenter.class );
    }

    public ExternalMcpServersPresenter getExternalMcpServersPresenter()
    {
        return make( ExternalMcpServersPresenter.class );
    }

    public ModelApiDescriptorRepository getModelApiDescriptorRepository()
    {
        return make( ModelApiDescriptorRepository.class );
    }
}
