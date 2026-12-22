package com.github.gradusnikov.eclipse.assistai.chat;

import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.chat.mcp.ExternalMcpServersPresenter;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptorRepository;
import com.github.gradusnikov.eclipse.assistai.preferences.models.ModelListPreferencePresenter;
import com.github.gradusnikov.eclipse.assistai.preferences.prompts.PromptsPreferencePresenter;

/** The existing bundle ID keeps the chat preferences and history in their original locations. */
public final class ChatPlugin extends AbstractUIPlugin
{
    private static volatile ChatPlugin plugin;

    @Override
    public void start( BundleContext context ) throws Exception
    {
        super.start( context );
        plugin = this;
    }

    @Override
    public void stop( BundleContext context ) throws Exception
    {
        plugin = null;
        super.stop( context );
    }

    public static ChatPlugin getDefault()
    {
        return plugin;
    }

    /** Use the same workbench context as the servers so both see the same resource cache. */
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
