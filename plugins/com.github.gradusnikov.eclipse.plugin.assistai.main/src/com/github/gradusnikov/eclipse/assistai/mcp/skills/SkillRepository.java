package com.github.gradusnikov.eclipse.assistai.mcp.skills;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * The Agent Skills one MCP server publishes, read from the plug-in bundle.
 * <p>
 * Skills ship inside the plug-in under {@code skills/<server>/<skill>/}, so a server
 * publishes exactly the skills filed under its name - and a server that is disabled is
 * never built, so it publishes none. Each skill directory holds a {@code SKILL.md} whose
 * YAML frontmatter names the skill (the name must equal the directory) and describes it,
 * plus any supporting files. Every file is served at
 * {@code skill://<skill>/<path>} with a {@code sha256:} digest and a size computed over
 * the exact bytes served.
 * <p>
 * When the servers' tool names carry a configured prefix, the {@code SKILL.md} served
 * says so right after its frontmatter, since the skills name tools without it.
 */
public final class SkillRepository
{
    /** The URI scheme skills are served under. */
    public static final String SCHEME = "skill://";

    /** The file every skill directory must contain. */
    public static final String SKILL_FILE = "SKILL.md";

    /** Where skills live inside the bundle. */
    static final String BUNDLE_ROOT = "skills";

    /**
     * One file of a skill.
     *
     * @param uri      its {@code skill://} URI
     * @param path     its path inside the skill directory
     * @param mimeType its media type
     * @param bytes    the bytes served
     * @param digest   {@code sha256:<64 lowercase hex>} of {@code bytes}
     */
    public record SkillFile( String uri, String path, String mimeType, byte[] bytes, String digest )
    {
        /**
         * @return the number of bytes served
         */
        public long size()
        {
            return bytes.length;
        }

        /**
         * @return the content as text
         */
        public String text()
        {
            return new String( bytes, StandardCharsets.UTF_8 );
        }
    }

    /**
     * A skill and its files.
     *
     * @param name        the skill's name, equal to its directory
     * @param description what the skill is for
     * @param frontmatter every frontmatter field, verbatim
     * @param files       its files, {@code SKILL.md} first
     */
    public record Skill( String name, String description, Map<String, Object> frontmatter, List<SkillFile> files )
    {
        /**
         * @return the URI of the skill's {@code SKILL.md}
         */
        public String uri()
        {
            return SCHEME + name + "/" + SKILL_FILE;
        }

        /**
         * @return the skill's {@code SKILL.md}
         */
        public SkillFile skillFile()
        {
            return files.get( 0 );
        }
    }

    private final List<Skill>            skills;
    private final Map<String, SkillFile> filesByUri;
    private final Map<String, Skill>     skillsByUri;

    private SkillRepository( List<Skill> skills )
    {
        this.skills = List.copyOf( skills );
        Map<String, SkillFile> files = new LinkedHashMap<>();
        Map<String, Skill> byUri = new LinkedHashMap<>();
        for ( Skill skill : skills )
        {
            byUri.put( skill.uri(), skill );
            skill.files().forEach( file -> files.put( file.uri(), file ) );
        }
        this.filesByUri = Collections.unmodifiableMap( files );
        this.skillsByUri = Collections.unmodifiableMap( byUri );
    }

    /**
     * Loads the skills a server publishes from this plug-in's bundle.
     *
     * @param serverName the server's name
     * @param toolPrefix the prefix tool names carry, or blank for none
     * @return the server's skills; empty outside OSGi or when it ships none
     */
    public static SkillRepository forServer( String serverName, String toolPrefix )
    {
        Bundle bundle = FrameworkUtil.getBundle( SkillRepository.class );
        if ( bundle == null || serverName == null || serverName.isBlank() )
        {
            return of( Map.of(), toolPrefix );
        }
        String root = BUNDLE_ROOT + "/" + serverName + "/";
        Enumeration<URL> entries = bundle.findEntries( root, "*", true );
        Map<String, Map<String, byte[]>> sources = new TreeMap<>();
        while ( entries != null && entries.hasMoreElements() )
        {
            URL entry = entries.nextElement();
            String path = entry.getPath();
            int at = path.indexOf( root );
            if ( at < 0 || path.endsWith( "/" ) )
            {
                continue; // a directory
            }
            String relative = path.substring( at + root.length() );
            int slash = relative.indexOf( '/' );
            if ( slash <= 0 )
            {
                continue; // a file directly under the server directory belongs to no skill
            }
            try ( InputStream in = entry.openStream() )
            {
                sources.computeIfAbsent( relative.substring( 0, slash ), k -> new TreeMap<>() )
                       .put( relative.substring( slash + 1 ), in.readAllBytes() );
            }
            catch ( IOException e )
            {
                throw new IllegalStateException( "Cannot read skill file " + path, e );
            }
        }
        return of( sources, toolPrefix );
    }

    /**
     * Builds a repository from file contents, validating every skill.
     *
     * @param sources    skill directory name, to path inside it, to bytes
     * @param toolPrefix the prefix tool names carry, or blank for none
     * @return the repository
     * @throws IllegalArgumentException if a skill is malformed
     */
    public static SkillRepository of( Map<String, Map<String, byte[]>> sources, String toolPrefix )
    {
        List<Skill> skills = new ArrayList<>();
        new TreeMap<>( sources ).forEach( ( directory, files ) -> skills.add( toSkill( directory, files, toolPrefix ) ) );
        return new SkillRepository( skills );
    }

    private static Skill toSkill( String directory, Map<String, byte[]> files, String toolPrefix )
    {
        byte[] skillMd = files.get( SKILL_FILE );
        if ( skillMd == null )
        {
            throw new IllegalArgumentException( "Skill directory '" + directory + "' has no " + SKILL_FILE );
        }
        String text = new String( skillMd, StandardCharsets.UTF_8 );
        Frontmatter frontmatter = Frontmatter.parse( directory, text );
        String name = frontmatter.string( "name" );
        if ( !directory.equals( name ) )
        {
            throw new IllegalArgumentException( "Skill '" + name + "' must be filed in a directory of the same name, not '" + directory + "'" );
        }
        String description = frontmatter.string( "description" );

        List<SkillFile> skillFiles = new ArrayList<>();
        byte[] served = withPrefixNote( text, frontmatter.end(), toolPrefix ).getBytes( StandardCharsets.UTF_8 );
        skillFiles.add( file( name, SKILL_FILE, served ) );
        new TreeMap<>( files ).forEach( ( path, bytes ) -> {
            if ( !SKILL_FILE.equals( path ) )
            {
                skillFiles.add( file( name, path, bytes ) );
            }
        } );
        return new Skill( name, description, frontmatter.fields(), List.copyOf( skillFiles ) );
    }

    private static String withPrefixNote( String text, int frontmatterEnd, String toolPrefix )
    {
        if ( toolPrefix == null || toolPrefix.isBlank() )
        {
            return text;
        }
        String note = "\n> On this installation every AssistAI tool name carries the prefix `" + toolPrefix
                + "`: where this skill names a tool such as `getCompilationErrors`, call `" + toolPrefix + "getCompilationErrors`.\n";
        return text.substring( 0, frontmatterEnd ) + note + text.substring( frontmatterEnd );
    }

    private static SkillFile file( String skill, String path, byte[] bytes )
    {
        return new SkillFile( SCHEME + skill + "/" + path, path, mimeType( path ), bytes, digest( bytes ) );
    }

    /**
     * @param bytes some content
     * @return {@code sha256:} and the lowercase hex SHA-256 of the bytes
     */
    public static String digest( byte[] bytes )
    {
        try
        {
            return "sha256:" + HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( bytes ) );
        }
        catch ( NoSuchAlgorithmException e )
        {
            throw new IllegalStateException( e );
        }
    }

    private static String mimeType( String path )
    {
        String lower = path.toLowerCase();
        if ( lower.endsWith( ".md" ) )
        {
            return "text/markdown";
        }
        if ( lower.endsWith( ".json" ) )
        {
            return "application/json";
        }
        if ( lower.endsWith( ".sh" ) || lower.endsWith( ".txt" ) || lower.endsWith( ".py" ) )
        {
            return "text/plain";
        }
        return "application/octet-stream";
    }

    /**
     * @return the skills, ordered by name
     */
    public List<Skill> skills()
    {
        return skills;
    }

    /**
     * @return whether there is nothing to publish
     */
    public boolean isEmpty()
    {
        return skills.isEmpty();
    }

    /**
     * @param uri a {@code SKILL.md} URI
     * @return the skill served there
     */
    public Optional<Skill> findSkill( String uri )
    {
        return Optional.ofNullable( uri == null ? null : skillsByUri.get( uri ) );
    }

    /**
     * @param uri a {@code skill://} URI
     * @return the file served there
     */
    public Optional<SkillFile> findFile( String uri )
    {
        return Optional.ofNullable( uri == null ? null : filesByUri.get( uri ) );
    }

    /**
     * @return every file of every skill
     */
    public List<SkillFile> files()
    {
        return List.copyOf( filesByUri.values() );
    }

    /** The YAML frontmatter at the head of a {@code SKILL.md}. */
    private record Frontmatter( String skill, Map<String, Object> fields, int end )
    {
        static Frontmatter parse( String skill, String text )
        {
            String normalized = text.startsWith( "﻿" ) ? text.substring( 1 ) : text;
            if ( !normalized.startsWith( "---\n" ) && !normalized.startsWith( "---\r\n" ) )
            {
                throw new IllegalArgumentException( "Skill '" + skill + "': " + SKILL_FILE + " must begin with YAML frontmatter" );
            }
            int bodyStart = normalized.indexOf( '\n' ) + 1;
            int close = normalized.indexOf( "\n---", bodyStart - 1 );
            if ( close < 0 )
            {
                throw new IllegalArgumentException( "Skill '" + skill + "': unterminated frontmatter" );
            }
            int end = normalized.indexOf( '\n', close + 4 );
            end = end < 0 ? normalized.length() : end + 1;
            Object loaded;
            try
            {
                loaded = new Yaml( new SafeConstructor( new LoaderOptions() ) ).load( normalized.substring( bodyStart, close + 1 ) );
            }
            catch ( RuntimeException e )
            {
                throw new IllegalArgumentException( "Skill '" + skill + "': malformed frontmatter: " + e.getMessage(), e );
            }
            if ( !( loaded instanceof Map<?, ?> map ) )
            {
                throw new IllegalArgumentException( "Skill '" + skill + "': frontmatter must be a mapping" );
            }
            Map<String, Object> fields = new LinkedHashMap<>();
            map.forEach( ( k, v ) -> fields.put( String.valueOf( k ), v ) );
            int offset = text.length() - normalized.length();
            return new Frontmatter( skill, Collections.unmodifiableMap( fields ), end + offset );
        }

        String string( String field )
        {
            Object value = fields.get( field );
            if ( !( value instanceof String text ) || text.isBlank() )
            {
                throw new IllegalArgumentException( "Skill '" + skill + "': frontmatter needs a non-empty '" + field + "'" );
            }
            return text;
        }
    }
}
