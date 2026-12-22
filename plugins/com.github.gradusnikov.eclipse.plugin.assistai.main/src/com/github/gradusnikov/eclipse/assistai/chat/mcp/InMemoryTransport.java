package com.github.gradusnikov.eclipse.assistai.chat.mcp;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.McpJsonMapperSupplier;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransport;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import io.modelcontextprotocol.spec.ProtocolVersions;
import io.modelcontextprotocol.util.Assert;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * An in-memory transport implementation that allows client and server to communicate
 * within the same JVM process. This transport is useful for testing and scenarios where
 * both client and server are running in the same application.
 * 
 * <p>This implementation creates a pair of transports (client and server) that are linked to each other,
 * with messages from one being delivered to the other.</p>
 *
 * <p>Each side has a reader that waits for messages for as long as the side is open. The
 * readers have virtual threads of their own: on Reactor's bounded elastic scheduler, which
 * also runs the tools, the idle readers of a few servers would take up all its threads.</p>
 */
@Singleton
@Creatable
public class InMemoryTransport 
{
    /** Put into a side's queue to end its reader, which nothing else would wake. Compared by identity. */
    private static final McpSchema.JSONRPCMessage CLOSE = new McpSchema.JSONRPCNotification( "close" );

    private final ILog logger;

    private final AtomicInteger activeReaders = new AtomicInteger();
    
    @Inject
    public InMemoryTransport( ILog logger )
    {
        this.logger = logger;
    }
    
    /**
     * Creates a connected pair of client and server transports.
     * 
     * @param jsonMapper The McpJsonMapper to use for serialization
     * @return A pair containing client and server transports
     */
    public TransportPair createTransportPair(McpJsonMapper jsonMapper) {
        // Create message queues for bidirectional communication
        BlockingQueue<McpSchema.JSONRPCMessage> clientToServerQueue = new LinkedBlockingQueue<>();
        BlockingQueue<McpSchema.JSONRPCMessage> serverToClientQueue = new LinkedBlockingQueue<>();

        // Create the transports
        InMemoryClientTransport clientTransport = new InMemoryClientTransport(
                serverToClientQueue, clientToServerQueue, jsonMapper, logger, this::startReader);
        
        InMemoryServerTransportProvider serverTransportProvider = new InMemoryServerTransportProvider(
                jsonMapper, clientToServerQueue, serverToClientQueue, logger, this::startReader);

        return new TransportPair(clientTransport, serverTransportProvider);
    }

    /**
     * Creates a connected pair of client and server transports with a default JsonMapper.
     * 
     * @return A pair containing client and server transports
     */
    public TransportPair createEntangledTransportPair() {
        McpJsonMapperSupplier jsonMapperSupplier = new JacksonMcpJsonMapperSupplier();
        return createTransportPair(jsonMapperSupplier.get());
    }

    private void startReader( Runnable reader )
    {
        activeReaders.incrementAndGet();
        Thread.ofVirtual().name( "AssistAI in-memory MCP reader" ).start( () -> {
            try
            {
                reader.run();
            }
            finally
            {
                activeReaders.decrementAndGet();
            }
        } );
    }

    /** @return how many sides of the pairs created here still wait for messages; for tests */
    int activeReaders()
    {
        return activeReaders.get();
    }

    /**
     * A container for the paired client and server transports.
     */
    public static class TransportPair {
        private final McpClientTransport clientTransport;
        private final McpServerTransportProvider serverTransport;

        TransportPair(McpClientTransport clientTransport, McpServerTransportProvider serverTransport) {
            this.clientTransport = clientTransport;
            this.serverTransport = serverTransport;
        }

        public McpClientTransport getClientTransport() {
            return clientTransport;
        }

        public McpServerTransportProvider getServerTransport() {
            return serverTransport;
        }
    }

    /**
     * Implementation of the client side of the in-memory transport.
     */
    private static class InMemoryClientTransport implements McpClientTransport {
        private final BlockingQueue<McpSchema.JSONRPCMessage> inboundQueue;
        private final BlockingQueue<McpSchema.JSONRPCMessage> outboundQueue;
        private final Sinks.Many<McpSchema.JSONRPCMessage> inboundSink;
        private final McpJsonMapper jsonMapper;
        private final ILog logger;
        private final Executor readerThread;
        private volatile boolean isClosing = false;

        InMemoryClientTransport(
                BlockingQueue<McpSchema.JSONRPCMessage> inboundQueue,
                BlockingQueue<McpSchema.JSONRPCMessage> outboundQueue,
                McpJsonMapper jsonMapper,
                ILog logger,
                Executor readerThread ) {
            
            Assert.notNull(inboundQueue, "Inbound queue cannot be null");
            Assert.notNull(outboundQueue, "Outbound queue cannot be null");
            Assert.notNull(jsonMapper, "JsonMapper cannot be null");
            Assert.notNull(logger, "ILog cannot be null");
            
            this.inboundQueue = inboundQueue;
            this.outboundQueue = outboundQueue;
            this.jsonMapper = jsonMapper;
            this.logger = logger;
            this.readerThread = readerThread;
            this.inboundSink = Sinks.many().unicast().onBackpressureBuffer();
        }

        @Override
        public Mono<Void> connect(Function<Mono<McpSchema.JSONRPCMessage>, Mono<McpSchema.JSONRPCMessage>> handler) {
            return Mono.fromRunnable(() -> {
                // Set up message processing
                setupMessageHandler(handler);
                readerThread.execute(this::readMessages);
            }).subscribeOn(Schedulers.boundedElastic()).then();
        }

