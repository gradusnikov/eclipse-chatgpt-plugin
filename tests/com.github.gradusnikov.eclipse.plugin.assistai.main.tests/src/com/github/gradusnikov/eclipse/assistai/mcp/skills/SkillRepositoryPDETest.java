package com.github.gradusnikov.eclipse.assistai.mcp.skills;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

/**
 * The skills shipped inside the plug-in and the rules every skill is held to.
 */
public class SkillRepositoryPDETest
{
    private static byte[] utf8( String text )
    {
        return text.getBytes( StandardCharsets.UTF_8 );
    }

    @Test
    public void eachServerPublishesItsShippedSkills()
    {
        assertEquals( Set.of( "eclipse-edit" ), names( SkillRepository.forServer( "eclipse-coder", "" ) ) );
        assertEquals( Set.of( "eclipse-analyze", "eclipse-test" ), names( SkillRepository.forServer( "eclipse-ide", "" ) ) );
        assertEquals( Set.of( "eclipse-debug", "eclipse-run" ), names( SkillRepository.forServer( "eclipse-runner", "" ) ) );
        assertTrue( SkillRepository.forServer( "time", "" ).isEmpty() );
        assertTrue( SkillRepository.forServer( "no-such-server", "" ).isEmpty() );
    }

    @Test
    public void shippedSkillsAreWellFormedAndTheirDigestsMatchTheServedBytes()
    {
        for ( String server : List.of( "eclipse-coder", "eclipse-ide", "eclipse-runner" ) )
        {
            for ( var skill : SkillRepository.forServer( server, "" ).skills() )
            {
                assertEquals( "skill://" + skill.name() + "/SKILL.md", skill.uri() );
                assertFalse( skill.description().isBlank() );
                assertEquals( skill.name(), skill.frontmatter().get( "name" ) );
                assertFalse( skill.frontmatter().containsKey( "allowed-tools" ),
                        "shipped skills must not hard-code client-specific tool names: " + skill.name() );
                String text = skill.skillFile().text();
                assertFalse( text.contains( "mcp__" ), skill.name() + " still names tools with a client prefix" );
                for ( var file : skill.files() )
                {
                    assertEquals( SkillRepository.digest( file.bytes() ), file.digest() );
                    assertTrue( file.digest().matches( "sha256:[0-9a-f]{64}" ), file.digest() );
                    assertEquals( file.bytes().length, file.size() );
                }
                assertEquals( "text/markdown", skill.skillFile().mimeType() );
            }
        }
    }

    @Test
    public void theConfiguredToolPrefixIsAnnouncedAndCountedInTheDigest()
    {
        var plain = SkillRepository.forServer( "eclipse-coder", "" ).skills().get( 0 ).skillFile();
        var prefixed = SkillRepository.forServer( "eclipse-coder", "tor_" ).skills().get( 0 ).skillFile();

        assertTrue( prefixed.text().contains( "`tor_getCompilationErrors`" ), prefixed.text() );
        assertTrue( prefixed.text().startsWith( "---\n" ) );
        assertFalse( plain.text().contains( "tor_" ) );
        assertFalse( plain.digest().equals( prefixed.digest() ) );
        assertEquals( SkillRepository.digest( prefixed.bytes() ), prefixed.digest() );
    }

    @Test
    public void supportingFilesAreServedAndLookedUpByUri()
    {
        var repository = SkillRepository.of( Map.of( "demo", Map.of(
                "SKILL.md", utf8( "---\nname: demo\ndescription: A demo.\nextra: kept\n---\n# Demo\n" ),
                "scripts/run.sh", utf8( "echo hi\n" ) ) ), "" );

        var skill = repository.findSkill( "skill://demo/SKILL.md" ).orElseThrow();
        assertEquals( "kept", skill.frontmatter().get( "extra" ) );
        assertEquals( List.of( "SKILL.md", "scripts/run.sh" ), skill.files().stream().map( SkillRepository.SkillFile::path ).toList() );
        assertEquals( "echo hi\n", repository.findFile( "skill://demo/scripts/run.sh" ).orElseThrow().text() );
        assertTrue( repository.findSkill( "skill://demo/scripts/run.sh" ).isEmpty(), "a supporting file is not a skill" );
        assertTrue( repository.findFile( "skill://other/SKILL.md" ).isEmpty() );
        assertTrue( repository.findFile( null ).isEmpty() );
    }

    @Test
    public void malformedSkillsAreRejected()
    {
        assertThrows( IllegalArgumentException.class, () -> SkillRepository.of( Map.of( "a", Map.of( "README.md", utf8( "x" ) ) ), "" ),
                "no SKILL.md" );
        assertThrows( IllegalArgumentException.class, () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "# no frontmatter" ) ) ), "" ) );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\nname: a\ndescription: d\n" ) ) ), "" ), "unterminated" );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\ndescription: d\n---\n" ) ) ), "" ), "no name" );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\nname: a\n---\n" ) ) ), "" ), "no description" );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\nname: b\ndescription: d\n---\n" ) ) ), "" ),
                "name differs from directory" );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\n- a list\n---\n" ) ) ), "" ), "not a mapping" );
        assertThrows( IllegalArgumentException.class,
                () -> SkillRepository.of( Map.of( "a", Map.of( "SKILL.md", utf8( "---\nname: [unclosed\n---\n" ) ) ), "" ), "bad YAML" );
    }

    private static Set<String> names( SkillRepository repository )
    {
        return repository.skills().stream().map( SkillRepository.Skill::name ).collect( Collectors.toCollection( TreeSet::new ) );
    }
}
