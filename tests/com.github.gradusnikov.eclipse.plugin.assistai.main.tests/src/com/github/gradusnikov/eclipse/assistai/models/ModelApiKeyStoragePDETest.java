package com.github.gradusnikov.eclipse.assistai.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.crypto.spec.PBEKeySpec;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;
import org.eclipse.equinox.security.storage.provider.IProviderHints;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.preference.PreferenceStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.github.gradusnikov.eclipse.assistai.Activator;
import com.github.gradusnikov.eclipse.assistai.mcp.ToolResponseFormat;
import com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants;

/**
 * Model API keys in secure storage: in a folder of the test's own, with a password given
 * to it, so that nothing asks for one and the user's storage is not involved.
 */
public class ModelApiKeyStoragePDETest
{
    private static final String KEY     = "test-key-one";
    private static final String OLD_KEY = "test-key-old";

    @TempDir
    Path folder;

    private File                         preferencesFile;
    private Path                         keysFolder;
    private PreferenceStore              preferences;
    private ModelApiDescriptorRepository repository;
    private boolean                      unavailable;
    private boolean                      unreadable;
    private int                          reads;
    private final List<String>           logged      = new ArrayList<>();
    private final ILogListener           logListener = ( status, plugin ) -> {
        synchronized ( logged )
        {
            logged.add( status.getMessage() + " " + status.getException() );
        }
    };

    @BeforeEach
    public void beforeEach()
    {
        preferencesFile = folder.resolve( "test.prefs" ).toFile();
        // A space, as in many home folders.
        keysFolder = folder.resolve( "key folder" );
        preferences = new PreferenceStore( preferencesFile.getPath() );
        preferences.setDefault( PreferenceConstants.ASSISTAI_DEFINED_MODELS,
                ModelApiDescriptorRepository.toJson( model( "default", "" ) ) );
        restart();
        log().addLogListener( logListener );
    }

    @AfterEach
    public void afterEach()
    {
        log().removeLogListener( logListener );
        synchronized ( logged )
        {
            logged.forEach( line -> assertFalse( line.contains( KEY ) || line.contains( OLD_KEY ), "a key was logged" ) );
        }
    }

    @Test
    public void aSavedKeyIsInSecureStorageOnly() throws Exception
    {
        ModelApiDescriptor saved = repository.save( -1, model( "", KEY ) );

        restart();
        assertEquals( KEY, repository.findById( saved.uid() ).orElseThrow().apiKey() );
        assertEquals( KEY, repository.findByIndex( 1 ).orElseThrow().apiKey() );
        assertEquals( KEY, repository.setChatModelInUse( saved.uid() ).apiKey() );
        assertTrue( repository.listModelApiDescriptors().stream().allMatch( model -> model.apiKey().isEmpty() ) );
        assertNotInPreferences( KEY );
        assertFalse( Files.readString( keysFolder.resolve( ApiKeyStore.KEYS_FILE ) ).contains( KEY ), "encrypted on disk" );
    }

    @Test
    public void existingKeysAreMoved() throws Exception
    {
        define( model( "a", KEY ), model( "b", "" ) );

        repository.migrateApiKeys();

        assertNotInPreferences( KEY );
        restart();
        assertEquals( KEY, repository.findById( "a" ).orElseThrow().apiKey() );
        assertEquals( "", repository.findById( "b" ).orElseThrow().apiKey() );
    }

    @Test
    public void anOldListWrittenBackLaterDoesNotReplaceTheStoredKey() throws Exception
    {
        define( model( "a", OLD_KEY ) );
        repository.migrateApiKeys();
        repository.save( 0, model( "", KEY ) );

        define( model( "a", OLD_KEY ) );

        assertEquals( KEY, repository.findById( "a" ).orElseThrow().apiKey() );
        assertNotInPreferences( OLD_KEY );
    }

    @Test
    public void aKeyStaysInThePreferencesWhileSecureStorageIsUnavailable() throws Exception
    {
        define( model( "a", KEY ) );
        unavailable = true;

        repository.migrateApiKeys();

        assertEquals( KEY, repository.findById( "a" ).orElseThrow().apiKey(), "and still works" );
        ModelApiDescriptor renamed = new ModelApiDescriptor( "", "openai", "https://example.test/v1", KEY, 10, 30,
                "renamed", -1, false, true, ToolResponseFormat.PLAIN );
        repository.save( 0, renamed );
        assertEquals( "renamed", repository.findById( "a" ).orElseThrow().modelName() );
        assertEquals( KEY, repository.findById( "a" ).orElseThrow().apiKey() );

        unavailable = false;
        restart();
        repository.migrateApiKeys();
        assertNotInPreferences( KEY );
        assertEquals( KEY, repository.findById( "a" ).orElseThrow().apiKey() );
    }