        private void readMessages() {
            try {
                McpSchema.JSONRPCMessage message;
                while ((message = inboundQueue.take()) != CLOSE && !isClosing) {
                    if (!inboundSink.tryEmitNext(message).isSuccess()) {
                        logger.error("Failed to emit inbound message: " + message);
                        break;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                isClosing = true;
                inboundSink.tryEmitComplete();
            }
        }

        private void setupMessageHandler(Function<Mono<McpSchema.JSONRPCMessage>, Mono<McpSchema.JSONRPCMessage>> handler) {
            this.inboundSink.asFlux()
                .flatMap(message -> {
                    // Process each message and ignore its result (convert to Mono<Void>)
                    return Mono.just(message)
                        .transform(handler)
                        .contextWrite(ctx -> ctx.put("observation", "inMemoryObservation"))
                        .then();  // Convert to Mono<Void>
                })
                .subscribe();
        }

        @Override
        public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
            return Mono.fromRunnable(() -> {
                if (isClosing) {
                    throw new IllegalStateException("The in-memory MCP client is closed");
                }
                // Never blocks, the queue is unbounded
                outboundQueue.add(message);
            });
        }

        @Override
        public Mono<Void> closeGracefully() {
            return Mono.fromRunnable(() -> {
                isClosing = true;
                inboundQueue.add(CLOSE);
            });
        }

        @Override
        public <T> T unmarshalFrom( Object data, TypeRef<T> typeRef )
        {
            return jsonMapper.convertValue( data, typeRef );
        }
    }

    /**
     * Provider implementation for in-memory server transport.
     * Follows the pattern from StdioServerTransportProvider.
     */
    private static class InMemoryServerTransportProvider implements McpServerTransportProvider {
        private final McpJsonMapper jsonMapper;
        private final BlockingQueue<McpSchema.JSONRPCMessage> inboundQueue;
        private final BlockingQueue<McpSchema.JSONRPCMessage> outboundQueue;
        private final ILog logger;
        private final Executor readerThread;
        private McpServerSession session;
        private final AtomicBoolean isClosing = new AtomicBoolean(false);

        InMemoryServerTransportProvider(
                McpJsonMapper jsonMapper,
                BlockingQueue<McpSchema.JSONRPCMessage> inboundQueue,
                BlockingQueue<McpSchema.JSONRPCMessage> outboundQueue,
                ILog logger,
                Executor readerThread) {
            
            Assert.notNull(jsonMapper, "JsonMapper cannot be null");
            Assert.notNull(inboundQueue, "Inbound queue cannot be null");
            Assert.notNull(outboundQueue, "Outbound queue cannot be null");
            Assert.notNull(logger, "Logger sink cannot be null");
            
            this.jsonMapper = jsonMapper;
            this.inboundQueue = inboundQueue;
            this.outboundQueue = outboundQueue;
            this.logger = logger;
            this.readerThread = readerThread;
        }

        /**
         * Elicitation, which the built-in servers use to confirm destructive tools,
         * exists from 2025-06-18 on, so the in-memory pair negotiates the latest
         * version both ends know rather than pinning the oldest one.
         */
        @Override
        public List<String> protocolVersions() {
            return List.of(ProtocolVersions.MCP_2024_11_05, ProtocolVersions.MCP_2025_03_26,
                    ProtocolVersions.MCP_2025_06_18, ProtocolVersions.MCP_2025_11_25);
        }

        @Override
        public void setSessionFactory(McpServerSession.Factory sessionFactory) {
            // Create a single session for the in-memory connection
            var transport = new InMemorySessionTransport();
            this.session = sessionFactory.create(transport);
            transport.initProcessing();
        }

        @Override
        public Mono<Void> notifyClients(String method, Object params) {
            if (this.session == null) {
                return Mono.error(new RuntimeException("No session to notify"));
            }
            return this.session.sendNotification(method, params);
        }

        @Override
        public Mono<Void> closeGracefully() {
            if (this.session == null) {
                return Mono.empty();
            }
            return this.session.closeGracefully();
        }

        /**
         * Implementation of McpServerTransport for the in-memory session.
         */
        private class InMemorySessionTransport implements McpServerTransport {
            private final Sinks.Many<McpSchema.JSONRPCMessage> inboundSink = Sinks.many().unicast().onBackpressureBuffer();

            @Override
            public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
                return Mono.fromRunnable(() -> {
                    if (isClosing.get()) {
                        throw new IllegalStateException("The in-memory MCP server is closed");
                    }
                    // Straight into the queue: tools running at the same time answer from
                    // different threads, and a sink refuses what is emitted concurrently.
                    outboundQueue.add(message);
                });
            }

            @Override
            public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
                return jsonMapper.convertValue(data, typeRef);
            }

            @Override
            public Mono<Void> closeGracefully() {
                return Mono.fromRunnable(this::close);
            }

            @Override
            public void close() {
                if (isClosing.compareAndSet(false, true)) {
                    inboundQueue.add(CLOSE);
                }
            }

            private void initProcessing() {
                handleIncomingMessages();
                readerThread.execute(this::readMessages);
            }

            private void handleIncomingMessages() {
                this.inboundSink.asFlux()
                    .flatMap(message -> session.handle(message)
                        .onErrorResume(e -> {
                            logger.error("Error handling MCP message: " + e.getMessage(), e);
                            return Mono.empty();
                        }))
                    .subscribe();
            }

            private void readMessages() {
                try {
                    McpSchema.JSONRPCMessage message;
                    while ((message = inboundQueue.take()) != CLOSE && !isClosing.get()) {
                        if (!this.inboundSink.tryEmitNext(message).isSuccess()) {
                            logger.error("Failed to emit inbound message: " + message);
                            break;
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    isClosing.set(true);
                    inboundSink.tryEmitComplete();
                    session.close();
                }
            }
        }
    }
}
