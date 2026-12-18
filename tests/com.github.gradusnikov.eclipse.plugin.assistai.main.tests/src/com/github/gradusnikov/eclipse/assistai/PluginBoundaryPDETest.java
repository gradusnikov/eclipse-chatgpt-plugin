package com.github.gradusnikov.eclipse.assistai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * The MCP server does not use the chat.
 * <p>
 * The two are to become plug-ins of their own, with the chat on top of the MCP server
 * (#179). Until then nothing else would notice a dependency in the wrong direction.
 */
public class PluginBoundaryPDETest
{
    private static final String ROOT = "com.github.gradusnikov.eclipse.assistai";

    /** Everything that belongs to the chat; "preferences" is the package itself, not those below it. */
    private static final Pattern CHAT = Pattern.compile( Pattern.quote( ROOT )
            + "\\.(chat|commands|completion|handlers|jobs|models|network|prompt|view|preferences\\.models|preferences\\.prompts|preferences(?=\\.[A-Z]))\\b[\\w.]*" );

    private static final List<String> MCP = List.of( "mcp", "preferences/mcp", "resources", "services", "tools" );

    private static Path sources()
    {
        Path relative = Path.of( "plugins/com.github.gradusnikov.eclipse.plugin.assistai.main/src", ROOT.split( "\\." ) );
        for ( Path folder = Path.of( "" ).toAbsolutePath(); folder != null; folder = folder.getParent() )
        {
            if ( Files.isDirectory( folder.resolve( relative ) ) )
            {
                return folder.resolve( relative );
            }
        }
        throw new AssertionError( "The plug-in's sources were not found above " + Path.of( "" ).toAbsolutePath() );
    }

    @Test
    public void theMcpServerDoesNotUseTheChat() throws IOException
    {
        Path sources = sources();
        List<Path> files = new ArrayList<>( List.of( sources.resolve( "Activator.java" ), sources.resolve( "PluginStartup.java" ) ) );
        for ( String folder : MCP )
        {
            try ( var walk = Files.walk( sources.resolve( folder ) ) )
            {
                files.addAll( walk.filter( file -> file.toString().endsWith( ".java" ) ).toList() );
            }
        }
        assertTrue( files.size() > 200, "only " + files.size() + " files were looked at" );

        List<String> violations = new ArrayList<>();
        for ( Path file : files )
        {
            Matcher matcher = CHAT.matcher( Files.readString( file ) );
            while ( matcher.find() )
            {
                violations.add( sources.relativize( file ) + " uses " + matcher.group() );
            }
        }
        assertEquals( List.of(), violations );
    }
}