    @Test
    public void aKeyInThePreferencesStaysWhenTheStoredOneCannotBeRead() throws Exception
    {
        define( model( "a", KEY ) );
        repository.migrateApiKeys();
        define( model( "a", OLD_KEY ) );
        unreadable = true;
        restart();

        repository.migrateApiKeys();

        assertEquals( OLD_KEY, repository.findById( "a" ).orElseThrow().apiKey() );
    }

    @Test
    public void aNewKeyThatCannotBeStoredSavesNothing()
    {
        unavailable = true;
        String before = preferences.getString( PreferenceConstants.ASSISTAI_DEFINED_MODELS );

        IllegalStateException e = assertThrows( IllegalStateException.class,
                () -> repository.save( 0, model( "", KEY ) ) );

        assertFalse( e.getMessage().contains( KEY ) );
        assertEquals( before, preferences.getString( PreferenceConstants.ASSISTAI_DEFINED_MODELS ) );
    }

    @Test
    public void savingAModelWhoseKeyCouldNotBeReadKeepsTheKey() throws Exception
    {
        repository.save( 0, model( "", KEY ) );
        unreadable = true;
        restart();
        ModelApiDescriptor shown = repository.findByIndex( 0 ).orElseThrow();
        assertEquals( "", shown.apiKey() );
        repository.save( 0, shown );

        unreadable = false;
        assertEquals( KEY, repository.findByIndex( 0 ).orElseThrow().apiKey() );
    }

    @Test
    public void aLockedStorageIsNotAskedAgainAtEveryRequest()
    {
        repository.save( 0, model( "", KEY ) );
        unreadable = true;
        restart();
        reads = 0;

        repository.getChatModelInUse();
        repository.getChatModelInUse();
        assertEquals( 1, reads );

        unreadable = false;
        assertEquals( KEY, repository.findByIndex( 0 ).orElseThrow().apiKey(), "selecting the model tries again" );
        assertEquals( KEY, repository.getChatModelInUse().apiKey() );
    }

    @Test
    public void clearingTheKeyRemovesItEverywhere() throws Exception
    {
        repository.save( 0, model( "", KEY ) );
        repository.save( 0, model( "", "" ) );

        assertEquals( "", repository.findByIndex( 0 ).orElseThrow().apiKey() );
        assertEquals( "", workspace( otherPreferences( model( "default", "" ) ) ).findByIndex( 0 ).orElseThrow().apiKey() );
    }

    @Test
    public void deletingAModelLeavesTheKeyForOtherWorkspaces() throws Exception
    {
        repository.save( 0, model( "", KEY ) );

        repository.delete( repository.findByIndex( 0 ).orElseThrow() );
        assertTrue( repository.listModelApiDescriptors().isEmpty() );
        repository.setToDefault();

        assertEquals( KEY, workspace( otherPreferences( model( "default", "" ) ) ).findByIndex( 0 ).orElseThrow().apiKey() );
    }

    @Test
    public void twoRunningEclipsesSeeEachOthersKeys() throws Exception
    {
        ModelApiDescriptorRepository other = workspace( otherPreferences( model( "default", "" ), model( "b", "" ) ) );
        define( model( "default", "" ), model( "b", "" ) );
        assertEquals( "", other.findByIndex( 0 ).orElseThrow().apiKey() );

        repository.save( 0, model( "", KEY ) );
        other.save( 1, model( "", OLD_KEY ) );

        assertEquals( KEY, other.findByIndex( 0 ).orElseThrow().apiKey() );
        assertEquals( OLD_KEY, repository.findByIndex( 1 ).orElseThrow().apiKey() );
        repository.save( 1, model( "", KEY ) );
        assertEquals( KEY, other.findByIndex( 1 ).orElseThrow().apiKey(), "a replaced key is used at once" );
    }

    @Test
    public void theSameModelOnAnotherServerHasItsOwnKey() throws Exception
    {
        repository.save( 0, model( "", KEY ) );
        ModelApiDescriptorRepository other = workspace( otherPreferences( onServer( "https://other.test/v1", "" ) ) );
        assertEquals( "", other.findByIndex( 0 ).orElseThrow().apiKey(), "the key must not go to that server" );

        other.save( 0, onServer( "https://other.test/v1", OLD_KEY ) );

        assertEquals( OLD_KEY, other.findByIndex( 0 ).orElseThrow().apiKey() );
        assertEquals( KEY, repository.findByIndex( 0 ).orElseThrow().apiKey() );
        assertEquals( ApiKeyStore.nameOf( onServer( "https://example.test/v1", "" ) ),
                ApiKeyStore.nameOf( onServer( "HTTPS://Example.test:443/v2/other", "" ) ) );
        assertFalse( ApiKeyStore.nameOf( onServer( "https://example.test/v1", "" ) )
                .equals( ApiKeyStore.nameOf( onServer( "http://example.test/v1", "" ) ) ) );
    }

