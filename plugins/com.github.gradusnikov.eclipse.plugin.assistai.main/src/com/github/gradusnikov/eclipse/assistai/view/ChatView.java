package com.github.gradusnikov.eclipse.assistai.view;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.e4.core.di.annotations.Optional;
import org.eclipse.e4.ui.di.Focus;
import org.eclipse.e4.ui.di.UIEventTopic;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.e4.ui.css.swt.theme.IThemeEngine;
import org.eclipse.jface.fieldassist.ContentProposalAdapter;
import org.eclipse.jface.fieldassist.IContentProposal;
import org.eclipse.jface.fieldassist.IContentProposalProvider;
import org.eclipse.jface.fieldassist.TextContentAdapter;
import org.eclipse.swt.SWT;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.BrowserFunction;
import org.eclipse.swt.browser.ProgressAdapter;
import org.eclipse.swt.browser.ProgressEvent;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.ImageTransfer;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.events.KeyAdapter;
import org.eclipse.swt.events.KeyEvent;
import org.eclipse.swt.events.MenuAdapter;
import org.eclipse.swt.events.MenuEvent;
import org.eclipse.swt.events.MouseAdapter;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.VerifyEvent;
import org.eclipse.swt.events.VerifyListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

import com.github.gradusnikov.eclipse.assistai.chat.Attachment;
import com.github.gradusnikov.eclipse.assistai.chat.Attachment.UiVisitor;
import com.github.gradusnikov.eclipse.assistai.chat.tools.AssistaiSharedFiles;
import com.github.gradusnikov.eclipse.assistai.chat.tools.AssistaiSharedFonts;
import com.github.gradusnikov.eclipse.assistai.chat.tools.AssistaiSharedImages;
import com.github.gradusnikov.eclipse.assistai.chat.ChatMessage;
import com.github.gradusnikov.eclipse.assistai.models.ModelApiDescriptor;
import com.github.gradusnikov.eclipse.assistai.prompt.ChatMessageUtilities;
import com.github.gradusnikov.eclipse.assistai.prompt.MarkdownParser;
import com.github.gradusnikov.eclipse.assistai.view.dnd.DropManager;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;

@Creatable
public class ChatView
{

    @Inject
    private UISynchronize        uiSync;
    
    @Inject
    private ILog                 logger;
    
    @Inject
    private ChatViewPresenter     presenter;
    
    @Inject
    private DropManager          dropManager;
    
    @Inject
    private AssistaiSharedImages sharedImages;
    
    @Inject
    private AssistaiSharedFiles  sharedFiles;
    
    @Inject
    private AssistaiSharedFonts sharedFonts;

    @SuppressWarnings("restriction")
	@Inject
    @Optional
    private IThemeEngine themeEngine;

    private Browser              browser;
    
    private Text                 inputArea;

    private ScrolledComposite    scrolledComposite;

    private Composite            imagesContainer;
    
	private ToolItem modelDropdownItem;
	
	private ToolBar  actionToolBar;

	private Menu modelMenu;
	
	private Map<String, String> autocompleteModel;
	
	private boolean autoScrollEnabled = true;
	
	private int notificationIdCounter = 0;

	
	public enum NotificationType {
		INFO, WARNING, ERROR
	}
    
    public ChatView()
    {
        autocompleteModel = new LinkedHashMap<>();
    }
    
    public void setAutocompleteModel( Map<String, String> map )
    {
        autocompleteModel.clear();
        autocompleteModel.putAll( map );
    }
    
    @Focus
    public void setFocus()
    {
        inputArea.setFocus();
        presenter.onViewVisible();
    }

    public void clearChatView()
    {
        uiSync.asyncExec( () -> initializeChatView( browser ) );
    }

    public void clearUserInput()
    {
        uiSync.asyncExec( () -> inputArea.setText( "" ) );
    }

