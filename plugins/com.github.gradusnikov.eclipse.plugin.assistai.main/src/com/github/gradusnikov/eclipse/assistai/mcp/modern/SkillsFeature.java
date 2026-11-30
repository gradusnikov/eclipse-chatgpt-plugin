package com.github.gradusnikov.eclipse.assistai.mcp.modern;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.github.gradusnikov.eclipse.assistai.mcp.skills.SkillRepository;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.modern.McpException;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.McpSchema.CacheScope;
import io.modelcontextprotocol.modern.McpSchema.CacheableResult;
import io.modelcontextprotocol.modern.server.McpAsyncResponse;
import io.modelcontextprotocol.modern.server.McpFeature;
import io.modelcontextprotocol.modern.server.McpRequestContext;
import io.modelcontextprotocol.modern.server.feature.McpSyncResource;
import io.modelcontextprotocol.modern.server.feature.McpSyncResourceRepository;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.ResourcesFeature;
import io.modelcontextprotocol.modern.server.feature.ResourcesPage;
import reactor.core.publisher.Mono;

/**
 * The {@value #EXTENSION_ID} extension (beta): {@code skills/list} and
 * {@code skills/get} over a {@link SkillRepository}.
 * <p>
 * The skills' files themselves are read with the ordinary {@code resources/read} -
 * {@link #resources()} builds that feature over the same repository, and the server must
 * register both, since the extension requires the {@code resources} capability.
 * Directory reads are not offered ({@code directoryRead} is not declared): every skill
 * lists all of its files in its manifest.
 */
public final class SkillsFeature implements McpFeature
{
    /** The extension's identifier in {@code capabilities.extensions}. */
    public static final String EXTENSION_ID = "io.modelcontextprotocol/skills";

    /** Lists the skills. */
    public static final String METHOD_LIST = "skills/list";

    /** Gets one skill's manifest by the URI of its {@code SKILL.md}. */
    public static final String METHOD_GET = "skills/get";

    /**
     * How long a client may cache a listing. Skills change only with the plug-in (or the
     * tool prefix preference), so a few minutes costs nothing.
     */
    static final long TTL_MS = 300_000L;

    private static final TypeRef<Map<String, Object>> MAP = new TypeRef<>()
    {
    };

    private final SkillRepository repository;
    private final McpJsonMapper   jsonMapper;

    /**
     * @param repository the skills to publish
     * @param jsonMapper reads request parameters
     */
    public SkillsFeature( SkillRepository repository, McpJsonMapper jsonMapper )
    {
        this.repository = Objects.requireNonNull( repository );
        this.jsonMapper = Objects.requireNonNull( jsonMapper );
    }

    /** One file of a skill, as listed in its manifest. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record SkillResource( @JsonProperty( "uri" ) String uri, @JsonProperty( "digest" ) String digest, @JsonProperty( "size" ) long size )
    {
    }

    /** A skill's manifest. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record Skill( @JsonProperty( "uri" ) String uri, @JsonProperty( "frontmatter" ) Map<String, Object> frontmatter,
            @JsonProperty( "resources" ) List<SkillResource> resources )
    {
    }

    /** The result of {@code skills/list}. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record ListSkillsResult( @JsonProperty( "skills" ) List<Skill> skills, @JsonProperty( "nextCursor" ) String nextCursor,
            @JsonProperty( "ttlMs" ) Long ttlMs, @JsonProperty( "cacheScope" ) CacheScope cacheScope,
            @JsonProperty( "resultType" ) String resultType, @JsonProperty( "_meta" ) Map<String, Object> meta ) implements CacheableResult
    {
    }

    /** The result of {@code skills/get}. */
    @JsonInclude( JsonInclude.Include.NON_NULL )
    public record GetSkillResult( @JsonProperty( "skill" ) Skill skill, @JsonProperty( "ttlMs" ) Long ttlMs,
            @JsonProperty( "cacheScope" ) CacheScope cacheScope, @JsonProperty( "resultType" ) String resultType,
            @JsonProperty( "_meta" ) Map<String, Object> meta ) implements CacheableResult
    {
    }

