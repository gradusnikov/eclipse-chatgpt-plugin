package com.github.gradusnikov.eclipse.assistai.models;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.core.runtime.jobs.ILock;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;

/**
 * Keeps the API keys of the models encrypted, for all workspaces of the user.
 * <p>
 * A key belongs to a model uid and the server in the model's URL (see {@link #nameOf}):
 * the predefined models have the same uids in every workspace, but one workspace may
 * point such a model at another server, which must not get the key of the first.
 * <p>
 * Eclipse secure storage holds one random master key, in a file of its own that is
 * written once. The API keys, encrypted with it, are in a second file. They are not in
 * secure storage directly because Eclipse reads such a file once and later writes it back
 * whole, so one of two running Eclipses would undo what the other saved. The second file
 * is read at each use, and changed under a file lock by replacing it.
 * <p>
 * Messages of this class never contain a key.
 */
class ApiKeyStore
{
    /** The keys could not be opened, read or written. */
    static class ApiKeyStoreException extends Exception
    {
        private static final long serialVersionUID = 1L;

        ApiKeyStoreException( String message, Throwable cause )
        {
            super( message + ": " + cause.getMessage(), cause );
        }
    }

    /** Opens the secure storage in a file. */
    interface Opener
    {
        ISecurePreferences open( Path file ) throws IOException;
    }

    private interface FileAction<T>
    {
        T run() throws IOException, StorageException, GeneralSecurityException;
    }

    static final String MASTER_FILE = "master.secure_storage";
    static final String KEYS_FILE   = "api-keys.properties";

    private static final String LOCK_FILE         = "lock";
    private static final String NODE              = "assistai";
    private static final String MASTER            = "master";
    private static final String CIPHER            = "AES/GCM/NoPadding";
    private static final int    IV_BYTES          = 12;
    private static final int    TAG_BITS          = 128;
    private static final long   LOCK_WAIT_MILLIS  = 10_000;

    /**
     * Serializes this Eclipse. A job lock, because secure storage may ask for the master
     * password in the UI thread, which would hang if that thread waited on a monitor.
     */
    private static final ILock LOCK = Job.getJobManager().newLock();

    private static final ApiKeyStore SHARED = new ApiKeyStore( userFolder(), ApiKeyStore::openSecureStorage );

    private final Path        folder;
    private final Opener      opener;
    private final Set<String> unread = ConcurrentHashMap.newKeySet();
    private volatile boolean  suspended;
    private SecretKey         masterKey;

    ApiKeyStore( Path folder, Opener opener )
    {
        this.folder = Objects.requireNonNull( folder );
        this.opener = Objects.requireNonNull( opener );
    }

    /** @return the keys of the user, shared by all workspaces */
    static ApiKeyStore shared()
    {
        return SHARED;
    }

    private static Path userFolder()
    {
        return Path.of( System.getProperty( "user.home", "" ), ".eclipse", "com.github.gradusnikov.eclipse.assistai" );
    }

    @SuppressWarnings( "deprecation" )
    private static ISecurePreferences openSecureStorage( Path file ) throws IOException
    {
        // Not toURI().toURL(): secure storage does not decode the escapes, such as %20.
        return SecurePreferencesFactory.open( file.toFile().toURL(), null );
    }

    /** @return what the key of a model is stored under: its uid and its server */
    static String nameOf( ModelApiDescriptor model )
    {
        return model.uid() + "@" + serverOf( model.apiUrl() );
    }

    private static String serverOf( String url )
    {
        String text = url == null ? "" : url.trim();
        try
        {
            URI uri = URI.create( text );
            if ( uri.getScheme() != null && uri.getHost() != null )
            {
                String scheme = uri.getScheme().toLowerCase( Locale.ROOT );
                int port = uri.getPort() >= 0 ? uri.getPort() : "http".equals( scheme ) ? 80 : 443;
                return scheme + "://" + uri.getHost().toLowerCase( Locale.ROOT ) + ":" + port;
            }
        }
        catch ( IllegalArgumentException e )
        {
            // Not a URL: only the very same text is the same server.
        }
        return text;
    }

