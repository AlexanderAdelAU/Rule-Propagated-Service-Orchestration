package com.editor;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Attributes panel that displays and edits properties of selected Petri net elements
 */
public class EditorFrame extends JPanel {
    private Canvas canvas;
    
    // UI Components
    private JPanel attributesPanel;
    private JLabel titleLabel;
    
    // Color change listener (notifies ProcessEditor of color changes)
    private java.util.function.BiConsumer<Color, Color> colorChangeListener;
    
    
    // References to combo boxes for live updates
    private JComboBox<String> currentTransitionTypeCombo;
    private JComboBox<String> currentNodeTypeCombo;
    private Object currentSelection;
    
    // Track expanded/collapsed state of operations
    private Map<String, Boolean> operationExpandedStates = new HashMap<>();
    
    // Node type definitions - mapping from display name to node type and value
    private static final String[][] NODE_TYPES_ALL = {
        {"EdgeNode", "EDGE_NODE"},
        {"XorNode", "XOR_NODE"},
        {"JoinNode", "JOIN_NODE"},
        {"MergeNode", "MERGE_NODE"},
        {"XorMergeNode", "XOR_MERGE_NODE"},
        {"ForkNode", "FORK_NODE"},
        {"GatewayNode", "GATEWAY_NODE"},
        {"TerminateNode", "TERMINATE_NODE"},
        {"SignalNode", "SIGNAL_NODE"},
        {"DecisionNode", "DECISION_NODE"},
        {"FeedFwdNode", "FEEDFWD_NODE"},
        {"MonitorNode", "MONITOR_NODE"}
    };
    
    // Node types valid for T_in transitions - includes merge/join semantics
    // T_in transitions receive tokens and pass them to a Place.
    // Join/Merge node types define how multiple incoming flows are synchronized.
    private static final String[][] NODE_TYPES_T_IN = {
        {"EdgeNode", "EDGE_NODE"},
        {"JoinNode", "JOIN_NODE"},
        {"MergeNode", "MERGE_NODE"},
        {"XorMergeNode", "XOR_MERGE_NODE"}
    };
    
    // Node types valid for T_out transitions (split/fork outgoing flows)
    private static final String[][] NODE_TYPES_T_OUT = {
        {"EdgeNode", "EDGE_NODE"},
        {"XorNode", "XOR_NODE"},
        {"ForkNode", "FORK_NODE"},
        {"GatewayNode", "GATEWAY_NODE"},
        {"TerminateNode", "TERMINATE_NODE"}
    };
    
    public EditorFrame(Canvas canvas) {
        this.canvas = canvas;
        
        setLayout(new BorderLayout());
        setBorder(BorderFactory.createTitledBorder("Attributes"));
        setPreferredSize(new Dimension(260, 450));
        setMinimumSize(new Dimension(200, 300));
        // No max size - allow panel to grow when user drags splitter
        
        // Title
        titleLabel = new JLabel("No selection");
        titleLabel.setHorizontalAlignment(SwingConstants.CENTER);
        titleLabel.setFont(titleLabel.getFont().deriveFont(Font.BOLD));
        titleLabel.setBorder(BorderFactory.createEmptyBorder(5, 5, 10, 5));
        add(titleLabel, BorderLayout.NORTH);
        
        // Attributes panel
        attributesPanel = new ViewportWidthPanel();
        attributesPanel.setLayout(new BoxLayout(attributesPanel, BoxLayout.Y_AXIS));
        JScrollPane scrollPane = new JScrollPane(attributesPanel);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        add(scrollPane, BorderLayout.CENTER);
        
        // Show empty state initially
        showEmptyState();
    }
    
    /**
     * Set the listener to be notified when colors are changed.
     * The listener receives (fillColor, borderColor) - either may be null for default.
     */
    public void setColorChangeListener(java.util.function.BiConsumer<Color, Color> listener) {
        this.colorChangeListener = listener;
    }
    
    /**
     * Notify the color change listener
     */
    private void notifyColorChange(Color fillColor, Color borderColor) {
        if (colorChangeListener != null) {
            colorChangeListener.accept(fillColor, borderColor);
        }
    }
    
    /** Show the current selection again, after something it depends on changed (the machines chosen, say). */
    public void refreshSelection() {
        updateSelection(currentSelection);
    }

    public void updateSelection(Object selection) {
        currentSelection = selection;
        
        if (selection == null) {
            showEmptyState();
        } else if (selection instanceof ProcessElement) {
            showElementAttributes((ProcessElement) selection);
        } else if (selection instanceof Arrow) {
            showArrowAttributes((Arrow) selection);
        }
    }
    
    private void showEmptyState() {
        titleLabel.setText("No selection");
        attributesPanel.removeAll();
        attributesPanel.revalidate();
        attributesPanel.repaint();
    }
    
