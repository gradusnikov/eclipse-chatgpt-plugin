package com.github.gradusnikov.eclipse.assistai.mcp.results;

import java.util.List;

/**
 * The outcome of deleting a saved launch configuration.
 *
 * @param deleted whether the configuration existed and is gone now
 */
public record LaunchConfigurationDeletedResponse(
    String configurationName,
    boolean deleted,
    List<Diagnostic> diagnostics,
    String summaryText
)
{
    public static LaunchConfigurationDeletedResponse success( String configurationName )
    {
        return new LaunchConfigurationDeletedResponse( configurationName, true, List.of(),
                "Deleted launch configuration '" + configurationName + "'." );
    }

    public static LaunchConfigurationDeletedResponse failure( String configurationName, Diagnostic diagnostic )
    {
        return new LaunchConfigurationDeletedResponse( configurationName, false, List.of( diagnostic ),
                diagnostic.message() );
    }
}