    @Test
    public void pointingAModelAtAnotherServerWithoutAKeyKeepsTheKeyStoredForIt() throws Exception
    {
        workspace( otherPreferences( onServer( "https://other.test/v1", "" ) ) )
                .save( 0, onServer( "https://other.test/v1", KEY ) );

        repository.save( 0, onServer( "https://other.test/v1", "" ) );

        assertEquals( KEY, repository.findByIndex( 0 ).orElseThrow().apiKey() );
    }

    @Test
    public void aKeyMovedToAnotherEntryOfTheFileIsRefused() throws Exception
    {
        repository.save( 0, model( "", KEY ) );
        Path file = keysFolder.resolve( ApiKeyStore.KEYS_FILE );
        Files.writeString( file, Files.readString( file ).replace( "example.test", "other.test" ) );
        define( onServer( "https://other.test/v1", "" ) );

        assertEquals( "", repository.findByIndex( 0 ).orElseThrow().apiKey() );
    }

    @Test
    public void aDescriptorDoesNotPrintItsKey()
    {
        assertFalse( model( "a", KEY ).toString().contains( KEY ) );
    }

    /** A new repository and key store on the same files, as after a restart. */
    private void restart()
    {
        repository = workspace( preferences );
    }

    /** A workspace of an Eclipse of its own, which has read none of the files yet. */
    private ModelApiDescriptorRepository workspace( PreferenceStore store )
    {
        return new ModelApiDescriptorRepository( log(), new ApiKeyStore( keysFolder, this::openStorage ) )
        {
            @Override
            public IPreferenceStore getPreferenceStore()
            {
                return store;
            }
        };
    }

    @SuppressWarnings( "deprecation" )
    private ISecurePreferences openStorage( Path file ) throws IOException
    {
        if ( unavailable )
        {
            throw new IOException( "unavailable" );
        }
        return watched( SecurePreferencesFactory.open( file.toFile().toURL(),
                Map.of( IProviderHints.DEFAULT_PASSWORD, new PBEKeySpec( "test".toCharArray() ),
                        IProviderHints.PROMPT_USER, Boolean.FALSE ) ) );
    }

    /** Counts the reads, and fails them as a cancelled master password does. */
    private ISecurePreferences watched( ISecurePreferences node )
    {
        return (ISecurePreferences) Proxy.newProxyInstance( getClass().getClassLoader(),
                new Class<?>[] { ISecurePreferences.class }, ( proxy, method, arguments ) -> {
                    if ( method.getName().equals( "get" ) )
                    {
                        reads++;
                        if ( unreadable )
                        {
                            throw new StorageException( StorageException.NO_PASSWORD, "no password" );
                        }
                    }
                    try
                    {
                        Object result = method.invoke( node, arguments );
                        return result instanceof ISecurePreferences child ? watched( child ) : result;
                    }
                    catch ( InvocationTargetException e )
                    {
                        throw e.getCause();
                    }
                } );
    }

    private void define( ModelApiDescriptor... models )
    {
        preferences.setValue( PreferenceConstants.ASSISTAI_DEFINED_MODELS, ModelApiDescriptorRepository.toJson( models ) );
    }

    private PreferenceStore otherPreferences( ModelApiDescriptor... models )
    {
        PreferenceStore store = new PreferenceStore( folder.resolve( "other.prefs" ).toString() );
        store.setValue( PreferenceConstants.ASSISTAI_DEFINED_MODELS, ModelApiDescriptorRepository.toJson( models ) );
        return store;
    }

    private static ModelApiDescriptor onServer( String url, String key )
    {
        return new ModelApiDescriptor( "default", "openai", url, key, 10, 30, "test-model", -1, false, true,
                ToolResponseFormat.PLAIN );
    }

    private void assertNotInPreferences( String key ) throws IOException
    {
        assertFalse( preferences.getString( PreferenceConstants.ASSISTAI_DEFINED_MODELS ).contains( key ) );
        assertFalse( Files.readString( preferencesFile.toPath() ).contains( key ), "nor in the file" );
    }

    private static ModelApiDescriptor model( String uid, String key )
    {
        return new ModelApiDescriptor( uid, "openai", "https://example.test/v1", key, 10, 30, "test-model", -1, false, true,
                ToolResponseFormat.PLAIN );
    }

    private static ILog log()
    {
        return Activator.getDefault().getLog();
    }
}