    private void showElementAttributes(ProcessElement element) {
        attributesPanel.removeAll();
        
        if (element.getType() == ProcessElement.Type.PLACE) {
            titleLabel.setText("Place");
            
            // Create fresh text fields for each selection
            JTextField freshLabelField = new JTextField(15);
            
            // Label with validation
            addField("Label:", freshLabelField, element.getLabel());
            freshLabelField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                String newLabel = freshLabelField.getText().trim();
                if (newLabel.isEmpty()) {
                    freshLabelField.setBackground(new Color(255, 200, 200)); // Light red
                    freshLabelField.repaint();
                    return;
                }
                if (canvas.isLabelDuplicate(newLabel, element)) {
                    freshLabelField.setBackground(new Color(255, 200, 200)); // Light red - duplicate
                    freshLabelField.repaint();
                } else {
                    freshLabelField.setBackground(Color.WHITE);
                    freshLabelField.repaint();
                    element.setLabel(newLabel);
                    canvas.repaint();
                }
            }));
            
            addServiceSelection(element);

            // Colors section
            addColorField("Fill Color:", element.getFillColor(), Color.WHITE, 
                color -> {
                    element.setFillColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
            addColorField("Border Color:", element.getBorderColor(), Color.BLACK, 
                color -> {
                    element.setBorderColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
            
        } else if (element.getType() == ProcessElement.Type.EVENT_GENERATOR) {
            titleLabel.setText("Event Generator");
            
            // Create fresh text fields
            JTextField freshLabelField = new JTextField(15);
            JTextField freshRateField = new JTextField(15);
            JTextField freshVersionField = new JTextField(15);
            
            // Label with validation - this is the EVENT_GENERATOR identity
            // (e.g., TRIAGE_EVENTGENERATOR) used for instrumentation tracking
            addField("Label:", freshLabelField, element.getLabel());
            freshLabelField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                String newLabel = freshLabelField.getText().trim();
                if (newLabel.isEmpty()) {
                    freshLabelField.setBackground(new Color(255, 200, 200));
                    freshLabelField.repaint();
                    return;
                }
                if (canvas.isLabelDuplicate(newLabel, element)) {
                    freshLabelField.setBackground(new Color(255, 200, 200));
                    freshLabelField.repaint();
                } else {
                    freshLabelField.setBackground(Color.WHITE);
                    freshLabelField.repaint();
                    element.setLabel(newLabel);
                    canvas.repaint();
                }
            }));
            
            // Generator Rate (ms between tokens) - informational, used by external generator
            addField("Rate (ms):", freshRateField, element.getGeneratorRate());
            freshRateField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                String rate = freshRateField.getText().trim();
                // Validate it's a positive number
                try {
                    int rateVal = Integer.parseInt(rate);
                    if (rateVal > 0) {
                        freshRateField.setBackground(Color.WHITE);
                        element.setGeneratorRate(rate);
                    } else {
                        freshRateField.setBackground(new Color(255, 200, 200));
                    }
                } catch (NumberFormatException e) {
                    freshRateField.setBackground(new Color(255, 200, 200));
                }
                freshRateField.repaint();
            }));
            
            // Token Version prefix - informational, used by external generator
            addField("Version:", freshVersionField, element.getTokenVersion());
            freshVersionField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                element.setTokenVersion(freshVersionField.getText().trim());
            }));

            // Where each token's data comes from: a file in TokenFormats, so a service that reads fields (amount, card, ...) gets them.
            java.util.List<String> formats = canvas.tokenFormats();
            final String noFormat = "(none)";
            JComboBox<String> formatCombo = new JComboBox<>();
            formatCombo.addItem(noFormat);
            for (String f : formats) formatCombo.addItem(f + ".json");
            String current = canvas.tokenFormatOf(element);
            if (!element.getTokenFormat().isEmpty() && !formats.contains(element.getTokenFormat())) formatCombo.addItem(element.getTokenFormat() + ".json");
            formatCombo.setSelectedItem(formats.contains(current) || current.equals(element.getTokenFormat()) ? current + ".json" : noFormat);
            formatCombo.setToolTipText("<html>Save your token data in this file, in btsn.common.eventgenerators/TokenFormats.<br>"
                + "The Event Generator uses it to populate each token's data.<br>"
                + "Open... shows or changes the chosen file; New... makes your own, started from ExampleTokenDataFile.json.</html>");
            addComboField("Token Data File Name:", formatCombo, (String) formatCombo.getSelectedItem());
            formatCombo.addActionListener(e -> {
                Object chosen = formatCombo.getSelectedItem();
                String value = chosen == null || noFormat.equals(chosen) ? "" : chosen.toString().replaceFirst("\\.json$", "");
                if (value.equals(element.getTokenFormat())) return;
                canvas.saveUndoState();
                element.setTokenFormat(value);
            });
            java.io.File formatFolder = canvas.tokenFormatFolder();
            JButton openFormat = new JButton("Open...");
            JButton newFormat = new JButton("New...");
            openFormat.setToolTipText("Show the chosen token data file, change it and see the data the first tokens will carry");
            newFormat.setToolTipText("Make a new token data file, started from ExampleTokenDataFile.json, and use it here");
            openFormat.addActionListener(e -> {
                Object chosen = formatCombo.getSelectedItem();
                if (chosen == null || noFormat.equals(chosen) || formatFolder == null) {
                    JOptionPane.showMessageDialog(this, "Choose a token data file first, or click New... to make one.", "Token data file", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                TokenDataFileDialog.open(this, new java.io.File(formatFolder, chosen.toString()));
            });
            newFormat.addActionListener(e -> {
                if (formatFolder == null) { JOptionPane.showMessageDialog(this, "Save the process under btsn.common first, so the editor can find TokenFormats.", "Token data file", JOptionPane.WARNING_MESSAGE); return; }
                String created = TokenDataFileDialog.create(this, formatFolder);
                if (created == null) return;
                canvas.saveUndoState();
                element.setTokenFormat(created);
                SwingUtilities.invokeLater(() -> updateSelection(element));
            });
            JPanel formatButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            formatButtons.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            formatButtons.add(openFormat); formatButtons.add(newFormat);
            attributesPanel.add(formatButtons);

            final String regularSchedule = "(regular arrivals)";
            JComboBox<String> scheduleCombo = new JComboBox<>();
            scheduleCombo.addItem(regularSchedule);
            java.util.List<String> schedules = canvas.eventTriggerFiles();
            for (String file : schedules) scheduleCombo.addItem(file);
            String selectedSchedule = element.getEventTriggerFile();
            if (!selectedSchedule.isEmpty() && !schedules.contains(selectedSchedule)) scheduleCombo.addItem(selectedSchedule);
            scheduleCombo.setSelectedItem(selectedSchedule.isEmpty() ? regularSchedule : selectedSchedule);
            scheduleCombo.setToolTipText("<html>Choose a workload CSV in btsn.common.eventgenerators/EventTriggeringFile/Workloads.<br>"
                + "Rows: arrival time (ms), 0, customer count. Build reuses the file without overwriting it.<br>"
                + "Regular arrivals use the Rate and Build token count; an initial marking is sent once.</html>");
            addComboField("Event Triggering File Name:", scheduleCombo, (String)scheduleCombo.getSelectedItem());
            scheduleCombo.addActionListener(e -> {
                Object chosen = scheduleCombo.getSelectedItem();
                String value = chosen == null || regularSchedule.equals(chosen) ? "" : chosen.toString();
                if (value.equals(element.getEventTriggerFile())) return;
                canvas.saveUndoState();
                element.setEventTriggerFile(value);
                canvas.repaint();
                SwingUtilities.invokeLater(() -> updateSelection(element));
            });

            // What this generator does, from its one arc: arrivals, or the initial marking of a closed net (sent once).
            JCheckBox randomArrivals = new JCheckBox("Random arrivals (one outgoing arc per token)", element.isRandomArrivals());
            randomArrivals.setToolTipText("Choose one destination uniformly for each independent customer. Off preserves initial marking behaviour.");
            randomArrivals.addActionListener(e -> {
                canvas.saveUndoState();
                element.setRandomArrivals(randomArrivals.isSelected());
                canvas.repaint();
                SwingUtilities.invokeLater(() -> updateSelection(element));
            });
            attributesPanel.add(randomArrivals);
            Canvas.GeneratorRole role = canvas.generatorRole(element);
            if (role.marking()) {
                freshRateField.setEnabled(false);
                freshRateField.setToolTipText("An initial marking is sent once, so the rate does not apply.");
            }
            if (!element.getEventTriggerFile().isEmpty() && !role.marking()) {
                freshRateField.setEnabled(false);
                freshRateField.setToolTipText("Arrival times and counts come from the selected Event Triggering File.");
            }
            scheduleCombo.setEnabled(!role.marking() || !element.getEventTriggerFile().isEmpty());
            JTextArea roleText = new JTextArea(canvas.generatorRoleText(element));
            roleText.setEditable(false); roleText.setLineWrap(true); roleText.setWrapStyleWord(true); roleText.setFont(fieldFont());
            roleText.setBorder(BorderFactory.createTitledBorder("Role"));
            roleText.setMaximumSize(new Dimension(Integer.MAX_VALUE, 110));
            attributesPanel.add(roleText);
            
            // A generator issues its version's tokens to one place; forks are made by a place's T_out, not here.
            
            // Colors section
            Color defaultEGFill = new Color(220, 255, 220);  // Light green
            addColorField("Fill Color:", element.getFillColor(), defaultEGFill, 
                color -> {
                    element.setFillColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
            addColorField("Border Color:", element.getBorderColor(), Color.BLACK, 
                color -> {
                    element.setBorderColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
            
        } else {
            titleLabel.setText("Transition");
            
            // Create fresh text field for label
            JTextField freshLabelField = new JTextField(15);
            
            // Label with validation
            addField("Label:", freshLabelField, element.getLabel());
            freshLabelField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                String newLabel = freshLabelField.getText().trim();
                if (newLabel.isEmpty()) {
                    freshLabelField.setBackground(new Color(255, 200, 200)); // Light red
                    freshLabelField.repaint();
                    return;
                }
                if (canvas.isLabelDuplicate(newLabel, element)) {
                    freshLabelField.setBackground(new Color(255, 200, 200)); // Light red - duplicate
                    freshLabelField.repaint();
                } else {
                    freshLabelField.setBackground(Color.WHITE);
                    freshLabelField.repaint();
                    element.setLabel(newLabel);
                    
                    // Only auto-update transition type if label matches pattern AND it's different
                    String currentTransType = element.getTransitionType();
                    String newTransType = null;
                    
                    if (newLabel.startsWith("T_in_")) {
                        newTransType = "T_in";
                    } else if (newLabel.startsWith("T_out_")) {
                        newTransType = "T_out";
                    }
                    
                    // Only update transition type and dropdown if label matches pattern AND it's different
                    // A transition attached to a place takes its type from its arcs, not its name.
                    if (newTransType != null && !newTransType.equals(currentTransType) && canvas.requiredTransitionType(element) == null) {
                        element.setTransitionType(newTransType);
                        canvas.repaint();
                        // Update the dropdown to reflect the new type without destroying the text field
                        if (currentTransitionTypeCombo != null) {
                            currentTransitionTypeCombo.setSelectedItem(newTransType);
                        }
                    } else {
                        // Just repaint, don't refresh attributes panel
                        canvas.repaint();
                    }
                }
            }));
            
            // Transition Type dropdown (T_in, T_out, Other)
            currentTransitionTypeCombo = new JComboBox<>(new String[]{"T_in", "T_out", "Other"});
            String currentTransitionType = element.getTransitionType();
            if (currentTransitionType == null || currentTransitionType.isEmpty()) {
                currentTransitionType = element.inferTransitionTypeFromLabel();
                element.setTransitionType(currentTransitionType);
            }
            currentTransitionTypeCombo.setSelectedItem(currentTransitionType);
            addComboField("Transition Type:", currentTransitionTypeCombo, currentTransitionType);
            // Attached to a place, the type follows the arcs: an arc into a place makes a T_in, one from a place a T_out.
            String requiredType = canvas.requiredTransitionType(element);
            if (requiredType != null) {
                currentTransitionTypeCombo.setEnabled(false);
                currentTransitionTypeCombo.setToolTipText("both".equals(requiredType)
                    ? "This transition both feeds a place and is fed by one: see Validate"
                    : "Set by its arc " + ("T_in".equals(requiredType) ? "into" : "from") + " a place");
            }
            
            // Get filtered node types based on transition type
            String[][] validNodeTypes = getNodeTypesForTransitionType(currentTransitionType);
            
            // Node Type dropdown (filtered based on Transition Type)
            currentNodeTypeCombo = new JComboBox<>();
            for (String[] nodeType : validNodeTypes) {
                currentNodeTypeCombo.addItem(nodeType[0]); // Add display name
            }
            
            // Set current value - and UPDATE the element if it's empty!
            String currentNodeType = element.getNodeType();
            if (currentNodeType == null || currentNodeType.isEmpty()) {
                currentNodeType = "EdgeNode";
                element.setNodeType("EdgeNode");
                element.setNodeValue("EDGE_NODE");
            }
            
            // Check if current node type is valid for this transition type
            boolean nodeTypeValid = false;
            for (String[] nodeType : validNodeTypes) {
                if (nodeType[0].equals(currentNodeType)) {
                    nodeTypeValid = true;
                    break;
                }
            }
            
            // Preserve unknown legacy types visibly; inspecting a node must never rewrite its routing.
            if (!nodeTypeValid) currentNodeTypeCombo.addItem(currentNodeType);

            currentNodeTypeCombo.setSelectedItem(currentNodeType);
            addComboField("Node Type:", currentNodeTypeCombo, currentNodeType);
            
            // When transition type changes, refresh with filtered node types
            currentTransitionTypeCombo.addActionListener(e -> {
                String selectedTransType = (String) currentTransitionTypeCombo.getSelectedItem();
                if (selectedTransType != null) {
                    element.setTransitionType(selectedTransType);
                    canvas.repaint();
                    // Refresh the attributes panel to show filtered node types
                    showElementAttributes(element);
                }
            });
            
            // When node type changes, update both node_type and node_value
            currentNodeTypeCombo.addActionListener(e -> {
                String selectedType = (String) currentNodeTypeCombo.getSelectedItem();
                if (selectedType != null) {
                    // Find the corresponding node value in ALL node types
                    for (String[] nodeType : NODE_TYPES_ALL) {
                        if (nodeType[0].equals(selectedType)) {
                            element.setNodeType(nodeType[0]);
                            element.setNodeValue(nodeType[1]);
                            break;
                        }
                    }
                    canvas.repaint();
                    // Refresh the attributes panel to show updated Node Value
                    showElementAttributes(element);
                }
            });
            
            // Display different fields based on transition type
            if ("T_in".equals(currentTransitionType)) {
                // For T_in transitions, show buffer field (editable)
                JTextField freshBufferField = new JTextField(15);
                String currentBuffer = element.getBuffer();
                if (currentBuffer == null || currentBuffer.isEmpty()) {
                    currentBuffer = "10";
                    element.setBuffer(currentBuffer);
                }
                addField("Buffer:", freshBufferField, currentBuffer);
                freshBufferField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                    element.setBuffer(freshBufferField.getText());
                }));
            } else if ("T_out".equals(currentTransitionType)) {
                // For T_out transitions, don't show Node Value (kept internally)
                // No additional fields needed
            } else {
                // For "Other" transition types, display Node Value as read-only label
                String currentNodeValue = element.getNodeValue();
                if (currentNodeValue == null || currentNodeValue.isEmpty()) {
                    currentNodeValue = "EDGE_NODE";
                }
                addLabel("Node Value:", currentNodeValue);
            }

            // A Signal node ends the token here and launches another process: the business process names which.
            if (element.isSignalNode()) {
                JComboBox<String> processCombo = new JComboBox<>();
                processCombo.setEditable(true);
                processCombo.addItem("");
                for (String process : canvas.processDefinitions()) processCombo.addItem(process);
                if (!element.getLaunchProcess().isEmpty() && ((DefaultComboBoxModel<String>) processCombo.getModel()).getIndexOf(element.getLaunchProcess()) < 0)
                    processCombo.addItem(element.getLaunchProcess());
                addComboField("Launches process:", processCombo, element.getLaunchProcess());
                processCombo.setToolTipText("<html>The process this Signal node starts, once for each token that reaches it.<br>"
                    + "The token ends here; the launched process gets the same workflow number in its own version,<br>"
                    + "with a signal header (signal, source workflow, place, reason) and this process's business result.<br>"
                    + "The run must deploy that process (a launcher slot with egN.started.by.signal).</html>");
                processCombo.addActionListener(e -> {
                    Object selected = processCombo.getSelectedItem();
                    String process = selected == null ? "" : selected.toString().trim();
                    if (process.equals(element.getLaunchProcess())) return;
                    element.setLaunchProcess(process);
                    canvas.saveUndoState();
                    canvas.repaint();
                });
            }

            // Colors section for Transitions
            addColorField("Fill Color:", element.getFillColor(), Color.WHITE, 
                color -> {
                    element.setFillColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
            addColorField("Border Color:", element.getBorderColor(), Color.BLACK, 
                color -> {
                    element.setBorderColor(color);
                    notifyColorChange(element.getFillColor(), element.getBorderColor());
                });
        }
        
        // Add network connectivity section at the bottom
        addNetworkConnectivity(element);
        
        attributesPanel.revalidate();
        attributesPanel.repaint();
    }
    
    /**
     * Get valid node types for a given transition type
     */
    private String[][] getNodeTypesForTransitionType(String transitionType) {
        return NODE_TYPES_ALL;
    }
    
    private void showArrowAttributes(Arrow arrow) {
        titleLabel.setText("Arrow");
        attributesPanel.removeAll();
        
        // Create fresh text fields for each selection to avoid listener accumulation
        JTextField freshArrowLabelField = new JTextField(15);
        JTextField freshDecisionField = new JTextField(15);
        JTextField freshEndpointField = new JTextField(15);
        
        // Label
        addField("Label:", freshArrowLabelField, arrow.getLabel());
        freshArrowLabelField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
            arrow.setLabel(freshArrowLabelField.getText());
            canvas.repaint();
        }));
        
        // An arc out of an event generator can set the initial marking: how many tokens it puts in its place, once.
        if (arrow.getSource() != null && arrow.getSource().getType() == ProcessElement.Type.EVENT_GENERATOR) {
            JTextField tokensField = new JTextField(15);
            addField("Initial tokens:", tokensField, arrow.getTokens() == null ? "" : arrow.getTokens().toString());
            tokensField.setToolTipText("<html>Tokens this arc puts in its place, once, as the net's initial marking.<br>"
                + "Blank: one per input of a join's place, or 1 for an ordinary place when the generator has several arcs.<br>"
                + "Blank on a generator's only arc into an ordinary place: arrivals (rate and token count apply).</html>");
            boolean[] saved = { false };
            tokensField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
                String text = tokensField.getText().trim();
                Integer value = null;
                if (!text.isEmpty()) {
                    try { value = Integer.valueOf(text); } catch (NumberFormatException ex) { tokensField.setForeground(Color.RED); return; }
                }
                tokensField.setForeground(UIManager.getColor("TextField.foreground"));
                if (java.util.Objects.equals(value, arrow.getTokens())) return;
                if (!saved[0]) { canvas.saveUndoState(); saved[0] = true; }
                arrow.setTokens(value);
                canvas.repaint();
            }));
        }

        // Connection Type checkbox
        JCheckBox networkCheckbox = new JCheckBox("Network Connection");
        networkCheckbox.setSelected(arrow.isNetworkConnection());
        networkCheckbox.setToolTipText("Network connections are shown as dashed lines");
        networkCheckbox.addActionListener(e -> {
            arrow.setNetworkConnection(networkCheckbox.isSelected());
            canvas.repaint();
            // Refresh to show/hide availability field
            showArrowAttributes(arrow);
        });
        addCheckboxField("Connection Type:", networkCheckbox);
        
        // Availability field (only shown for network connections)
        if (arrow.isNetworkConnection()) {
            JPanel availPanel = new JPanel(new BorderLayout(5, 5));
            availPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
            availPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
            
            JLabel availLabel = new JLabel("Availability (%):");
            availLabel.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
            availPanel.add(availLabel, BorderLayout.NORTH);
            
            // Slider for availability
            JPanel sliderPanel = new JPanel(new BorderLayout(5, 0));
            JSlider availSlider = new JSlider(0, 100, (int)(arrow.getAvailability() * 100));
            availSlider.setMajorTickSpacing(25);
            availSlider.setMinorTickSpacing(5);
            availSlider.setPaintTicks(true);
            
            JLabel valueLabel = new JLabel(arrow.getAvailabilityPercent());
            valueLabel.setPreferredSize(new Dimension(50, 20));
            
            availSlider.addChangeListener(e -> {
                double percent = availSlider.getValue();
                arrow.setAvailabilityPercent(percent);
                valueLabel.setText(arrow.getAvailabilityPercent());
                canvas.repaint();
            });
            
            sliderPanel.add(availSlider, BorderLayout.CENTER);
            sliderPanel.add(valueLabel, BorderLayout.EAST);
            availPanel.add(sliderPanel, BorderLayout.CENTER);
            
            attributesPanel.add(availPanel);
        }
        
        // Guard: only arcs leaving a T_out are tested. Elsewhere the fields are greyed out and a guard can only be cleared;
        // on a T_out arc, (none) removes the guard (condition and decision value).
        boolean guardApplies = GuardEditing.applies(canvas, arrow);
        JComboBox<String> guardConditionCombo = new JComboBox<>(GuardEditing.CONDITIONS);
        addComboField("Guard Condition:", guardConditionCombo, GuardEditing.shown(arrow));
        guardConditionCombo.addActionListener(e -> {
            String choice = (String) guardConditionCombo.getSelectedItem();
            if (GuardEditing.NONE.equals(choice) && GuardEditing.guarded(arrow)) {
                canvas.saveUndoState();
                GuardEditing.clear(arrow);
                canvas.repaint();
                SwingUtilities.invokeLater(() -> showArrowAttributes(arrow));
            } else if (GuardEditing.OTHERWISE.equals(choice)) {
                canvas.saveUndoState();
                GuardEditing.choose(arrow, choice);   // no decision value: taken when no other guard matches
                canvas.repaint();
                SwingUtilities.invokeLater(() -> showArrowAttributes(arrow));
            } else if (!GuardEditing.NONE.equals(choice)) {
                arrow.setGuardCondition(choice);
                freshDecisionField.setEnabled(true);
            }
        });
        
        // Decision Value
        addField("Decision Value:", freshDecisionField, arrow.getDecisionValue());
        freshDecisionField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
            String before = arrow.getDecisionValue(), now = freshDecisionField.getText();
            arrow.setDecisionValue(now);
            // The label follows the value while it only repeated it, so the drawing shows what is tested.
            String label = arrow.getLabel();
            if ((label == null || label.trim().isEmpty() || label.equals(before)) && !now.equals(freshArrowLabelField.getText()))
                SwingUtilities.invokeLater(() -> freshArrowLabelField.setText(now));
            canvas.repaint();
        }));
        freshDecisionField.setEnabled(guardApplies && GuardEditing.takesValue(guardConditionCombo.getSelectedItem()));
        // The values the service answers, one click each: the guard cannot be mistyped.
        java.util.List<String> answers = guardApplies ? canvas.answersBefore(arrow.getSource()) : java.util.Collections.emptyList();
        if (!answers.isEmpty() && !GuardEditing.otherwise(arrow)) {
            // A label line, then the answers two to a row, so none is hidden however narrow the panel is.
            JPanel pickButtons = new JPanel(new GridLayout(0, 2, 4, 4));
            JPanel picks = new JPanel(new BorderLayout(0, 2));
            picks.setBorder(BorderFactory.createEmptyBorder(0, 5, 5, 5));
            picks.add(new JLabel("The service answers (click one):"), BorderLayout.NORTH);
            picks.add(pickButtons, BorderLayout.CENTER);
            for (String answer : answers) {
                JButton pick = new JButton(answer);
                pick.setToolTipText("Test for " + answer + " on this arrow");
                pick.addActionListener(e -> {
                    canvas.saveUndoState();
                    if (!GuardEditing.takesValue(arrow.getGuardCondition())) arrow.setGuardCondition("DECISION_EQUAL_TO");
                    String before = arrow.getDecisionValue(), label = arrow.getLabel();
                    arrow.setDecisionValue(answer);
                    if (label == null || label.trim().isEmpty() || label.equals(before)) arrow.setLabel(answer);
                    canvas.repaint();
                    SwingUtilities.invokeLater(() -> showArrowAttributes(arrow));
                });
                pickButtons.add(pick);
            }
            picks.setMaximumSize(new Dimension(Integer.MAX_VALUE, picks.getPreferredSize().height));
            attributesPanel.add(picks);
        }
        if (GuardEditing.otherwise(arrow)) freshDecisionField.setToolTipText("Otherwise takes no value: this arc is taken when no other guard on " + arrow.getSource().getLabel() + " matches.");
        if (!guardApplies) {
            guardConditionCombo.setEnabled(false);
            guardConditionCombo.setToolTipText(GuardEditing.NOT_HERE);
            freshDecisionField.setToolTipText(GuardEditing.NOT_HERE);
            addLabel("Guard:", GuardEditing.NOT_HERE);
            if (GuardEditing.guarded(arrow)) {
                JButton clearGuard = new JButton("Clear guard");
                clearGuard.setToolTipText("This arc's guard is never tested: remove it");
                clearGuard.addActionListener(e -> {
                    canvas.saveUndoState();
                    GuardEditing.clear(arrow);
                    canvas.repaint();
                    showArrowAttributes(arrow);
                });
                JPanel clearPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
                clearPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
                clearPanel.add(clearGuard);
                attributesPanel.add(clearPanel);
            }
        }
        
        // Endpoint - which operation to invoke for multi-operation services
        addField("Endpoint:", freshEndpointField, arrow.getEndpoint());
        freshEndpointField.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
            arrow.setEndpoint(freshEndpointField.getText());
        }));
        
        // Source (read-only)
        addLabel("Source:", arrow.getSource().getLabel());
        
        // Target (read-only)
        addLabel("Target:", arrow.getTarget().getLabel());
        
        attributesPanel.revalidate();
        attributesPanel.repaint();
    }
    
    /**
     * Add a checkbox field
     */
    private void addCheckboxField(String labelText, JCheckBox checkbox) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        panel.add(checkbox, BorderLayout.CENTER);
        
        attributesPanel.add(panel);
    }
    
    /**
     * A standard service (true/false) takes whatever inputs its place names and returns under any name, so the designer
     * sets them here: e.g. a join's place takes one input per arc, and each place feeding the join returns its input's name.
     */
    private void addEditableContract(ProcessElement place, ServiceOperation operation) {
        JTextField inputs = new JTextField(20), returns = new JTextField(20);
        List<String> names = new ArrayList<>();
        for (ServiceArgument argument : operation.getArguments()) names.add(argument.getName());
        addField("Inputs (comma-separated):", inputs, String.join(", ", names));
        inputs.setToolTipText("The names this place takes. A join's place takes one per incoming arc, e.g. token_branch1, token_branch2.");
        addField("Returns:", returns, operation.getReturnAttribute());
        returns.setToolTipText("The name this place's result is passed on under. A place feeding a join returns the input its arc fills, e.g. token_branch1.");
        inputs.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
            operation.getArguments().clear();
            for (String name : inputs.getText().split(",")) if (!name.trim().isEmpty()) operation.addArgument(new ServiceArgument(name.trim(), "String", "String", false));
            canvas.serviceContractChanged();
        }));
        returns.getDocument().addDocumentListener(new SimpleDocumentListener(() -> {
            operation.setReturnAttribute(returns.getText().trim());
            canvas.serviceContractChanged();
        }));
        int arcs = canvas.joinArcs(place);
        String slot = canvas.joinSlots().get(place);
        if (arcs > 1 || slot != null) {
            JTextArea hint = new JTextArea((arcs > 1 ? "Join of " + arcs + " arcs: give it " + arcs + " inputs, e.g. " + String.join(", ", Canvas.joinInputNames(arcs)) + "." : "")
                + (slot != null ? (arcs > 1 ? "\n" : "") + "Feeds a join: return " + slot + "." : ""));
            hint.setEditable(false); hint.setOpaque(false); hint.setLineWrap(true); hint.setWrapStyleWord(true); hint.setFont(fieldFont());
            hint.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));
            attributesPanel.add(hint);
        }
    }

    private void addField(String labelText, JTextField field, String value) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        field.setText(value);
        panel.add(field, BorderLayout.CENTER);
        
        attributesPanel.add(panel);
    }
    
    private void addLabel(String labelText, String value) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        JLabel valueLabel = new JLabel(value);
        valueLabel.setBorder(BorderFactory.createLineBorder(Color.LIGHT_GRAY));
        valueLabel.setOpaque(true);
        valueLabel.setBackground(Color.WHITE);
        valueLabel.setPreferredSize(new Dimension(Integer.MAX_VALUE, 25));
        panel.add(valueLabel, BorderLayout.CENTER);
        
        attributesPanel.add(panel);
    }
    
    /** A button on its own row, left-aligned with the fields (a bare button in the panel starts at its centre line). */
    private void addButtonRow(JButton button) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2));
        row.add(button);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        attributesPanel.add(row);
    }

    private void addComboField(String labelText, JComboBox<String> combo, String value) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        combo.setSelectedItem(value);
        panel.add(combo, BorderLayout.CENTER);
        
        attributesPanel.add(panel);
    }
    
    private void addSpinnerField(String labelText, JSpinner spinner, int value) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        spinner.setValue(value);
        panel.add(spinner, BorderLayout.CENTER);
        
        attributesPanel.add(panel);
    }
    
    /**
     * Add a color picker field with a button that shows the current color
     * and opens a JColorChooser when clicked.
     */
    private void addColorField(String labelText, Color currentColor, Color defaultColor, 
                               java.util.function.Consumer<Color> colorSetter) {
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));
        panel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        JLabel label = new JLabel(labelText);
        label.setPreferredSize(new Dimension(Integer.MAX_VALUE, 20));
        panel.add(label, BorderLayout.NORTH);
        
        // Panel to hold color button and reset button
        JPanel buttonPanel = new JPanel(new BorderLayout(5, 0));
        
        // Color preview button
        JButton colorButton = new JButton();
        Color displayColor = currentColor != null ? currentColor : defaultColor;
        colorButton.setBackground(displayColor);
        colorButton.setOpaque(true);
        colorButton.setBorderPainted(true);
        colorButton.setPreferredSize(new Dimension(80, 25));
        
        // Show hex code as text
        colorButton.setText(colorToHex(displayColor));
        colorButton.setForeground(getContrastColor(displayColor));
        
        colorButton.addActionListener(e -> {
            Color chosen = JColorChooser.showDialog(
                this, 
                "Choose " + labelText.replace(":", ""), 
                colorButton.getBackground()
            );
            if (chosen != null) {
                colorButton.setBackground(chosen);
                colorButton.setText(colorToHex(chosen));
                colorButton.setForeground(getContrastColor(chosen));
                colorSetter.accept(chosen);
                canvas.repaint();
            }
        });
        
        // Reset button to clear custom color
        JButton resetButton = new JButton("↺");
        resetButton.setToolTipText("Reset to default");
        resetButton.setPreferredSize(new Dimension(30, 25));
        resetButton.setMargin(new Insets(0, 0, 0, 0));
        resetButton.addActionListener(e -> {
            colorButton.setBackground(defaultColor);
            colorButton.setText(colorToHex(defaultColor));
            colorButton.setForeground(getContrastColor(defaultColor));
            colorSetter.accept(null);  // null means use default
            canvas.repaint();
        });
        
        buttonPanel.add(colorButton, BorderLayout.CENTER);
        buttonPanel.add(resetButton, BorderLayout.EAST);
        
        panel.add(buttonPanel, BorderLayout.CENTER);
        attributesPanel.add(panel);
    }
    
    /**
     * Convert a Color to hex string (e.g., "#FF5500")
     */
    private String colorToHex(Color c) {
        return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }
    
    /**
     * Get a contrasting color (black or white) for text on a given background
     */
    private Color getContrastColor(Color bg) {
        // Calculate luminance
        double luminance = (0.299 * bg.getRed() + 0.587 * bg.getGreen() + 0.114 * bg.getBlue()) / 255;
        return luminance > 0.5 ? Color.BLACK : Color.WHITE;
    }
    
        
    /**
     * Add the operations field with collapsible arguments support
     */
    /** The button (and menu item) that keeps the standard catalogue or chooses or creates the domain's. */
    static final String CHOOSE_CREATE_CATALOGUE = "Choose/Create catalogue...";

    private void addServiceSelection(ProcessElement element) {
        ServiceRegistry registry = canvas.getServiceRegistry();
        // Designing needs only the catalogue; where each place runs is decided later with Deploy.
        JButton choose = new JButton(CHOOSE_CREATE_CATALOGUE);
        choose.setToolTipText("Keep the standard catalogue, or choose or create the catalogue of this process's domain to add services of its own.");
        choose.addActionListener(e -> { canvas.chooseCatalogue(this); updateSelection(element); });
        addButtonRow(choose);
        String sourceText = registry.problem() != null ? registry.problem()
            : "Catalogue: " + registry.catalogueFile().getName() + (registry.hasDeployment() ? "\nDeployment: " + registry.deploymentFile().getName() : "");
        JTextArea source = new JTextArea(sourceText);
        source.setEditable(false); source.setOpaque(false); source.setLineWrap(true); source.setWrapStyleWord(true);
        source.setPreferredSize(new Dimension(220, 40)); source.setMinimumSize(new Dimension(0, 40)); source.setMaximumSize(new Dimension(Integer.MAX_VALUE, 55));
        source.setToolTipText(registry.description()); attributesPanel.add(source);
        JComboBox<String> services = ServiceRegistry.choices(registry.services(), element.getService(), registry::describe,
            name -> registry.isStandard(name) ? name + "   (standard)" : name);
        addComboField("Service:", services, element.getService());
        services.addActionListener(e -> {
            String value = (String)services.getSelectedItem();
            if (!registry.services().contains(value) || value.equals(element.getService())) return;
            element.setService(value); element.setServiceInstance(""); element.setServiceOperations(new ArrayList<>());
            List<String> available = registry.operations(value);
            if (available.size() == 1) selectOperation(registry, element, available.get(0));
            updateSelection(element); canvas.serviceContractChanged();
        });
        String op = element.getOperations().isEmpty() ? "" : element.getOperations().get(0);
        JComboBox<String> operations = ServiceRegistry.choices(registry.operations(element.getService()), op, name -> registry.describe(element.getService(), name));
        addComboField("Operation:", operations, op);
        addWhatItDoes(registry, element.getService(), op);
        // A service the catalogue lacks is described from here (or the place's right-click menu); a draft is finished the same way.
        // Only a domain's catalogue takes services: on the standard catalogue, Choose/Create catalogue comes first.
        if (registry.hasDomainCatalogue()) {
            boolean ownService = registry.domainContract(element) != null;
            JButton defineService = new JButton(ownService ? registry.editServiceLabel() : registry.createServiceLabel());
            defineService.setToolTipText(ownService ? "Finish or change this place's service in " + registry.catalogueFile().getName() + "."
                : "Describe a new service for this place in " + registry.catalogueFile().getName() + "; the standard services are never copied or changed. You can keep designing while it is a draft.");
            defineService.addActionListener(e -> { if (ServiceDefinitionDialog.open(this, canvas, element, ownService)) updateSelection(element); });
            addButtonRow(defineService);
        }
        operations.addActionListener(e -> {
            String value = (String)operations.getSelectedItem();
            if (!registry.operations(element.getService()).contains(value)) return;
            selectOperation(registry, element, value);
            updateSelection(element); canvas.serviceContractChanged();
        });
        if (registry.hasDeployment()) {
            JComboBox<String> instances = ServiceRegistry.choices(registry.instances(element.getService(), op.isEmpty() ? null : op), ServiceRegistry.identity(element));
            addComboField("Deployment instance:", instances, ServiceRegistry.identity(element));
            instances.addActionListener(e -> {
                String identity = (String)instances.getSelectedItem();
                if (registry.endpoint(element.getService(), op, identity) == null) return;
                registry.apply(element, op, identity); updateSelection(element); canvas.serviceContractChanged();
            });
        }
        String node = canvas.nodeFor(element);
        String where = "Not deployed yet. Right-click the place and choose Deploy to, or use Deploy.";
        if (!node.isEmpty()) {
            where = node;
            for (ServiceRegistry.Node candidate : ServiceRegistry.infrastructureNodes(canvas.getDefinitionLocation()))
                if (candidate.node.equals(node)) where = candidate.describe();
            String machines = ServiceRegistry.selectedInfrastructure();
            if (!ServiceRegistry.DEFAULT_INFRASTRUCTURE.equals(machines)) where += " (" + machines + ")";
            if (canvas.hasPendingNode(element)) where += " (not saved; use Deploy)";
            String rest = registry.restEndpointFor(element);
            if (!rest.isEmpty()) where += "\ncalling " + rest + " (REST)";
        }
        JTextArea runsOn = new JTextArea(where); runsOn.setEditable(false); runsOn.setLineWrap(true); runsOn.setWrapStyleWord(true); runsOn.setFont(fieldFont());
        runsOn.setBorder(BorderFactory.createTitledBorder("Runs on"));
        runsOn.setPreferredSize(new Dimension(220, 52)); runsOn.setMinimumSize(new Dimension(0, 52)); runsOn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 70));
        attributesPanel.add(runsOn);
        for (ServiceOperation operation : element.getServiceOperations()) {
            ServiceRegistry.Contract contract = registry.contract(element.getService(), operation.getName());
            if (contract != null && "boolean".equals(contract.resultType)) { addEditableContract(element, operation); continue; }
            StringBuilder text = new StringBuilder(operation.getName()).append("(");
            for (ServiceArgument argument : operation.getArguments()) { if (text.charAt(text.length()-1) != '(') text.append(", "); text.append(argument.getName()); }
            text.append(") \u2192 ").append(operation.getReturnAttribute());
            JTextArea detail = new JTextArea(text.toString()); detail.setEditable(false); detail.setLineWrap(true); detail.setWrapStyleWord(true); detail.setFont(fieldFont());
            detail.setBorder(BorderFactory.createTitledBorder("Contract"));
            detail.setPreferredSize(new Dimension(220, 70)); detail.setMinimumSize(new Dimension(0, 70)); detail.setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));
            attributesPanel.add(detail);
        }
        List<String> errors = new ArrayList<>(registry.validatePlace(element));
        for (String difference : registry.deploymentDifferences(element)) errors.add("This place " + difference);
        if (!errors.isEmpty()) {
            JTextArea warning = new JTextArea(String.join("\n", errors)); warning.setEditable(false); warning.setLineWrap(true); warning.setWrapStyleWord(true); warning.setForeground(Color.RED);
            warning.setBorder(BorderFactory.createTitledBorder("Unresolved service contract")); attributesPanel.add(warning);
        }
    }

    /** Fits the scroll area's width, so long text wraps instead of running under the scrollbar. */
    private static final class ViewportWidthPanel extends JPanel implements Scrollable {
        public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 16; }
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) { return orientation == SwingConstants.VERTICAL ? visible.height : visible.width; }
        public boolean getScrollableTracksViewportWidth() { return true; }
        public boolean getScrollableTracksViewportHeight() { return false; }
    }

    /** The catalogue's description of the chosen service, shown without hovering. */
    private void addWhatItDoes(ServiceRegistry registry, String service, String op) {
        String text;
        if (service == null || service.isEmpty()) text = "Choose a service to see what it does.";
        else {
            text = registry.describe(service, op);
            if (text.isEmpty()) text = "The catalogue has no description for " + service + ".";
        }
        // Three lines in the fields' own font; longer descriptions scroll, so the box never crowds the design fields.
        JTextArea box = new JTextArea(text, 3, 1); box.setEditable(false); box.setLineWrap(true); box.setWrapStyleWord(true);
        box.setFont(fieldFont());
        box.setToolTipText(ServiceRegistry.tooltip(text));
        box.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(box, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createTitledBorder("What it does"));
        Insets insets = scroll.getBorder().getBorderInsets(scroll);
        int height = box.getPreferredScrollableViewportSize().height + insets.top + insets.bottom;
        fitHeight(scroll, 220, height);
        attributesPanel.add(scroll);
    }

    /** The font of the panel's text fields and lists, for the read-only boxes as well. */
    private static Font fieldFont() {
        Font font = UIManager.getFont("TextField.font");
        return font != null ? font : new JTextField().getFont();
    }

    private static void fitHeight(JComponent c, int width, int height) {
        c.setPreferredSize(new Dimension(width, height)); c.setMinimumSize(new Dimension(0, height)); c.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    }

    /** Keep the place's deployed instance when it offers the operation; otherwise take the contract from the catalogue. */
    private void selectOperation(ServiceRegistry registry, ProcessElement element, String operation) {
        List<String> valid = registry.instances(element.getService(), operation);
        String identity = ServiceRegistry.identity(element);
        if (registry.hasDeployment() && valid.contains(identity)) { registry.apply(element, operation, identity); return; }
        element.setServiceInstance("");
        if (registry.hasDeployment() && valid.size() == 1) { registry.apply(element, operation, valid.get(0)); return; }
        element.setServiceOperations(new ArrayList<>());
        registry.applyCatalogue(element, operation);
    }

    /**
     * Add network connectivity information showing incoming and outgoing arrows
     */
    private void addNetworkConnectivity(ProcessElement element) {
        JPanel networkPanel = new JPanel();
        networkPanel.setLayout(new BoxLayout(networkPanel, BoxLayout.Y_AXIS));
        networkPanel.setBorder(BorderFactory.createTitledBorder("Network"));
        networkPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 200));
        
        JTextArea networkText = new JTextArea();
        networkText.setEditable(false);
        networkText.setFont(new Font("Monospaced", Font.PLAIN, 10));
        networkText.setBackground(new Color(245, 245, 245));
        
        StringBuilder sb = new StringBuilder();
        
        // Get all arrows from canvas
        List<Arrow> allArrows = canvas.getArrows();
        
        // Find incoming arrows (arrows targeting this element)
        List<String> incoming = new ArrayList<>();
        for (Arrow arrow : allArrows) {
            if (arrow.getTarget() == element) {
                incoming.add(arrow.getSource().getLabel() + " -> " + element.getLabel());
            }
        }
        
        // Find outgoing arrows (arrows from this element)
        List<String> outgoing = new ArrayList<>();
        for (Arrow arrow : allArrows) {
            if (arrow.getSource() == element) {
                outgoing.add(element.getLabel() + " -> " + arrow.getTarget().getLabel());
            }
        }
        
        // Build display text
        if (!incoming.isEmpty()) {
            sb.append("Incoming:\n");
            for (String conn : incoming) {
                sb.append("  ").append(conn).append("\n");
            }
        }
        
        if (!outgoing.isEmpty()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("Outgoing:\n");
            for (String conn : outgoing) {
                sb.append("  ").append(conn).append("\n");
            }
        }
        
        if (sb.length() == 0) {
            sb.append("No connections");
        }
        
        networkText.setText(sb.toString());
        networkText.setCaretPosition(0); // Scroll to top
        
        JScrollPane scrollPane = new JScrollPane(networkText);
        scrollPane.setPreferredSize(new Dimension(230, 100));
        scrollPane.setMaximumSize(new Dimension(Integer.MAX_VALUE, 100));   // as wide as the panel
        
        networkPanel.add(scrollPane);
        attributesPanel.add(networkPanel);
    }
    
    /**
     * Simple document listener helper class
     */
    private static class SimpleDocumentListener implements javax.swing.event.DocumentListener {
        private Runnable action;
        
        public SimpleDocumentListener(Runnable action) {
            this.action = action;
        }
        
        public void insertUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { action.run(); }
    }
}