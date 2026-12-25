package com.github.gradusnikov.eclipse.assistai.models;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.jobs.ILock;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jface.preference.IPersistentPreferenceStore;
import org.eclipse.jface.preference.IPreferenceStore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.gradusnikov.eclipse.assistai.chat.ChatPlugin;
import com.github.gradusnikov.eclipse.assistai.models.ApiKeyStore.ApiKeyStoreException;
import com.github.gradusnikov.eclipse.assistai.preferences.PreferenceConstants;
import com.google.common.collect.Iterables;

import jakarta.inject.Inject;

/**
 * The model definitions, kept as JSON in the preferences, and their API keys, kept in
 * secure storage (see {@link ApiKeyStore}).
 * <p>
 * A key found in the preferences is moved to secure storage whenever the definitions are
 * read, not only once: a tool that records and restores preferences, such as Oomph, can
 * write an old list back at any time. A key already in secure storage wins over one that
 * comes back that way, or that another workspace had for the same model and server. If
 * secure storage cannot be used, the key stays in the preferences and keeps working.
 */
@Creatable
public class ModelApiDescriptorRepository 
{
	/**
	 * Guards the list and its keys. A job lock, because secure storage may ask for the
	 * master password in the UI thread, which would hang if that thread waited on a monitor.
	 */
	private static final ILock LOCK = Job.getJobManager().newLock();

	private final ILog logger; 
	private final ApiKeyStore keys;

	@Inject
	public ModelApiDescriptorRepository( ILog logger )
	{
		this( logger, ApiKeyStore.shared() );
	}

	ModelApiDescriptorRepository( ILog logger, ApiKeyStore keys )
	{
		this.logger = Objects.requireNonNull( logger );
		this.keys = Objects.requireNonNull( keys );
	}
	public IPreferenceStore getPreferenceStore()
	{
	    return ChatPlugin.getDefault().getPreferenceStore();
	}
	
	/**
	 * @return the model definitions, without their API keys; the methods that return one
	 *         model include its key
	 */
	public List<ModelApiDescriptor> listModelApiDescriptors()
	{
        List<ModelApiDescriptor> models = load();
        models.replaceAll( model -> model.withApiKey( "" ) );
        return models;
	}
	
	public Optional<ModelApiDescriptor> findById( String modelId )
	{
		return load().stream().filter( model -> model.uid().equals(modelId) ).findAny().map( this::withStoredKey );
	}

	/**
	 * Moves the API keys that are still in the preferences to secure storage.
	 */
	public void migrateApiKeys()
	{
		load();
	}

	/**
	 * Reads the definitions, after moving the keys found in them to secure storage. A key
	 * that could not be moved is still in the result, and in the preferences.
	 */
	private List<ModelApiDescriptor> load()
	{
		LOCK.acquire();
		try
		{
			List<ModelApiDescriptor> models = new ArrayList<>(
					fromJson( getPreferenceStore().getString( PreferenceConstants.ASSISTAI_DEFINED_MODELS ) ) );
			if ( keys.isSuspended() )
			{
				return models;
			}
			int moved = 0;
			int different = 0;
			try
			{
				for ( int i = 0; i < models.size(); i++ )
				{
					ModelApiDescriptor model = models.get( i );
					if ( isBlank( model.apiKey() ) || isBlank( model.uid() ) )
					{
						continue;
					}
					// Read, not only looked up: a stored key that cannot be decrypted
					// must not cost the user the one in the preferences.
					String name = ApiKeyStore.nameOf( model );
					String stored = keys.has( name ) ? keys.get( name ) : "";
					if ( stored.isBlank() )
					{
						keys.put( name, model.apiKey() );
					}
					else if ( !stored.equals( model.apiKey() ) )
					{
						different++;
					}
					models.set( i, model.withApiKey( "" ) );
					moved++;
				}
			}
			catch ( ApiKeyStoreException e )
			{
				keys.suspend();
				logger.warn( "Model API keys stay in the preferences for now. " + e.getMessage(), e );
			}
			if ( moved > 0 )
			{
				write( models );
				logger.info( "Removed " + moved + " model API key(s) from the preferences; they are in secure storage."
						+ ( different > 0 ? " Of these, " + different + " differed from the stored key, which was kept." : "" ) );
			}
			return models;
		}
		finally
		{
			LOCK.release();
		}
	}