    /**
     * Stops using the encrypted keys after a failure, such as a cancelled master password,
     * so that the user is not asked again at every request. {@link #resume()} ends it.
     */
    void suspend()
    {
        suspended = true;
    }

    void resume()
    {
        suspended = false;
    }

    boolean isSuspended()
    {
        return suspended;
    }

    /** Remembers that a stored key could not be read, so the user never saw it. */
    void setUnread( String name, boolean value )
    {
        if ( value )
        {
            unread.add( name );
        }
        else
        {
            unread.remove( name );
        }
    }

    boolean isUnread( String name )
    {
        return unread.contains( name );
    }

    /** @return whether there is a key; never asks for the master password */
    boolean has( String name ) throws ApiKeyStoreException
    {
        return call( "Cannot open the model API keys", () -> readKeys().containsKey( name ) );
    }

    /** @return the key, or an empty string when there is none */
    String get( String name ) throws ApiKeyStoreException
    {
        return call( "Cannot read a model API key", () -> {
            String encrypted = readKeys().getProperty( name );
            return encrypted == null ? "" : decrypt( name, encrypted, masterKey( false ) );
        } );
    }

    /** @return whether this is the stored key; false when that one cannot be read */
    boolean holds( String name, String key )
    {
        try
        {
            return has( name ) && key.equals( get( name ) );
        }
        catch ( ApiKeyStoreException e )
        {
            return false;
        }
    }

    /** Stores a key on disk, for every workspace. */
    void put( String name, String key ) throws ApiKeyStoreException
    {
        call( "Cannot store a model API key", () -> {
            Files.createDirectories( folder );
            String encrypted = encrypt( name, key, masterKey( true ) );
            return change( keys -> keys.setProperty( name, encrypted ) );
        } );
    }

    /** Removes a key from disk, for every workspace. */
    void remove( String name ) throws ApiKeyStoreException
    {
        call( "Cannot remove a model API key", () -> change( keys -> keys.remove( name ) ) );
    }

    private <T> T call( String failure, FileAction<T> action ) throws ApiKeyStoreException
    {
        LOCK.acquire();
        try
        {
            return action.run();
        }
        catch ( IOException | StorageException | GeneralSecurityException | RuntimeException e )
        {
            throw new ApiKeyStoreException( failure + " (in " + folder + ")", e );
        }
        finally
        {
            LOCK.release();
        }
    }

    /**
     * The master key, created when there is none yet. Its file is opened under the file
     * lock and only once it is complete, because secure storage never reads it again; the
     * password, which the user may have to type, is asked for without the lock.
     */
    private SecretKey masterKey( boolean create ) throws IOException, StorageException, GeneralSecurityException
    {
        Path file = folder.resolve( MASTER_FILE );
        if ( masterKey != null && Files.exists( file ) )
        {
            return masterKey;
        }
        masterKey = null;
        ISecurePreferences node = locked( () -> {
            boolean exists = Files.exists( file );
            if ( !exists && !create )
            {
                throw new IOException( MASTER_FILE + " is missing" );
            }
            ISecurePreferences root = opener.open( file );
            if ( root == null )
            {
                throw new IOException( "Eclipse secure storage is not available" );
            }
            ISecurePreferences opened = root.node( NODE );
            if ( !exists )
            {
                byte[] random = new byte[32];
                new SecureRandom().nextBytes( random );
                opened.put( MASTER, Base64.getEncoder().encodeToString( random ), true );
                opened.flush();
                if ( !Files.exists( file ) )
                {
                    throw new IOException( MASTER_FILE + " was not written" );
                }
            }
            return opened;
        } );
        byte[] key = Base64.getDecoder().decode( node.get( MASTER, "" ) );
        if ( key.length != 32 )
        {
            throw new IOException( MASTER_FILE + " has no usable key" );
        }
        masterKey = new SecretKeySpec( key, "AES" );
        return masterKey;
    }