    @PostConstruct
    public void createControls( Composite parent )
    {
        SashForm sashForm = new SashForm( parent, SWT.VERTICAL );
        sashForm.setLayoutData( new GridData( SWT.FILL, SWT.FILL, true, true ) );

        Composite browserContainer = new Composite( sashForm, SWT.NONE );
        browserContainer.setLayout( new FillLayout() );

        browser = createChatView( browserContainer );

        // Create the JavaScript-to-Java callback
        new CopyCodeFunction( browser, "eclipseFunc" );

        Composite controls = new Composite( sashForm, SWT.NONE );
        GridLayout controlsLayout = new GridLayout(1, false);
        controlsLayout.marginWidth = 5;
        controlsLayout.marginHeight = 5;
        controls.setLayout(controlsLayout);

        // Create attachments panel at the top
        Composite attachmentsPanel = createAttachmentsPanel( controls );
        attachmentsPanel.setLayoutData( new GridData( SWT.FILL, SWT.FILL, true, false) );
        
        // Create input area with attachment button
        Composite inputContainer = new Composite(controls, SWT.NONE);
        GridLayout inputLayout = new GridLayout(2, false);
        inputLayout.marginWidth = 0;
        inputLayout.marginHeight = 0;
        inputLayout.horizontalSpacing = 5;
        inputContainer.setLayout(inputLayout);
        inputContainer.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        
        // Create the text input area
        inputArea = createUserInput(inputContainer);
        inputArea.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        setupAutocomplete( inputArea );
        
        
        // Create button bar at the bottom with model selector on left, action buttons on right
        Composite buttonBar = new Composite(controls, SWT.NONE);
        GridLayout buttonBarLayout = new GridLayout(2, false);
        buttonBarLayout.marginHeight = 0;
        buttonBarLayout.marginWidth = 0;
        buttonBar.setLayout(buttonBarLayout);
        buttonBar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        
        // Left side: Model selector
        
        // Right side: Action buttons - Use ToolBar instead of Composite
        actionToolBar = new ToolBar(buttonBar, SWT.FLAT | SWT.RIGHT);
        actionToolBar.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, true, false));
        
        // Add toolbar items instead of buttons
        modelDropdownItem = createModelSelectorComposite(actionToolBar);
        createHistoryToolItem(actionToolBar);
        createAttachmentToolItem(actionToolBar);
        createReplayToolItem(actionToolBar);
        createClearChatToolItem(actionToolBar);
        createStopToolItem(actionToolBar);
        createSendToolItem(actionToolBar);

        // Sets the initial weight ratio: 75% browser, 25% controls
        sashForm.setWeights( new int[] { 70, 30 } );

        // Enable DnD for the controls below the chat view
        dropManager.registerDropTarget( controls );

        clearAttachments();
    }

    public void setupAutocomplete(Text textField) {
        // Create a custom content proposal provider that filters commands starting with "/"
        IContentProposalProvider proposalProvider = new IContentProposalProvider() {
            @Override
            public IContentProposal[] getProposals(String contents, int position) {
                // Check if we're working with a command (starts with /)
                if (contents.startsWith("/")) {
                    String prefix = contents.substring(1); // Remove the / for matching
                    
                    // Get matching commands from your repository
                    List<String> matchingCommands = autocompleteModel.keySet()
                                                                     .stream()
                                                                     .filter( s -> s.startsWith( prefix ) )
                                                                     .collect( Collectors.toList() );
                    
                    // Convert to IContentProposal objects
                    return matchingCommands.stream()
                            .map(cmd -> new CommandContentProposal(cmd))
                            .toArray(IContentProposal[]::new);
                }
                return new IContentProposal[0];
            }
        };
        
        // Create the ContentProposalAdapter with null keystroke (we'll handle Tab manually)
        ContentProposalAdapter adapter = new ContentProposalAdapter(
                textField,                 // The control to add autocomplete to
                new TextContentAdapter(),  // Adapter to apply proposals to the text field
                proposalProvider,          // Our custom proposal provider
                null,                      // No key activation - we'll handle Tab manually
                null);                     // No auto-activation characters
        
        // Configure the adapter behavior
        adapter.setProposalAcceptanceStyle(ContentProposalAdapter.PROPOSAL_REPLACE);
        adapter.setPopupSize(new Point(300, 200)); // Set popup size
        
        // Add a listener to handle Tab key for showing proposals
        textField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.keyCode == SWT.TAB && textField.getText().startsWith("/")) {
                    // Show the content proposal popup
                    adapter.openProposalPopup();
                    e.doit = false; // Consume the event to prevent tab focus change
                }
            }
        });
        
        // Add a verify listener to handle Tab when typing (optional)
        textField.addVerifyListener(new VerifyListener() {
            @Override
            public void verifyText(VerifyEvent e) {
                // If Tab is pressed and there's a single match, apply it directly
                if (e.character == SWT.TAB && textField.getText().startsWith("/")) {
                    e.doit = false; // Prevent the tab character from being inserted
                    
                    // This will be handled by the KeyListener above
                }
            }
        });
    }


    // Custom content proposal implementation
    class CommandContentProposal implements IContentProposal {
        private String command;
        
        public CommandContentProposal(String command) {
            this.command = command;
        }
        
        @Override
        public String getContent() {
            return "/" + command;  // Add the slash prefix back
        }
        
        @Override
        public int getCursorPosition() {
            return getContent().length();  // Place cursor at the end
        }
        
        @Override
        public String getLabel() {
            return "/" + command;  // What's shown in the dropdown
        }
        
        @Override
        public String getDescription() {
            return autocompleteModel.get( command );
        }
    }

    private Composite createAttachmentsPanel( Composite parent )
    {
        Composite attachmentsPanel = new Composite( parent, SWT.NONE );
        attachmentsPanel.setLayout( new GridLayout( 1, false ) ); // One column

        scrolledComposite = new ScrolledComposite( attachmentsPanel, SWT.H_SCROLL | SWT.V_SCROLL );
        GridData scrolledData = new GridData( SWT.FILL, SWT.FILL, true, false );
        scrolledData.heightHint = 0; // Initially hidden
        scrolledComposite.setLayoutData( scrolledData );
        scrolledComposite.setExpandHorizontal( true );
        scrolledComposite.setExpandVertical( true );

        imagesContainer = new Composite( scrolledComposite, SWT.NONE );
        RowLayout rowLayout = new RowLayout( SWT.HORIZONTAL );
        rowLayout.spacing = 8;
        rowLayout.marginTop = 4;
        rowLayout.marginBottom = 4;
        rowLayout.marginLeft = 4;
        rowLayout.marginRight = 4;
        rowLayout.wrap = true;
        imagesContainer.setLayout( rowLayout );

        scrolledComposite.setContent( imagesContainer );
        scrolledComposite.setMinSize( imagesContainer.computeSize( SWT.DEFAULT, SWT.DEFAULT ) );

        // Add key listener to imagesContainer for DELETE key
        imagesContainer.addKeyListener( new KeyAdapter()
        {
            @Override
            public void keyPressed( KeyEvent e )
            {
                if ( e.keyCode == SWT.DEL || e.keyCode == SWT.BS )
                {
                    // Collect indices of all selected thumbnails (in reverse order for safe removal)
                    java.util.List<Integer> selectedIndices = new java.util.ArrayList<>();
                    for ( var child : imagesContainer.getChildren() )
                    {
                        if ( child instanceof Label )
                        {
                            Boolean selected = (Boolean) child.getData( "selected" );
                            if ( selected != null && selected )
                            {
                                Integer index = (Integer) child.getData( "attachmentIndex" );
                                if ( index != null )
                                {
                                    selectedIndices.add( index );
                                }
                            }
                        }
                    }
                    
                    // Sort in reverse order so we remove from highest index first
                    selectedIndices.sort( java.util.Collections.reverseOrder() );
                    
                    // Remove all selected attachments
                    for ( int index : selectedIndices )
                    {
                        presenter.onRemoveAttachment( index );
                    }
                }
            }
        } );

        return attachmentsPanel;
    }

    /**
     * Creates a toolbar item that allows the user to add image attachments to their message.
     * 
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createAttachmentToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);
        
        try 
        {
            // Use a suitable icon for attachments - using the add/import icon
            Image attachIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_OBJ_ADD);
            item.setImage(attachIcon);
        } 
        catch (Exception e) 
        {
            logger.error(e.getMessage(), e);
        }
        
        item.setToolTipText("Add image attachment");
        
        // Add click handler to open file dialog
        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                presenter.onAddAttachment();
            }
        });
        
        return item;
    }
    
    /**
     * Creates a toolbar item that allows the user to send the message.
     * 
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createSendToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);
        
        try {
            // Use the forward/send icon
            Image sendIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_TOOL_FORWARD);
            item.setImage(sendIcon);
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }
        
        item.setToolTipText("Send message (Ctrl+Enter)");
        
        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                String text = inputArea.getText().trim();
                if (!text.isEmpty()) {
                    presenter.onSendUserMessage(text);
                }
            }
        });
        
        return item;
    }
    
    /**
     * Creates a toolbar item that opens the chat history dialog.
     *
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createHistoryToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);

        try {
            // Use the back arrow icon to suggest "previous conversations"
            Image historyIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_TOOL_BACK);
            item.setImage(historyIcon);
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }

        item.setToolTipText("Chat history");

        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                presenter.onShowHistory();
            }
        });

        return item;
    }

    /**
     * Creates a toolbar item that allows the user to replay the last conversation
     * using a different model.
     * 
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createReplayToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);
        
        try {
            // Use the REDO icon for replay
            Image replayIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_TOOL_REDO);
            item.setImage(replayIcon);
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }
        
        item.setToolTipText("Regenerate response");
        
        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                presenter.onReplayLastMessage();
            }
        });
        
        return item;
    }
    
    /**
     * Creates a toolbar item that allows the user to clear the conversation.
     * 
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createClearChatToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);
        try {
            // Use the erase/clear icon
            Image clearIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_ETOOL_CLEAR);
            item.setImage(clearIcon);
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
        }
        item.setToolTipText("Clear conversation");
        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                presenter.onClear();
            }
        });
        return item;
    }
    
    /**
     * Creates a toolbar item that allows the user to stop the generation.
     * 
     * @param toolbar The parent toolbar
     * @return The created toolbar item
     */
    private ToolItem createStopToolItem(ToolBar toolbar) {
        ToolItem item = new ToolItem(toolbar, SWT.PUSH);

        // Use the built-in 'IMG_ELCL_STOP' icon
        Image stopIcon = PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_ELCL_STOP);
        item.setImage(stopIcon);
        item.setToolTipText("Stop generation");

        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                presenter.onStop();
            }
        });
        return item;
    }
    
    
    /**
     * Creates a model selector composite with model icon, name, and dropdown button
     * 
     * @param parent The parent composite
     * @return The created composite containing the model selector
     */
    private ToolItem createModelSelectorComposite(ToolBar modelToolBar) {
        // Create a dropdown tool item
        ToolItem modelDropdownItem = new ToolItem(modelToolBar, SWT.DROP_DOWN);
        
        modelDropdownItem.setImage( sharedImages.getImage("assistai-16") );
        // Set initial text for the model
        modelDropdownItem.setText("Undefined");
        modelDropdownItem.setToolTipText("Select AI Model");
        
        return modelDropdownItem;
    }
    
    
    
    private Text createUserInput( Composite parent )
    {
        Text inputArea = new Text( parent, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL );
        
        // Set a prompt message
        inputArea.setMessage("Type a message or question here... (Press Ctrl+Enter to send)");
        
        // Add a key listener to handle Ctrl+Enter to send the message
        inputArea.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.keyCode == SWT.CR && (e.stateMask & SWT.CTRL) != 0) {
                    e.doit = false; // Prevent default behavior
                    // Only send if there's actual text to send
                    String text = inputArea.getText().trim();
                    if (!text.isEmpty()) {
                        presenter.onSendUserMessage( text );
                    }
                }
            }
        });
        
        createCustomMenu( inputArea );
        return inputArea;
    }

    /**
     * Dynamically creates and assigns a custom context menu to the input area.
     * <p>
     * This method constructs a context menu with "Cut", "Copy", and "Paste"
     * actions for the text input area. The "Paste" action is conditionally
     * enabled based on the current content of the clipboard: it's enabled if
     * the clipboard contains either text or image data. When triggered, the
     * "Paste" action checks the clipboard content type and handles it
     * accordingly - pasting text directly into the input area or invoking a
     * custom handler for image data.
     *
     * @param inputArea
     *            The Text widget to which the custom context menu will be
     *            attached.
     */
    private void createCustomMenu( Text inputArea )
    {
        Menu menu = new Menu( inputArea );
        inputArea.setMenu( menu );
        menu.addMenuListener( new MenuAdapter()
        {
            @Override
            public void menuShown( MenuEvent e )
            {
                // Dynamically adjust the context menu
                MenuItem[] items = menu.getItems();
                for ( MenuItem item : items )
                {
                    item.dispose();
                }
                // Add Cut, Copy, Paste items
                addMenuItem( menu, "Cut", () -> inputArea.cut() );
                addMenuItem( menu, "Copy", () -> inputArea.copy() );
                MenuItem pasteItem = addMenuItem( menu, "Paste", () -> handlePasteOperation() );
                // Enable or disable paste based on clipboard content
                Clipboard clipboard = new Clipboard( Display.getCurrent() );
                boolean enablePaste = clipboard.getContents( TextTransfer.getInstance() ) != null
                        || clipboard.getContents( ImageTransfer.getInstance() ) != null;
                pasteItem.setEnabled( enablePaste );
                clipboard.dispose();
            }
        } );
    }

    private MenuItem addMenuItem( Menu parent, String text, Runnable action )
    {
        MenuItem item = new MenuItem( parent, SWT.NONE );
        item.setText( text );
        item.addListener( SWT.Selection, e -> action.run() );
        return item;
    }

    private void handlePasteOperation()
    {
        Clipboard clipboard = new Clipboard( Display.getCurrent() );

        if ( clipboard.getContents( ImageTransfer.getInstance() ) != null )
        {
            ImageData imageData = (ImageData) clipboard.getContents( ImageTransfer.getInstance() );
            presenter.onAttachmentAdded( imageData );
        }
        else
        {
            String textData = (String) clipboard.getContents( TextTransfer.getInstance() );
            if ( textData != null )
            {
                inputArea.insert( textData ); // Manually insert text at the
                                              // current caret position
            }

        }
    }

    private Browser createChatView( Composite parent )
    {
        Browser browser = new Browser( parent, SWT.EDGE );
        initializeChatView( browser );
        initializeFunctions( browser );
        return browser;
    }

    private void initializeFunctions( Browser browser )
    {
        new CopyCodeFunction( browser, "eclipseCopyCode" );
        new ApplyPatchFunction( browser, "eclipseApplyPatch" );
        new DiffCodeFunction( browser, "eclipseDiffCode" );
        new InsertCodeFunction( browser, "eclipseInsertCode" );
        new NewFileFunction( browser, "eclipseNewFile" );
        new ScrollInteractionFunction( browser, "eclipseScrollInteraction" );
        new RemoveMessageFunction( browser, "eclipseRemoveMessage" );
    }

    private void initializeChatView( Browser browser )
    {
        String htmlTemplate = """
                <!DOCTYPE html>
                <html>
                    <style id="theme-css">${css}</style>
                    <style>${fonts}</style>
                    <script>${js}</script>
                    <body>
                            <div id="notification-container"></div>
                            <div id="content">
                            </div>
                    </body>
                </html>
                """;

        String js    = loadJavaScripts();
        String css   = loadCss();
        String fonts = loadFonts();
        htmlTemplate = htmlTemplate.replace( "${css}", css )
                                   .replace( "${fonts}", fonts )
                                   .replace( "${js}", js );

        // Initialize the browser with base HTML and CSS
        browser.setText( htmlTemplate );
    }



    private String loadFonts()
    {
        return sharedFonts.loadFontsCss();
    }


    /**
     * Loads the CSS files for the ChatGPTViewPart component.
     *
     * @return A concatenated string containing the content of the loaded CSS
     *         files.
     */
    private String loadCss()
    {
        boolean dark = isDarkTheme();
        String[] cssFiles = dark
                ? new String[] { "textview.css", "dark.min.css", "fa6.all.min.css", "katex.min.css" }
                : new String[] { "textview-light.css", "light.min.css", "fa6.all.min.css", "katex.min.css" };
        var cssContent = Arrays.stream( cssFiles )
                               .map( file -> "css/" + file)
                               .map( sharedFiles::readFile )
                               .collect( Collectors.joining( "\n" ) );
        return cssContent;
    }

    @SuppressWarnings("restriction")
	private boolean isDarkTheme()
    {
        if ( themeEngine != null && themeEngine.getActiveTheme() != null )
        {
            return themeEngine.getActiveTheme().getId().toLowerCase().contains( "dark" );
        }
        return true;
    }

    private void applyThemeCss()
    {
        if ( browser == null || browser.isDisposed() )
        {
            return;
        }
        String css = loadCss();
        String base64Css = java.util.Base64.getEncoder().encodeToString( css.getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
        browser.execute( "document.getElementById('theme-css').textContent = atob('" + base64Css + "');" );
    }

    @Inject
    @Optional
    void onThemeChanged( @UIEventTopic("org/eclipse/e4/ui/css/swt/theme/ThemeManager/THEME_CHANGED") Object event )
    {
        uiSync.asyncExec( () -> applyThemeCss() );
    }

    /**
     * Loads the JavaScript files for the ChatGPTViewPart component.
     *
     * @return A concatenated string containing the content of the loaded
     *         JavaScript files.
     */
    private String loadJavaScripts()
    {
        String[] jsFiles = { "highlight.min.js", "textview.js", "katex.min.js" };
        
        var jsContent = Arrays.stream( jsFiles )
                              .map( file -> "js/" + file)
                              .map( sharedFiles::readFile )
                              .collect( Collectors.joining( "\n\n" ) );
        return jsContent;
    }

    public void setMessageHtml( String messageId, String messageBody )
    {
        uiSync.asyncExec( () -> {
            MarkdownParser parser = new MarkdownParser( messageBody );

            String fixedHtml = escapeHtmlQuotes( fixLineBreaks( parser.parseToHtml() ) );
            // inject and highlight html message
            browser.execute( "var target = document.getElementById(\"message-content-" + messageId + "\") || document.getElementById(\"message-" + messageId + "\"); if (target) { target.innerHTML = '" + fixedHtml + "'; } renderCode();" );
            // Scroll down only if auto-scroll is enabled
            if ( autoScrollEnabled )
            {
                browser.execute( "window.scrollTo(0, document.body.scrollHeight);" );
            }
        } );
    }

    /**
     * Replaces newline characters with line break escape sequences in the given
     * string.
     *
     * @param html
     *            The input string containing newline characters.
     * @return A string with newline characters replaced by line break escape
     *         sequences.
     */
    private String fixLineBreaks( String html )
    {
        return html.replace( "\n", "\\n" ).replace( "\r", "" );
    }

    /**
     * Escapes HTML quotation marks in the given string.
     * 
     * @param html
     *            The input string containing HTML.
     * @return A string with escaped quotation marks for proper HTML handling.
     */
    private String escapeHtmlQuotes( String html )
    {
        return html.replace( "\"", "\\\"" ).replace( "'", "\\'" );
    }

    public void appendMessage( String messageId, String role )
    {
        //
        String cssClass = "user".equals( role ) ? "chat-bubble me" : "chat-bubble you";
        uiSync.asyncExec( () -> {
            browser.execute( """
                    var node = document.createElement("div");
                    node.setAttribute("id", "message-${id}");
                    node.setAttribute("class", "${cssClass}");
                    
                    var toolbar = document.createElement('div');
                    toolbar.setAttribute('class', 'message-toolbar');
                    
                    var trash = document.createElement('i');
                    trash.setAttribute('class', 'fa-solid fa-trash');
                    trash.onclick = function() { window.eclipseRemoveMessage('${id}'); };
                    
                    toolbar.appendChild(trash);
                    
                    var content = document.createElement('div');
                    content.setAttribute('id', 'message-content-${id}');
                    
                    node.appendChild(toolbar);
                    node.appendChild(content);
                    
                    document.getElementById("content").appendChild(node);
                    	""".replace( "${id}", messageId ).replace( "${cssClass}", cssClass ) );
            // Scroll down only if auto-scroll is enabled
            if ( autoScrollEnabled )
            {
                browser.execute( "window.scrollTo(0, document.body.scrollHeight);" );
            }
        } );
    }

	
	// Add a method to hide the tool use message
	public void hideMessage(String messageId) 
	{
	    uiSync.asyncExec(() -> {
	        browser.execute("""
	                var node = document.getElementById("message-${id}");
	                if(node) {
	                    node.classList.add("hidden");
	                }
	                """.replace("${id}", messageId));
	    });
	}


	public void removeMessage( String messageId )
    {
	    uiSync.asyncExec(() -> {
	        browser.execute("""
	                var node = document.getElementById("message-${id}");
	                if(node) {
	                    node.remove();
	                }
	                """.replace("${id}", messageId));
	    });
    }

    public void clearAttachments()
    {
        setAttachments( Collections.emptyList() );
    }

    public void setAttachments( List<Attachment> attachments )
    {
        uiSync.asyncExec( () -> {
            // Dispose of existing children to avoid memory leaks and remove old
            // images
            for ( var child : imagesContainer.getChildren() )
            {
                child.dispose();
            }

            imagesContainer.setLayout( new RowLayout( SWT.HORIZONTAL ) );
            RowLayout rowLayout = (RowLayout) imagesContainer.getLayout();
            rowLayout.spacing = 8;
            rowLayout.marginTop = 4;
            rowLayout.marginBottom = 4;
            rowLayout.marginLeft = 4;
            rowLayout.marginRight = 4;
//            rowLayout.wrap = true;
//            rowLayout.center = true;  // Center items vertically
//            rowLayout.pack = false;   // Don't pack - use available space
//            rowLayout.justify = true; // Justify items horizontally

            if ( attachments.isEmpty() )
            {
                scrolledComposite.setVisible( false );
                ( (GridData) scrolledComposite.getLayoutData() ).heightHint = 0;
            }
            else
            {
                AttachmentVisitor attachmentVisitor = new AttachmentVisitor();

                // There are images to display, add them to the imagesContainer
                for ( var attachment : attachments )
                {
                    attachment.accept( attachmentVisitor );
                }
                scrolledComposite.setVisible( true );
                
                // Calculate optimal height based on content (max 2 rows of thumbnails)
                int thumbnailSize = 96; // Square thumbnail size
                int spacing = 8;
                int margin = 8; // top + bottom margin
                int maxHeight = (thumbnailSize + spacing) * 2 + margin;
                
                Point size = imagesContainer.computeSize( SWT.DEFAULT, SWT.DEFAULT );
                imagesContainer.setSize( size );
                scrolledComposite.setMinSize( size );
                
                ( (GridData) scrolledComposite.getLayoutData() ).heightHint = Math.min( size.y + margin, maxHeight );
            }
            // Refresh the layout
            updateLayout( imagesContainer );
        } );
    }

    public void setAvailableModels(List<ModelApiDescriptor> availableModels, String selected ) 
    {
    	uiSync.asyncExec( () -> {
        	// update menu button with model name and icon
        	availableModels.stream()
        				   .filter( model -> model.uid().equals(selected) )
        				   .map( model -> new ModelApiDescriptorDecorator(model, selected))
        				   .findFirst()
        				   .ifPresent( model -> {
        					   uiSync.asyncExec( () -> {
        						   modelDropdownItem.setText( model.getDisplayName() );
        						   modelDropdownItem.setImage( model.getDisplayIcon() );
        						   updateLayout( actionToolBar );
        					   });
        				   });
    		
    	});
    	// clean previous
    	if ( Objects.nonNull(modelMenu) )
    	{
    		Menu oldMenu = modelMenu;
    		Stream.of( modelMenu.getListeners(SWT.Selection) ).forEach( l -> oldMenu.removeListener(SWT.Selection, l) );
    		oldMenu.dispose();
    	}
    	// Re-create the dropdown menu
        modelMenu = new Menu(actionToolBar.getShell(), SWT.POP_UP);
        
        // Add selection listener to handle dropdown arrow clicks
        modelDropdownItem.addListener(SWT.Selection, event -> {
            // Check if the dropdown arrow was clicked
            if (event.detail == SWT.ARROW) 
            {
                // Position the menu below the tool item
                Rectangle rect = modelDropdownItem.getBounds();
                Point pt = new Point(rect.x, rect.y + rect.height);
                pt = actionToolBar.toDisplay(pt);
                
                // Rebuild the menu each time to ensure it reflects current state
                for (MenuItem item : modelMenu.getItems()) 
                {
                    item.dispose();
                }
                
                availableModels.stream()
                				.map( model -> new ModelApiDescriptorDecorator(model, selected) )
                				.forEach( model -> createModelMenuItem(modelMenu, model) );
                modelMenu.setLocation(pt.x, pt.y);
                modelMenu.setVisible(true);
            } 
            else 
            {
                // Main part of button was clicked
            }
        });		
	}

	private void createModelMenuItem(final Menu modelMenu, ModelApiDescriptorDecorator model ) 
	{
		MenuItem menuItem = new MenuItem(modelMenu, SWT.CHECK);
		menuItem.setText(model.getDisplayName());
		menuItem.setSelection(model.isSelected());
		menuItem.addSelectionListener( new SelectionAdapter() {
		    @Override
		    public void widgetSelected(SelectionEvent e) {
		    	presenter.onChatModelSelected(model.getModelId());
		    }
		});
	}

	public void updateLayout( Composite composite )
	{
	    if ( composite != null )
	    {
	        composite.layout();
	        updateLayout( composite.getParent() );
	    }
	}


	public void setInputEnabled( boolean enabled )
	{
	    uiSync.asyncExec( () -> {
	        inputArea.setEnabled( enabled );
	        if ( enabled ) {
	            // Restore focus after a small delay to ensure browser operations complete
	            Display.getCurrent().timerExec( 100, () -> {
	                if ( !inputArea.isDisposed() ) {
	                    inputArea.setFocus();
	                }
	            } );
	        }
	    } );
	}

	private class AttachmentVisitor implements UiVisitor
    {
        private static final int THUMBNAIL_SIZE = 96;
        private static final int BORDER_WIDTH = 2;

        @Override
        public void add( ImageData preview, String caption )
        {
            Display display = Display.getCurrent();
            
            // Create the thumbnail image with border baked in
            Image thumbnailImage = createThumbnailWithBorder( preview, display, false );
            Image selectedThumbnailImage = createThumbnailWithBorder( preview, display, true );
            
            // Track selection state
            final boolean[] isSelected = { false };
            
            // Create a simple Label for the thumbnail
            Label imageLabel = new Label( imagesContainer, SWT.NONE );
            imageLabel.setImage( thumbnailImage );
            
            // Store attachment index
            int attachmentIndex = imagesContainer.getChildren().length - 1;
            imageLabel.setData( "attachmentIndex", attachmentIndex );
            imageLabel.setData( "selected", false );
            imageLabel.setData( "normalImage", thumbnailImage );
            imageLabel.setData( "selectedImage", selectedThumbnailImage );
            
            if ( caption != null )
            {
                imageLabel.setToolTipText( caption );
            }
            
            // Mouse click for selection (supports multi-select with Ctrl)
            imageLabel.addMouseListener( new MouseAdapter()
            {
                @Override
                public void mouseUp( MouseEvent e )
                {
                    boolean ctrlPressed = (e.stateMask & SWT.CTRL) != 0;
                    
                    if ( !ctrlPressed )
                    {
                        // Without Ctrl, deselect all other thumbnails first
                        for ( var child : imagesContainer.getChildren() )
                        {
                            if ( child instanceof Label && child != imageLabel )
                            {
                                Boolean wasSelected = (Boolean) child.getData( "selected" );
                                if ( wasSelected != null && wasSelected )
                                {
                                    child.setData( "selected", false );
                                    ((Label) child).setImage( (Image) child.getData( "normalImage" ) );
                                }
                            }
                        }
                    }
                    
                    // Toggle selection on this thumbnail
                    isSelected[0] = !isSelected[0];
                    imageLabel.setData( "selected", isSelected[0] );
                    imageLabel.setImage( isSelected[0] ? selectedThumbnailImage : thumbnailImage );
                    
                    // Set focus to the container to receive key events
                    imagesContainer.setFocus();
                }
            } );
            
            // Dispose resources when label is disposed
            imageLabel.addDisposeListener( e -> {
                if ( thumbnailImage != null && !thumbnailImage.isDisposed() )
                {
                    thumbnailImage.dispose();
                }
                if ( selectedThumbnailImage != null && !selectedThumbnailImage.isDisposed() )
                {
                    selectedThumbnailImage.dispose();
                }
            } );
        }
        
        /**
         * Creates a thumbnail image with border baked in, using high-quality scaling.
         */
        private Image createThumbnailWithBorder( ImageData sourceData, Display display, boolean selected )
        {
            int borderWidth = selected ? 3 : BORDER_WIDTH;
            Color borderColor = selected ? new Color( display, 0, 120, 215 ) : new Color( display, 128, 128, 128 );
            Color bgColor = imagesContainer.getBackground();
            
            // Create the final image
            Image result = new Image( display, THUMBNAIL_SIZE, THUMBNAIL_SIZE );
            GC gc = new GC( result );
            
            try
            {
                // Enable high-quality rendering
                gc.setAntialias( SWT.ON );
                gc.setInterpolation( SWT.HIGH );
                gc.setAdvanced( true );
                
                // Fill with parent background
                gc.setBackground( bgColor );
                gc.fillRectangle( 0, 0, THUMBNAIL_SIZE, THUMBNAIL_SIZE );
                
                // Draw border
                gc.setBackground( borderColor );
                gc.fillRectangle( 0, 0, THUMBNAIL_SIZE, THUMBNAIL_SIZE );
                
                // Calculate inner area
                int innerSize = THUMBNAIL_SIZE - borderWidth * 2;
                
                if ( sourceData != null )
                {
                    // Center crop coordinates
                    int srcWidth = sourceData.width;
                    int srcHeight = sourceData.height;
                    int cropSize = Math.min( srcWidth, srcHeight );
                    int cropX = (srcWidth - cropSize) / 2;
                    int cropY = (srcHeight - cropSize) / 2;
                    
                    // Create source image
                    Image sourceImage = new Image( display, sourceData );
                    
                    // Draw scaled image in the inner area
                    gc.drawImage( sourceImage, 
                            cropX, cropY, cropSize, cropSize,  // source rectangle (center crop)
                            borderWidth, borderWidth, innerSize, innerSize );  // destination rectangle
                    
                    sourceImage.dispose();
                }
                else
                {
                    // No image - fill inner area with dark grey
                    Color fillColor = new Color( display, 60, 60, 60 );
                    gc.setBackground( fillColor );
                    gc.fillRectangle( borderWidth, borderWidth, innerSize, innerSize );
                    fillColor.dispose();
                }
            }
            finally
            {
                gc.dispose();
                borderColor.dispose();
            }
            
            return result;
        }
    }

    private class ModelApiDescriptorDecorator
	{
		private final ModelApiDescriptor descriptor;
		private final String selectedUid;
		public ModelApiDescriptorDecorator( ModelApiDescriptor descriptor, String selectedUid )
		{
			this.descriptor = descriptor;
			this.selectedUid = selectedUid;
		}
		public String getDisplayName()
		{
			return StringUtils.abbreviate( descriptor.modelName(), 20);
		}
		public Image getDisplayIcon()
		{
			return switch( descriptor.apiUrl() ) {
				case String s when s.contains( "anthropic" ) -> sharedImages.getImage("claude-ai-icon-16");
				case String s when s.contains( "openai" ) -> sharedImages.getImage("chatgpt-icon-16");
				case String s when s.contains( "grok" ) || s.contains( "x.ai" ) -> sharedImages.getImage("grok-icon-16");
				case String s when s.contains( "google" ) -> sharedImages.getImage("google-gemini-icon-16");
				case String s when s.contains( "deepseek" ) -> sharedImages.getImage("deepseek-logo-icon-16");
				default -> sharedImages.getImage("assistai-16");
			};
			
		}
		public String getModelId()
		{
			return descriptor.uid();
		}
		public boolean isSelected() {
			return descriptor.uid().equals(selectedUid);
		}
	}

	/**
     * This function establishes a JavaScript-to-Java callback for the browser,
     * allowing the IDE to copy code. It is invoked from JavaScript when the
     * user interacts with the chat view to copy a code block.
     */
    private class CopyCodeFunction extends BrowserFunction
    {
        public CopyCodeFunction( Browser browser, String name )
        {
            super( browser, name );
        }

        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof String )
            {
                String codeBlock = (String) arguments[0];
                presenter.onCopyCode( codeBlock );
            }
            return null;
        }
    }
    
    /**
     * This function establishes a JavaScript-to-Java callback for the browser,
     * allowing the IDE to copy code. It is invoked from JavaScript when the
     * user interacts with the chat view to copy a code block.
     */
    private class ApplyPatchFunction extends BrowserFunction
    {
        public ApplyPatchFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof String )
            {
                String codeBlock = (String) arguments[0];
                presenter.onApplyPatch( codeBlock );
            }
            return null;
        }
    }
    private class InsertCodeFunction extends BrowserFunction
    {
        public InsertCodeFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof String )
            {
                String codeBlock = (String) arguments[0];
                presenter.onInsertCode( codeBlock );
            }
            return null;
        }
    }
    private class DiffCodeFunction extends BrowserFunction
    {
        public DiffCodeFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof String )
            {
                String codeBlock = (String) arguments[0];
                presenter.onDiffCode( codeBlock );
            }
            return null;
        }
    }
    private class NewFileFunction extends BrowserFunction
    {
        public NewFileFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && Arrays.stream( arguments ).allMatch( s -> s instanceof String ) )
            {
                String codeBlock = (String) arguments[0];
                String lang      = (String) arguments[1];
                presenter.onNewFile( codeBlock, lang );
            }
            return null;
        }
    }
    
    /**
     * This function establishes a JavaScript-to-Java callback for the browser,
     * allowing the browser to notify Java when the user scrolls. It is invoked 
     * from JavaScript when the scroll position changes.
     */
    private class RemoveMessageFunction extends BrowserFunction
    {
        public RemoveMessageFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof String )
            {
                String messageId = (String) arguments[0];
                presenter.onRemoveMessage( messageId );
            }
            return null;
        }
    }
    
    private class ScrollInteractionFunction extends BrowserFunction
    {
        public ScrollInteractionFunction( Browser browser, String name )
        {
            super( browser, name );
        }
        @Override
        public Object function( Object[] arguments )
        {
            if ( arguments.length > 0 && arguments[0] instanceof Boolean )
            {
                autoScrollEnabled = (Boolean) arguments[0];
            }
            return null;
        }
    }

	/**
	 * Shows a notification bar at the top of the browser window.
	 * Multiple notifications can be displayed simultaneously and will stack vertically.
	 * Each notification includes an icon, message, and close button.
	 * 
	 * Example usage:
	 * <pre>
	 * // Show an info notification for 5 seconds
	 * showNotification("Operation completed successfully", 5000, NotificationType.INFO);
	 * 
	 * // Show a warning that stays until manually closed
	 * showNotification("Please check your settings", 0, NotificationType.WARNING);
	 * 
	 * // Show an error for 10 seconds
	 * showNotification("Failed to connect to server", 10000, NotificationType.ERROR);
	 * </pre>
	 * 
	 * @param message The notification message to display
	 * @param duration The duration to show the notification
	 * @param type The type of notification (INFO, WARNING, ERROR)
	 */
	public void showNotification(String message, Duration duration, NotificationType type) {
	    uiSync.asyncExec(() -> {
	        String notificationId = "notification-" + (notificationIdCounter++);
	        
	        // Determine icon and color based on type
	        String icon, bgColor, textColor;
	        switch (type) {
	            case INFO:
	                icon = "fa-solid fa-circle-info";
	                bgColor = "#1f6feb";
	                textColor = "#ffffff";
	                break;
	            case WARNING:
	                icon = "fa-solid fa-triangle-exclamation";
	                bgColor = "#d29922";
	                textColor = "#000000";
	                break;
	            case ERROR:
	                icon = "fa-solid fa-circle-xmark";
	                bgColor = "#da3633";
	                textColor = "#ffffff";
	                break;
	            default:
	                icon = "fa-solid fa-circle-info";
	                bgColor = "#1f6feb";
	                textColor = "#ffffff";
	        }
	        
	        // Escape message for JavaScript
	        String escapedMessage = escapeJavaScript(message);
	        
	        // Call JavaScript function to create notification
	        browser.execute(String.format(
	            "showNotification('%s', '%s', '%s', '%s', '%s');",
	            notificationId, icon, bgColor, textColor, escapedMessage
	        ));
	        
	        // Schedule removal after duration
	        if (duration.toMillis()  > 0) {
	            Display.getDefault().timerExec((int) duration.toMillis(), () -> {
	                uiSync.asyncExec(() -> {
	                    browser.execute(String.format("removeNotification('%s');", notificationId));
	                });
	            });
	        }
	    });
	}
	
	/**
	 * Escapes special characters in a string for safe use in JavaScript.
	 * 
	 * @param text The text to escape
	 * @return The escaped text safe for JavaScript strings
	 */
	private String escapeJavaScript(String text) {
	    return text.replace("\\", "\\\\")
	               .replace("'", "\\'")
	               .replace("\"", "\\\"")
	               .replace("\n", "\\n")
	               .replace("\r", "\\r")
	               .replace("\t", "\\t");
	}

    /**
     * Clears the browser and re-renders a list of messages.
     *
     * <p>The method resets the browser to a blank page first, then waits for
     * the page to finish loading before appending each message.  This avoids
     * race conditions where DOM operations run before the HTML scaffold exists.</p>
     *
     * @param messages the ordered list of messages to render
     */
    public void renderConversation( List<ChatMessage> messages )
    {
        uiSync.asyncExec( () -> {
            // Re-initialise the browser with the base HTML/CSS/JS scaffold
            initializeChatView( browser );

            // Once the page finishes loading, inject all the messages
            browser.addProgressListener( new ProgressAdapter()
            {
                @Override
                public void completed( ProgressEvent event )
                {
                    // Remove this one-shot listener immediately
                    browser.removeProgressListener( this );

                    for ( ChatMessage msg : messages )
                    {
                        if ( msg.isEmpty() )
                        {
                            continue;
                        }
                        // appendMessage and setMessageHtml already call uiSync.asyncExec
                        // internally, so the calls queue up in order on the UI thread.
                        appendMessage( msg.getId(), msg.getRole() );
                        String content = ChatMessageUtilities.toMarkdownContent( msg );
                        setMessageHtml( msg.getId(), content );
                    }
                }
            } );
        } );
    }

}