	private ModelApiDescriptor withStoredKey( ModelApiDescriptor model )
	{
		if ( isBlank( model.uid() ) )
		{
			return model;
		}
		String name = ApiKeyStore.nameOf( model );
		try
		{
			if ( !keys.has( name ) )
			{
				return model;
			}
			if ( !keys.isSuspended() )
			{
				ModelApiDescriptor complete = model.withApiKey( keys.get( name ) );
				keys.setUnread( name, false );
				return complete;
			}
		}
		catch ( ApiKeyStoreException e )
		{
			keys.suspend();
			logger.warn( "The API key of model '" + model.modelName() + "' is not available. " + e.getMessage()
					+ ". To try again, select the model in the preferences.", e );
		}
		keys.setUnread( name, true );
		return model;
	}

	private static boolean isBlank( String value )
	{
		return value == null || value.isBlank();
	}

	public int indexOf( String modelId )
	{
		var models = listModelApiDescriptors();
		return Iterables.indexOf( models, model -> model.uid().equals( modelId ) );
	}

	/**
	 * Adds or replaces a model. Its key goes to secure storage, for every workspace. A
	 * blank key removes the stored one, but only when the user saw that one: not when it
	 * could not be read, nor when the model now has another server.
	 *
	 * @throws IllegalStateException when the key cannot be stored; nothing is saved then
	 */
	public ModelApiDescriptor save( int selectedIndex, ModelApiDescriptor updatedModelStub )
	{
		LOCK.acquire();
		try
		{
			keys.resume();
			List<ModelApiDescriptor> storedDescriptors = load();
			boolean replace = selectedIndex >= 0 && selectedIndex < storedDescriptors.size();
			String uid = replace ? storedDescriptors.get( selectedIndex ).uid() : UUID.randomUUID().toString();
			ModelApiDescriptor updated = ModelApiDescriptor.copyWithUid( uid, updatedModelStub );
			String name = ApiKeyStore.nameOf( updated );
			// Not moved to secure storage, which cannot be used: other changes still save.
			String keyInPreferences = replace ? storedDescriptors.get( selectedIndex ).apiKey() : "";
			boolean keepInPreferences = !isBlank( keyInPreferences ) && keyInPreferences.equals( updated.apiKey() );
			if ( keepInPreferences )
			{
				keys.suspend();
			}
			else if ( !isBlank( updated.apiKey() ) )
			{
				if ( !keys.holds( name, updated.apiKey() ) )
				{
					keys.put( name, updated.apiKey() );
				}
				keys.setUnread( name, false );
			}
			else if ( replace && name.equals( ApiKeyStore.nameOf( storedDescriptors.get( selectedIndex ) ) )
					&& keys.has( name ) && !keys.isUnread( name ) )
			{
				keys.remove( name );
			}
			ModelApiDescriptor toStore = keepInPreferences ? updated : updated.withApiKey( "" );
			if ( replace )
			{
				storedDescriptors.set( selectedIndex, toStore );
			}
			else
			{
				storedDescriptors.add( toStore );
			}
			write( storedDescriptors );
			logger.info( "AI models updated" );
			return updated;
		}
		catch ( ApiKeyStoreException e )
		{
			throw new IllegalStateException( e.getMessage(), e );
		}
		finally
		{
			LOCK.release();
		}
	}
	
	/** Restores the predefined models. The stored keys stay: other workspaces use them. */
	public List<ModelApiDescriptor> setToDefault() 
	{
		LOCK.acquire();
		try
		{
			getPreferenceStore().setToDefault( PreferenceConstants.ASSISTAI_DEFINED_MODELS );
		}
		finally
		{
			LOCK.release();
		}
        return listModelApiDescriptors();
	}

