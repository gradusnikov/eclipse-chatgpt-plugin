package com.github.gradusnikov.eclipse.assistai.chat;

import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.ui.IStartup;

/** Moves the model API keys out of the preferences at startup, without waiting for the chat to be used. */
public class ChatStartup implements IStartup
{
    @Override
    public void earlyStartup()
    {
        Job.createSystem( "Move model API keys to secure storage", monitor -> {
            ChatPlugin.getDefault().getModelApiDescriptorRepository().migrateApiKeys();
        } ).schedule();
    }
}