    @Override
    public Set<String> methods()
    {
        return Set.of( METHOD_LIST, METHOD_GET );
    }

    @Override
    public void capabilities( McpSchema.ServerCapabilities.Builder builder )
    {
        builder.extension( EXTENSION_ID, Map.of() );
    }

    @Override
    public Mono<? extends McpAsyncResponse<? extends McpSchema.Result>> handle( McpRequestContext ctx, Object params )
    {
        return Mono.fromCallable( () -> {
            if ( METHOD_LIST.equals( ctx.method() ) )
            {
                List<Skill> skills = repository.skills().stream().map( SkillsFeature::manifest ).toList();
                return McpAsyncResponse.result( (McpSchema.Result) new ListSkillsResult( skills, null, TTL_MS, CacheScope.PRIVATE,
                        McpSchema.ResultType.COMPLETE, null ) );
            }
            Map<String, Object> request = params == null ? Map.of() : jsonMapper.convertValue( params, MAP );
            Object uri = request.get( "uri" );
            if ( !( uri instanceof String text ) || text.isBlank() )
            {
                throw McpException.invalidParams( "skills/get needs the uri of a skill's SKILL.md" );
            }
            SkillRepository.Skill skill = repository.findSkill( text )
                    .orElseThrow( () -> McpException.invalidParams( "No skill is served at " + text, Map.of( "uri", text ) ) );
            return McpAsyncResponse.result( (McpSchema.Result) new GetSkillResult( manifest( skill ), TTL_MS, CacheScope.PRIVATE,
                    McpSchema.ResultType.COMPLETE, null ) );
        } );
    }

    static Skill manifest( SkillRepository.Skill skill )
    {
        List<SkillResource> resources = skill.files().stream()
                .map( file -> new SkillResource( file.uri(), file.digest(), file.size() ) ).toList();
        return new Skill( skill.uri(), skill.frontmatter(), resources );
    }

    /**
     * Serves the skills' files through {@code resources/list} and {@code resources/read}.
     *
     * @return the resources feature to register next to this one
     */
    public ResourcesFeature resources()
    {
        McpSyncResourceRepository resources = new McpSyncResourceRepository()
        {
            @Override
            public ResourcesPage list( McpRequestContext ctx, String cursor )
            {
                List<McpSchema.Resource> listed = repository.files().stream()
                        .map( file -> new McpSchema.Resource( file.uri(), skillName( file.uri() ), null, null, file.mimeType(), file.size(), null, null,
                                null ) )
                        .toList();
                return ResourcesPage.of( listed );
            }

            @Override
            public McpSyncResource find( McpRequestContext ctx, String uri )
            {
                return repository.findFile( uri )
                        .map( file -> McpSyncResource.of( ( c, request ) -> McpSyncResponse.result( (McpSchema.ReadResourceOutcome) read( file ) ) ) )
                        .orElse( null );
            }
        };
        return ResourcesFeature.ofSync( resources, jsonMapper, TTL_MS, CacheScope.PRIVATE );
    }

    private static McpSchema.ReadResourceResult read( SkillRepository.SkillFile file )
    {
        McpSchema.ResourceContents contents = file.mimeType().startsWith( "text/" ) || file.mimeType().equals( "application/json" )
                ? new McpSchema.TextResourceContents( file.uri(), file.mimeType(), file.text(), null )
                : new McpSchema.BlobResourceContents( file.uri(), file.mimeType(), java.util.Base64.getEncoder().encodeToString( file.bytes() ), null );
        return new McpSchema.ReadResourceResult( List.of( contents ), TTL_MS, CacheScope.PRIVATE, McpSchema.ResultType.COMPLETE, null );
    }

    private static String skillName( String uri )
    {
        String rest = uri.substring( SkillRepository.SCHEME.length() );
        int slash = rest.indexOf( '/' );
        return slash < 0 ? rest : rest.substring( 0, slash );
    }
}