    private Properties readKeys() throws IOException, StorageException, GeneralSecurityException
    {
        return Files.exists( folder.resolve( KEYS_FILE ) ) ? locked( this::loadKeys ) : new Properties();
    }

    private Properties loadKeys() throws IOException
    {
        Properties keys = new Properties();
        Path file = folder.resolve( KEYS_FILE );
        if ( Files.exists( file ) )
        {
            try ( InputStream in = Files.newInputStream( file ) )
            {
                keys.load( in );
            }
        }
        return keys;
    }

    private Void change( Consumer<Properties> change )
            throws IOException, StorageException, GeneralSecurityException
    {
        return locked( () -> {
            Properties keys = loadKeys();
            change.accept( keys );
            Path complete = Files.createTempFile( folder, "api-keys", ".tmp" );
            try
            {
                try ( OutputStream out = Files.newOutputStream( complete ) )
                {
                    keys.store( out, "Assist AI model API keys, encrypted" );
                }
                Files.move( complete, folder.resolve( KEYS_FILE ), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING );
            }
            finally
            {
                Files.deleteIfExists( complete );
            }
            return null;
        } );
    }

    /** Runs an action while no other Eclipse of the user reads or writes the files. */
    private <T> T locked( FileAction<T> action ) throws IOException, StorageException, GeneralSecurityException
    {
        try ( FileChannel channel = FileChannel.open( folder.resolve( LOCK_FILE ), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE ); FileLock lock = lock( channel ) )
        {
            return action.run();
        }
    }

    private static FileLock lock( FileChannel channel ) throws IOException
    {
        long end = System.nanoTime() + LOCK_WAIT_MILLIS * 1_000_000;
        while ( true )
        {
            try
            {
                FileLock lock = channel.tryLock();
                if ( lock != null )
                {
                    return lock;
                }
            }
            catch ( OverlappingFileLockException e )
            {
                // Held by this Java process: wait as for another one.
            }
            if ( System.nanoTime() > end )
            {
                throw new IOException( "another Eclipse is using them" );
            }
            try
            {
                Thread.sleep( 50 );
            }
            catch ( InterruptedException e )
            {
                Thread.currentThread().interrupt();
                throw new IOException( "interrupted", e );
            }
        }
    }

    private static String encrypt( String name, String key, SecretKey master ) throws GeneralSecurityException
    {
        byte[] iv = new byte[IV_BYTES];
        new SecureRandom().nextBytes( iv );
        byte[] encrypted = cipher( Cipher.ENCRYPT_MODE, name, master, iv )
                .doFinal( key.getBytes( StandardCharsets.UTF_8 ) );
        byte[] all = Arrays.copyOf( iv, iv.length + encrypted.length );
        System.arraycopy( encrypted, 0, all, iv.length, encrypted.length );
        return Base64.getEncoder().encodeToString( all );
    }

    private static String decrypt( String name, String value, SecretKey master ) throws GeneralSecurityException
    {
        byte[] all = Base64.getDecoder().decode( value );
        if ( all.length <= IV_BYTES )
        {
            throw new GeneralSecurityException( "the stored value is damaged" );
        }
        return new String( cipher( Cipher.DECRYPT_MODE, name, master, Arrays.copyOf( all, IV_BYTES ) )
                .doFinal( all, IV_BYTES, all.length - IV_BYTES ), StandardCharsets.UTF_8 );
    }

    /** The name is authenticated too, so a value moved to another model or server fails. */
    private static Cipher cipher( int mode, String name, SecretKey master, byte[] iv ) throws GeneralSecurityException
    {
        Cipher cipher = Cipher.getInstance( CIPHER );
        cipher.init( mode, master, new GCMParameterSpec( TAG_BITS, iv ) );
        cipher.updateAAD( name.getBytes( StandardCharsets.UTF_8 ) );
        return cipher;
    }
}