	/** The model the user picked in the preferences: tries a locked secure storage again. */
	public Optional<ModelApiDescriptor> findByIndex(int selectedIndex) 
	{
		keys.resume();
		var models = load();
		if ( selectedIndex >= 0 && selectedIndex < models.size() )
		{
			return Optional.of( withStoredKey( models.get(selectedIndex) ) );
		}
		return Optional.empty();
	}

	/** Deletes a model from this workspace. Its stored key stays: others may use it. */
	public void delete(ModelApiDescriptor selected) 
	{
		LOCK.acquire();
		try
		{
			var models = load();
			if ( models.removeIf( model -> Objects.equals( model.uid(), selected.uid() ) ) )
			{
				write( models );
				logger.info( "AI models updated" );
			}
		}
		finally
		{
			LOCK.release();
		}
	}
	
	/** Writes the list to disk at once, so that a key that was moved is gone from there. */
	private void write( List<ModelApiDescriptor> models )
	{
        IPreferenceStore store = getPreferenceStore();
        store.setValue( PreferenceConstants.ASSISTAI_DEFINED_MODELS, toJson( models ) );
        if ( store instanceof IPersistentPreferenceStore persistent )
        {
            try
            {
                persistent.save();
            }
            catch ( IOException e )
            {
                logger.warn( "Could not write the model preferences to disk yet: " + e.getMessage(), e );
            }
        }
	}
	
	public ModelApiDescriptor getChatModelInUse()
	{
        String currentModel = getPreferenceStore().getString( PreferenceConstants.ASSISTAI_CHAT_MODEL );
        return findModelOrGetFirst( currentModel );
		
	}
	public ModelApiDescriptor getCompletionsModelInUse()
    {
        String currentModel = getPreferenceStore().getString( PreferenceConstants.ASSISTAI_COMPLETION_MODEL );
        if ( currentModel == null || currentModel.isBlank() )
        {
            return getChatModelInUse();
        }
        return findModelOrGetFirst( currentModel );        
    }
    private ModelApiDescriptor findModelOrGetFirst( String currentModel )
    {
        var models = load();
        return models.isEmpty() 
                    ? null 
                    : withStoredKey( models.stream().filter( model -> model.uid().equals( currentModel ) ).findAny()
                            .orElse( models.getFirst() ) );
    }
    public ModelApiDescriptor setChatModelInUse(String modelId) 
	{
	    getPreferenceStore().setValue(PreferenceConstants.ASSISTAI_CHAT_MODEL, modelId);
		return getChatModelInUse();
	}
    public ModelApiDescriptor setCompletionsModelInUse(String modelId) 
    {
        getPreferenceStore().setValue(PreferenceConstants.ASSISTAI_COMPLETION_MODEL, modelId);
        return getCompletionsModelInUse();
    }
	
	
    public static String toJson( ModelApiDescriptor ... descriptors )
    {
        var list = Arrays.asList( descriptors );
        return toJson( list );
    }

    public static List<ModelApiDescriptor> fromJson( String json )
    {
        ObjectMapper mapper = new ObjectMapper();
        try
        {
            List<ModelApiDescriptor> values = mapper.readValue( json.getBytes(), new TypeReference<List<ModelApiDescriptor>>()
            {
            } );
            return values;
        }
        catch ( IOException e )
        {
            throw new RuntimeException( e );
        }
    }

    public static String toJson( List<ModelApiDescriptor> list )
    {
        ObjectMapper mapper = new ObjectMapper();
        try
        {
            return mapper.writeValueAsString( list );
        }
        catch ( JsonProcessingException e )
        {
            throw new RuntimeException( e );
        }
    }
    public void initializeDefaultDescriptors( ModelApiDescriptor ...apiDescriptors )
    {
        var modelsJson = toJson( apiDescriptors );
        getPreferenceStore().setDefault( PreferenceConstants.ASSISTAI_DEFINED_MODELS, modelsJson );
        
    }
    public void initializeDefaultDescriptorInUse( ModelApiDescriptor descriptor )
    {
        getPreferenceStore().setDefault( PreferenceConstants.ASSISTAI_CHAT_MODEL, descriptor.uid() );
    }

}
