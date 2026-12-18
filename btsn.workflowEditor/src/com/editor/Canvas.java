package com.editor;


import javax.swing.*;

import com.editor.animator.*;

import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Canvas panel for drawing Petri net elements with multi-selection support
 */
public class Canvas extends JPanel {
    private static final int GRID_SIZE = 20; // Grid spacing in pixels
    private final CatalogueStatusOverlay catalogueStatus = new CatalogueStatusOverlay(this);
    // Null = initial upper-right placement; otherwise viewport-relative screen pixels.
    private Point catalogueStatusOffset;
    private JViewport catalogueStatusViewport;
    private final javax.swing.event.ChangeListener catalogueScrollListener = e -> positionCatalogueStatus();

    
    private List<ProcessElement> elements;
    private List<Arrow> arrows;
    private List<TextElement> textElements;
    
    private ProcessElement.Type selectedType = null;
    private ProcessElement draggedElement = null;
    private ProcessElement connectionSource = null;
    
    // Multi-selection support
    private Set<ProcessElement> selectedElements = new HashSet<>();
    private Set<TextElement> selectedTextElements = new HashSet<>();  // Multi-selection for text
    private Arrow selectedArrow = null;  // Track selected arrow
    private TextElement selectedTextElement = null;  // Track selected text element (legacy/single)
    
    // Rubber band selection
    private Rectangle rubberBandRect = null;
    private Point rubberBandStart = null;
    
    // Group dragging
    private boolean draggingGroup = false;
    private Point groupDragStart = null;
    private List<Point> groupInitialPositions = null;
    private List<List<Point>> groupInitialWaypoints = null;  // Store waypoint positions during group drag
    private List<Point> groupInitialTextPositions = null;  // Store text positions during group drag
    
    private Point draggedWaypoint = null;  // Track dragged waypoint
    private Arrow draggedWaypointArrow = null;  // Arrow containing dragged waypoint
    private Point mousePos = null;
    
    // Arrow body dragging (moves all waypoints together)
    private boolean draggingArrowBody = false;
    private Point arrowDragStart = null;
    private List<Point> arrowInitialWaypoints = null;
    
    // Label dragging (moves arrow label away from arrow line)
    private boolean draggingLabel = false;
    private Arrow labelDragArrow = null;
    private Point labelDragStart = null;
    private Point labelInitialOffset = null;
    
    // Handle dragging for transitions
    private boolean draggingLeftHandle = false;
    private boolean draggingRightHandle = false;
    private boolean draggingRotationHandle = false;
    private Point lastHandlePos = null;
    
    private boolean connectMode = false;
    private boolean textMode = false;
    
    // Click-to-connect mode: click source, click waypoints, click target
    private boolean clickConnectMode = false;
    private List<Point> clickConnectWaypoints = new ArrayList<>();
    
    // Selection listener for attributes panel
    private SelectionListener selectionListener = null;
    
    // Cancel listener for button reset
    private Runnable cancelListener = null;
    
    // Undo/Redo manager
    private UndoRedoManager undoRedoManager = null;
    
    // Change listener for tracking modifications
    private Runnable changeListener = null;
    
    // Clipboard for copy/paste
    private List<ProcessElement> clipboardElements = new ArrayList<>();
    private List<Arrow> clipboardArrows = new ArrayList<>();
    private List<TextElement> clipboardTextElements = new ArrayList<>();
    private static final int PASTE_OFFSET = 30; // Offset for pasted elements
    
    // Store raw metadata and documentation JSON for preservation
    private String metadataJSON = null;
    private String documentationJSON = null;
    
    // Store processType for preservation (e.g., "PetriNet", "SOA")
    private String processType = null;
    
    // Token animation state - now uses TokenAnimState objects
    private Map<String, TokenAnimState> animatedTokenStates = new HashMap<>();
    private Map<String, Color> tokenColors = new HashMap<>();
    private float tokenPulsePhase = 0;
    
    // Buffer state at T_in transitions: T_in label -> list of buffered tokens
    private Map<String, List<BufferedToken>> tInBufferStates = new HashMap<>();
    
    // Accumulated terminated tokens: Terminate node label -> list of token states
    private Map<String, List<TokenAnimState>> terminatedTokenStates = new HashMap<>();
    private Map<String, Integer> discardedCounts = java.util.Collections.emptyMap();
    
    // Zoom support
    private double zoomScale = 1.0;
    // View-only space to allow zooming out at the top/left boundaries.
    // These offsets do not change the positions stored in the process model.
    private int viewOriginX = 0;
    private int viewOriginY = 0;
    private static final double ZOOM_MIN = 0.05;
    private static final double ZOOM_MAX = 3.0;
    private static final double ZOOM_STEP = 0.1;
    
    public interface SelectionListener {
        void onSelectionChanged(Object selection);
    }
    
    public void setSelectionListener(SelectionListener listener) {
        this.selectionListener = listener;
    }
    
    public void setCancelListener(Runnable listener) {
        this.cancelListener = listener;
    }
    
    public void setChangeListener(Runnable listener) {
        this.changeListener = listener;
    }
    
    // Zoom change listener
    private Runnable zoomChangeListener = null;
    
    public void setZoomChangeListener(Runnable listener) {
        this.zoomChangeListener = listener;
    }
    
    public void setUndoRedoManager(UndoRedoManager manager) {
        this.undoRedoManager = manager;
    }
    
    // Process type getter/setter
    public String getProcessType() {
        return processType;
    }
    
    public void setProcessType(String processType) {
        this.processType = processType;
        notifyChange();
    }
    
    void saveUndoState() {
        if (undoRedoManager != null) {
            undoRedoManager.saveState();
        }
        notifyChange();
    }
    
    private void notifyChange() {
        if (changeListener != null) {
            changeListener.run();
        }
    }
    
    // ============ ZOOM METHODS ============
    
    /**
     * Convert screen coordinates to canvas (model) coordinates
     */
    private int toCanvasX(int screenX) {
        return (int) Math.floor((screenX - viewOriginX) / zoomScale);
    }
    
    private int toCanvasY(int screenY) {
        return (int) Math.floor((screenY - viewOriginY) / zoomScale);
    }
    
    private Point toCanvasPoint(Point screenPoint) {
        return new Point(toCanvasX(screenPoint.x), toCanvasY(screenPoint.y));
    }
    
    /**
     * Convert canvas coordinates to screen coordinates
     */
    private int toScreenX(int canvasX) {
        return (int) (viewOriginX + canvasX * zoomScale);
    }
    
    private int toScreenY(int canvasY) {
        return (int) (viewOriginY + canvasY * zoomScale);
    }
    
    /**
     * Get current zoom scale
     */
    public double getZoomScale() {
        return zoomScale;
    }
    
    /**
     * Set zoom scale (clamped to min/max)
     */
    public void setZoomScale(double scale) {
        double oldScale = zoomScale;
        zoomScale = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, scale));
        if (oldScale != zoomScale) {
            updateCanvasSize();
            if (zoomChangeListener != null) {
                zoomChangeListener.run();
            }
            repaint();
        }
    }
    
    /**
     * Zoom around the mouse pointer rather than the top-left of the canvas.
     * The model point under the pointer stays at the same viewport location,
     * including when the model is close to the scrollable canvas edges.
     */
    private void zoomAtPointer(Point pointer, double requestedScale) {
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
        if (viewport == null) {
            setZoomScale(requestedScale);
            return;
        }
        double oldScale = zoomScale;
        double newScale = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, requestedScale));
        if (oldScale == newScale) return;

        // Capture the exact model point beneath the cursor before resizing.
        Point oldPosition = viewport.getViewPosition();
        double modelX = (pointer.x - viewOriginX) / oldScale;
        double modelY = (pointer.y - viewOriginY) / oldScale;
        int mouseOffsetX = pointer.x - oldPosition.x;
        int mouseOffsetY = pointer.y - oldPosition.y;

        setZoomScale(newScale);
        double targetX = viewOriginX + modelX * newScale - mouseOffsetX;
        double targetY = viewOriginY + modelY * newScale - mouseOffsetY;

        // Swing's scrollbars cannot move before zero. Create view-only
        // whitespace there rather than moving the model away from the pointer.
        if (targetX < 0) {
            int extra = (int) Math.ceil(-targetX);
            viewOriginX += extra;
            targetX += extra;
        }
        if (targetY < 0) {
            int extra = (int) Math.ceil(-targetY);
            viewOriginY += extra;
            targetY += extra;
        }
        updateCanvasSize();

        // Make the new scrollable dimensions take effect before reanchoring.
        viewport.doLayout();
        Dimension extent = viewport.getExtentSize();
        Dimension size = viewport.getViewSize();
        int maxX = Math.max(0, size.width - extent.width);
        int maxY = Math.max(0, size.height - extent.height);
        viewport.setViewPosition(new Point(
            Math.max(0, Math.min((int) Math.round(targetX), maxX)),
            Math.max(0, Math.min((int) Math.round(targetY), maxY))));
    }

    /**
     * Zoom in by one step
     */
    public void zoomIn() {
        setZoomScale(zoomScale + ZOOM_STEP);
    }
    
    /**
     * Zoom out by one step
     */
    public void zoomOut() {
        setZoomScale(zoomScale - ZOOM_STEP);
    }
    
    /**
     * Reset zoom to 100%
     */
    public void resetZoom() {
        setZoomScale(1.0);
    }
    
    /**
     * Fit and CENTRE the entire schematic in the visible viewport.
     * Unlike a scale-only change, this uses the model's minimum as well as
     * maximum coordinates to position the drawing after zooming.
     */
    public void zoomToFit() {
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
        if (viewport == null) {
            resetZoom();
            return;
        }

        // Include drawing elements, annotations and routed arrow waypoints.
        // The model need not begin at (0,0), especially after moving groups.
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (ProcessElement element : elements) {
            minX = Math.min(minX, element.getX());
            minY = Math.min(minY, element.getY());
            maxX = Math.max(maxX, element.getX() + element.getWidth());
            maxY = Math.max(maxY, element.getY() + element.getHeight());
        }
        for (TextElement text : textElements) {
            Rectangle bounds = text.getBounds();
            minX = Math.min(minX, bounds.x);
            minY = Math.min(minY, bounds.y);
            maxX = Math.max(maxX, bounds.x + bounds.width);
            maxY = Math.max(maxY, bounds.y + bounds.height);
        }
        for (Arrow arrow : arrows) {
            for (Point waypoint : arrow.getWaypoints()) {
                minX = Math.min(minX, waypoint.x);
                minY = Math.min(minY, waypoint.y);
                maxX = Math.max(maxX, waypoint.x);
                maxY = Math.max(maxY, waypoint.y);
            }
        }
        if (minX == Integer.MAX_VALUE) {
            viewOriginX = 0;
            viewOriginY = 0;
            resetZoom();
            updateCanvasSize();
            viewport.setViewPosition(new Point(0, 0));
            return;
        }

        Dimension extent = viewport.getExtentSize();
        if (extent.width <= 0 || extent.height <= 0) return;
        int margin = 40; // screen pixels of breathing room around the fitted model
        double contentWidth = Math.max(1.0, (double) maxX - minX);
        double contentHeight = Math.max(1.0, (double) maxY - minY);
        double requested = Math.min(
            Math.max(1.0, extent.width - 2.0 * margin) / contentWidth,
            Math.max(1.0, extent.height - 2.0 * margin) / contentHeight);
        double scale = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, requested));

        // Centre the bounds, not the model's coordinate origin. Reset any
        // view-only whitespace accumulated by earlier cursor zoom operations.
        double blankLeft = (extent.width - contentWidth * scale) / 2.0;
        double blankTop = (extent.height - contentHeight * scale) / 2.0;
        viewOriginX = Math.max(0, (int) Math.ceil(blankLeft - minX * scale));
        viewOriginY = Math.max(0, (int) Math.ceil(blankTop - minY * scale));
        setZoomScale(scale);
        updateCanvasSize(); // needed even if the fitted scale was unchanged
        viewport.doLayout();
        Dimension size = viewport.getViewSize();
        int maxScrollX = Math.max(0, size.width - extent.width);
        int maxScrollY = Math.max(0, size.height - extent.height);
        int scrollX = (int) Math.round(viewOriginX + minX * scale - blankLeft);
        int scrollY = (int) Math.round(viewOriginY + minY * scale - blankTop);
        viewport.setViewPosition(new Point(
            Math.max(0, Math.min(scrollX, maxScrollX)),
            Math.max(0, Math.min(scrollY, maxScrollY))));
    }
    
    private void notifySelectionChanged(Object selection) {
        if (selectionListener != null) {
            selectionListener.onSelectionChanged(selection);
        }
    }
    
    public Canvas() {
        elements = new ArrayList<>();
        arrows = new ArrayList<>();
        textElements = new ArrayList<>();
        
        setBackground(Color.WHITE);
        setPreferredSize(new Dimension(800, 600));
        // A screen-pixel child of the canvas: its position follows the viewport, not the workflow zoom.
        setLayout(null);
        add(catalogueStatus);
        addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) { positionCatalogueStatus(); }
        });
        // Drawing starts on the standard catalogue, so its services can be chosen before File > New or Open.
        serviceRegistry.useStandardCatalogue(null);
        
        MouseAdapter mouseHandler = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (e.getClickCount() == 1) {
                    handleMousePressed(e);
                }
            }
            
            @Override
            public void mouseReleased(MouseEvent e) {
                handleMouseReleased(e);
            }
            
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    handleDoubleClick(e);
                } else if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) {
                    handleRightClick(e);
                }
            }
        };
        
        addMouseListener(mouseHandler);
        
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseDragged(MouseEvent e) {
                handleMouseDragged(e);
            }
            
            @Override
            public void mouseMoved(MouseEvent e) {
                mousePos = toCanvasPoint(e.getPoint());
                if (connectMode && connectionSource != null) {
                    repaint();
                }
            }
        });
        
        // Add keyboard listener for delete
        setFocusable(true);
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_DELETE || e.getKeyCode() == KeyEvent.VK_BACK_SPACE) {
                    if (!selectedElements.isEmpty()) {
                        // Delete all selected elements
                        saveUndoState();  // Save before deleting
                        for (ProcessElement element : new HashSet<>(selectedElements)) {
                            deleteElement(element);
                        }
                        selectedElements.clear();
                        notifySelectionChanged(null);  // Clear attributes panel after delete
                        repaint();
                    } else if (!selectedTextElements.isEmpty()) {
                        // Delete all selected text elements (multi-selection)
                        saveUndoState();  // Save before deleting
                        for (TextElement text : new HashSet<>(selectedTextElements)) {
                            textElements.remove(text);
                        }
                        selectedTextElements.clear();
                        selectedTextElement = null;
                        notifySelectionChanged(null);  // Clear attributes panel after delete
                        repaint();
                    } else if (selectedArrow != null) {
                        saveUndoState();  // Save before deleting
                        arrows.remove(selectedArrow);
                        selectedArrow = null;
                        notifySelectionChanged(null);  // Clear attributes panel after delete
                        repaint();
                    } else if (selectedTextElement != null) {
                        saveUndoState();  // Save before deleting
                        textElements.remove(selectedTextElement);
                        selectedTextElement = null;
                        notifySelectionChanged(null);  // Clear attributes panel after delete
                        repaint();
                    }
                } else if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    // Clear selection and cancel any connect modes on Escape
                    clearSelection();;
                    connectMode = false;
                    clickConnectMode = false;
                    textMode = false;
                    selectedType = null;
                    connectionSource = null;
                    clickConnectWaypoints.clear();
                    setCursor(Cursor.getDefaultCursor());
                    if (cancelListener != null) {
                        cancelListener.run();
                    }
                    repaint();
                }
                // Note: Ctrl+C and Ctrl+V are handled by menu accelerators in PetriNetEditor
            }
        });
        
        // Wheel scrolls; Ctrl+wheel zooms about the pointer; Shift+wheel scrolls sideways.
        addMouseWheelListener(e -> {
            if (e.isControlDown()) {
                double rotation = e.getPreciseWheelRotation();
                if (rotation != 0) {
                    zoomAtPointer(e.getPoint(), zoomScale + (rotation < 0 ? ZOOM_STEP : -ZOOM_STEP));
                }
                e.consume();
                return;
            }
            JScrollPane pane = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, this);
            if (pane == null) return;
            JScrollBar bar = e.isShiftDown() ? pane.getHorizontalScrollBar()
                                            : pane.getVerticalScrollBar();
            if (bar == null || !bar.isVisible()) return;

            int increment = e.getScrollType() == MouseWheelEvent.WHEEL_BLOCK_SCROLL
                ? bar.getBlockIncrement()
                : Math.max(16, bar.getUnitIncrement()) * e.getScrollAmount();
            int delta = (int) Math.round(e.getPreciseWheelRotation() * increment);
            if (delta != 0) {
                bar.setValue(bar.getValue() + delta);
                e.consume();
            }
        });
    }
    
    /** Move the legend in canvas pixels; retain a viewport-relative position. */
    void moveCatalogueStatusTo(int canvasX, int canvasY) {
        Rectangle visible = getVisibleRect();
        catalogueStatusOffset = new Point(canvasX - visible.x, canvasY - visible.y);
        positionCatalogueStatus();
        // Persist the clamped position so edge dragging does not cause a jump.
        catalogueStatusOffset.setLocation(
            catalogueStatus.getX() - visible.x, catalogueStatus.getY() - visible.y);
    }

    /** Keep the legend at its chosen screen position as the diagram moves or zooms. */
    void positionCatalogueStatus() {
        Rectangle visible = getVisibleRect();
        if (visible.width <= 0 || visible.height <= 0) return;
        int width = Math.min(CatalogueStatusOverlay.WIDTH, visible.width - 16);
        if (width < 120) {
            catalogueStatus.setVisible(false);
            return;
        }
        if (!catalogueStatus.isVisible()) catalogueStatus.setVisible(true);
        int wanted = catalogueStatus.isCollapsed() ? CatalogueStatusOverlay.HEADER
            : CatalogueStatusOverlay.HEADER + CatalogueStatusOverlay.SUBTITLE
                + Math.max(1, getPlaces().size()) * CatalogueStatusOverlay.ROW_HEIGHT
                + CatalogueStatusOverlay.FOOTER;
        int height = Math.min(wanted, Math.min(320, Math.max(CatalogueStatusOverlay.HEADER, visible.height - 16)));
        int minX = visible.x + 8, minY = visible.y + 8;
        int maxX = Math.max(minX, visible.x + visible.width - width - 8);
        int maxY = Math.max(minY, visible.y + visible.height - height - 8);
        int x = catalogueStatusOffset == null ? maxX : visible.x + catalogueStatusOffset.x;
        int y = catalogueStatusOffset == null ? minY : visible.y + catalogueStatusOffset.y;
        Rectangle target = new Rectangle(
            Math.max(minX, Math.min(x, maxX)),
            Math.max(minY, Math.min(y, maxY)),
            width, height);
        if (!target.equals(catalogueStatus.getBounds())) catalogueStatus.setBounds(target);
    }

    @Override public void addNotify() {
        super.addNotify();
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
        if (catalogueStatusViewport != viewport) {
            if (catalogueStatusViewport != null)
                catalogueStatusViewport.removeChangeListener(catalogueScrollListener);
            catalogueStatusViewport = viewport;
            if (viewport != null) viewport.addChangeListener(catalogueScrollListener);
        }
        positionCatalogueStatus();
    }

    @Override public void removeNotify() {
        if (catalogueStatusViewport != null)
            catalogueStatusViewport.removeChangeListener(catalogueScrollListener);
        catalogueStatusViewport = null;
        super.removeNotify();
    }

    /** For editor checks and future visibility preferences. */
    CatalogueStatusOverlay getCatalogueStatusOverlay() { return catalogueStatus; }

    /**
     * Snap coordinate to grid
     */
    private int snapToGrid(int value) {
        return Math.round((float) value / GRID_SIZE) * GRID_SIZE;
    }
    
    private void handleMousePressed(MouseEvent e) {
        requestFocusInWindow();  // Get keyboard focus
        
        // Convert screen coordinates to canvas coordinates for zoom support
        int canvasX = toCanvasX(e.getX());
        int canvasY = toCanvasY(e.getY());
        
        if (selectedType != null) {
            // Add new element - snap CENTER to grid
            saveUndoState();  // Save before adding
            int centerX = snapToGrid(canvasX);
            int centerY = snapToGrid(canvasY);
            
            // Calculate top-left from centered position
            ProcessElement element = new ProcessElement(selectedType, 0, 0);
            int x = centerX - element.getWidth() / 2;
            int y = centerY - element.getHeight() / 2;
            element.setPosition(x, y);
            
            elements.add(element);
            selectedType = null;
            repaint();
        } else if (textMode) {
            // Add new text element
            saveUndoState();  // Save before adding
            TextElement textElement = new TextElement(canvasX, canvasY);
            textElements.add(textElement);
            textMode = false;
            setCursor(Cursor.getDefaultCursor());
            repaint();
        } else if (connectMode || clickConnectMode) {
            // Handle connection modes
            ProcessElement clickedElement = null;
            for (ProcessElement element : elements) {
                if (element.contains(canvasX, canvasY)) {
                    clickedElement = element;
                    break;
                }
            }
            
            if (clickConnectMode) {
                // Click-to-connect mode: click source, click waypoints, click target
                if (connectionSource == null) {
                    // First click: set source
                    if (clickedElement != null) {
                        connectionSource = clickedElement;
                        clickConnectWaypoints.clear();
                    }
                } else if (clickedElement != null && clickedElement != connectionSource) {
                    // Clicked on a different element: complete connection
                    completeClickConnection(clickedElement);
                } else if (clickedElement == null) {
                    // Clicked on empty space: add waypoint
                    clickConnectWaypoints.add(new Point(snapToGrid(canvasX), snapToGrid(canvasY)));
                    repaint();
                }
                // If clicked on source again, do nothing (could cancel if desired)
            } else {
                // Original drag-connect mode: just set source
                if (clickedElement != null) {
                    connectionSource = clickedElement;
                }
            }
        } else {
            // Check if clicking on a handle first (if single element is selected)
            if (selectedElements.size() == 1) {
                ProcessElement singleSelected = selectedElements.iterator().next();
                if (singleSelected.getType() == ProcessElement.Type.TRANSITION) {
                    if (singleSelected.isNearHandle(singleSelected.getLeftResizeHandle(), canvasX, canvasY)) {
                        draggingLeftHandle = true;
                        lastHandlePos = new Point(canvasX, canvasY);
                        return;
                    } else if (singleSelected.isNearHandle(singleSelected.getRightResizeHandle(), canvasX, canvasY)) {
                        draggingRightHandle = true;
                        lastHandlePos = new Point(canvasX, canvasY);
                        return;
                    } else if (singleSelected.isNearHandle(singleSelected.getRotationHandle(), canvasX, canvasY)) {
                        draggingRotationHandle = true;
                        return;
                    }
                }
            }
            
            // Check if clicking on a waypoint
            for (Arrow arrow : arrows) {
                // First check if clicking on the arrow's label (for dragging)
                if (arrow.isPointOnLabel(canvasX, canvasY)) {
                    saveUndoState();
                    selectedArrow = arrow;
                    selectedElements.clear();
                    selectedTextElement = null;
                    draggingLabel = true;
                    labelDragArrow = arrow;
                    labelDragStart = new Point(canvasX, canvasY);
                    // Store initial offset (or 0,0 if none)
                    Point currentOffset = arrow.getLabelOffset();
                    labelInitialOffset = currentOffset != null ? 
                        new Point(currentOffset.x, currentOffset.y) : new Point(0, 0);
                    notifySelectionChanged(selectedArrow);
                    repaint();
                    return;
                }
                
                Point wp = arrow.findWaypointAt(canvasX, canvasY);
                if (wp != null) {
                    draggedWaypoint = wp;
                    draggedWaypointArrow = arrow;
                    selectedArrow = arrow;
                    selectedElements.clear();  // Clear element selection only
                    notifySelectionChanged(selectedArrow);
                    repaint();
                    return;
                }
            }
            
            // Check if clicking on an already selected element
            boolean clickedOnSelection = false;
            for (ProcessElement element : selectedElements) {
                if (element.contains(canvasX, canvasY)) {
                    clickedOnSelection = true;
                    draggedElement = element;
                    
                    // Start group dragging
                    if (!e.isControlDown()) {
                        saveUndoState();  // Save before moving
                        draggingGroup = true;
                        groupDragStart = new Point(canvasX, canvasY);
                        groupInitialPositions = new ArrayList<>();
                        for (ProcessElement el : selectedElements) {
                            groupInitialPositions.add(new Point(el.getX(), el.getY()));
                        }
                        
                        // Store initial waypoint positions
                        groupInitialWaypoints = new ArrayList<>();
                        for (Arrow arrow : arrows) {
                            List<Point> waypointCopies = new ArrayList<>();
                            for (Point wp : arrow.getWaypoints()) {
                                waypointCopies.add(new Point(wp.x, wp.y));
                            }
                            groupInitialWaypoints.add(waypointCopies);
                        }
                        
                        // Store initial text element positions
                        groupInitialTextPositions = new ArrayList<>();
                        for (TextElement text : selectedTextElements) {
                            groupInitialTextPositions.add(new Point(text.getX(), text.getY()));
                        }
                    }
                    return;
                }
            }
            
            // Check if clicking on an element (not already selected)
            ProcessElement clickedElement = null;
            for (ProcessElement element : elements) {
                if (element.contains(canvasX, canvasY)) {
                    clickedElement = element;
                    break;
                }
            }
            
            if (clickedElement != null) {
                // Element clicked
                draggedElement = clickedElement;
                
                if (e.isControlDown()) {
                    // Ctrl+Click: Toggle selection
                    if (selectedElements.contains(clickedElement)) {
                        selectedElements.remove(clickedElement);
                    } else {
                        selectedElements.add(clickedElement);
                    }
                    selectedArrow = null;
                    // Notify with single element if only one selected, null otherwise
                    notifySelectionChanged(selectedElements.size() == 1 ? selectedElements.iterator().next() : null);
                } else {
                    // Regular click: select this element only
                    selectedElements.clear();
                    selectedElements.add(clickedElement);
                    selectedArrow = null;
                    selectedTextElements.clear();  // Clear text selection when clicking single element
                    selectedTextElement = null;
                    notifySelectionChanged(clickedElement);
                    
                    // Start group dragging (even for single element)
                    saveUndoState();  // Save before moving
                    draggingGroup = true;
                    groupDragStart = new Point(canvasX, canvasY);
                    groupInitialPositions = new ArrayList<>();
                    for (ProcessElement el : selectedElements) {
                        groupInitialPositions.add(new Point(el.getX(), el.getY()));
                    }
                    
                    // Store initial waypoint positions
                    groupInitialWaypoints = new ArrayList<>();
                    for (Arrow arrow : arrows) {
                        List<Point> waypointCopies = new ArrayList<>();
                        for (Point wp : arrow.getWaypoints()) {
                            waypointCopies.add(new Point(wp.x, wp.y));
                        }
                        groupInitialWaypoints.add(waypointCopies);
                    }
                    
                    // Store initial text element positions
                    groupInitialTextPositions = new ArrayList<>();
                    for (TextElement text : selectedTextElements) {
                        groupInitialTextPositions.add(new Point(text.getX(), text.getY()));
                    }
                }
                repaint();
                return;
            }
            
            // Check if clicking on a text element
            TextElement clickedText = null;
            for (TextElement textElement : textElements) {
                if (textElement.contains(canvasX, canvasY)) {
                    clickedText = textElement;
                    break;
                }
            }
            
            if (clickedText != null) {
                if (e.isControlDown()) {
                    // Ctrl+click toggles individual text annotations.
                    if (!selectedTextElements.add(clickedText)) {
                        selectedTextElements.remove(clickedText);
                    }
                    selectedTextElement = selectedTextElements.size() == 1
                        ? selectedTextElements.iterator().next() : null;
                    selectedArrow = null;
                    notifySelectionChanged(selectedTextElement);
                } else {
                    // Drag any text in the current selection to move the whole group.
                    if (!selectedTextElements.contains(clickedText)) {
                        selectedElements.clear();
                        selectedTextElements.clear();
                        selectedTextElements.add(clickedText);
                    }
                    selectedTextElement = selectedTextElements.size() == 1 ? clickedText : null;
                    selectedArrow = null;
                    draggedElement = null;

                    saveUndoState();
                    draggingGroup = true;
                    groupDragStart = new Point(canvasX, canvasY);
                    groupInitialPositions = new ArrayList<>();
                    for (ProcessElement element : selectedElements) {
                        groupInitialPositions.add(new Point(element.getX(), element.getY()));
                    }
                    groupInitialWaypoints = new ArrayList<>();
                    for (Arrow arrow : arrows) {
                        List<Point> original = new ArrayList<>();
                        for (Point waypoint : arrow.getWaypoints()) {
                            original.add(new Point(waypoint.x, waypoint.y));
                        }
                        groupInitialWaypoints.add(original);
                    }
                    groupInitialTextPositions = new ArrayList<>();
                    for (TextElement text : selectedTextElements) {
                        groupInitialTextPositions.add(new Point(text.getX(), text.getY()));
                    }
                    notifySelectionChanged(selectedTextElement);
                }
                repaint();
                return;
            }
            
            // Check if clicked near an arrow
            Arrow closestArrow = findClosestArrow(canvasX, canvasY);
            if (closestArrow != null) {
                // Check if clicking on a waypoint first
                Point wp = closestArrow.findWaypointAt(canvasX, canvasY);
                if (wp != null) {
                    // Dragging a specific waypoint
                    saveUndoState();
                    draggedWaypoint = wp;
                    draggedWaypointArrow = closestArrow;
                    selectedArrow = closestArrow;
                    selectedElements.clear();
                    notifySelectionChanged(selectedArrow);
                    repaint();
                    return;
                }
                
                // Check if arrow connects selected elements - if so, drag the group
                if (selectedElements.size() > 1 &&
                    selectedElements.contains(closestArrow.getSource()) &&
                    selectedElements.contains(closestArrow.getTarget())) {
                    // Start group dragging when clicking arrow between selected elements
                    draggingGroup = true;
                    groupDragStart = new Point(canvasX, canvasY);
                    groupInitialPositions = new ArrayList<>();
                    for (ProcessElement el : selectedElements) {
                        groupInitialPositions.add(new Point(el.getX(), el.getY()));
                    }
                    
                    // Store initial waypoint positions
                    groupInitialWaypoints = new ArrayList<>();
                    for (Arrow arrow : arrows) {
                        List<Point> waypointCopies = new ArrayList<>();
                        for (Point waypoint : arrow.getWaypoints()) {
                            waypointCopies.add(new Point(waypoint.x, waypoint.y));
                        }
                        groupInitialWaypoints.add(waypointCopies);
                    }
                    
                    // Store initial text element positions
                    groupInitialTextPositions = new ArrayList<>();
                    for (TextElement text : selectedTextElements) {
                        groupInitialTextPositions.add(new Point(text.getX(), text.getY()));
                    }
                } else if (!closestArrow.getWaypoints().isEmpty()) {
                    // Arrow has waypoints - start dragging arrow body
                    saveUndoState();
                    if (closestArrow != selectedArrow) {
                        closestArrow.clearNewlyCreatedWaypoint();
                    }
                    selectedArrow = closestArrow;
                    selectedElements.clear();
                    notifySelectionChanged(selectedArrow);
                    
                    draggingArrowBody = true;
                    arrowDragStart = new Point(canvasX, canvasY);
                    arrowInitialWaypoints = new ArrayList<>();
                    for (Point waypoint : closestArrow.getWaypoints()) {
                        arrowInitialWaypoints.add(new Point(waypoint.x, waypoint.y));
                    }
                } else {
                    // Just select the arrow - clear any newly created waypoint marker
                    if (closestArrow != selectedArrow) {
                        closestArrow.clearNewlyCreatedWaypoint();
                    }
                    selectedArrow = closestArrow;
                    selectedElements.clear();  // Clear element selection only
                    notifySelectionChanged(selectedArrow);
                }
                repaint();
                return;
            }
            
            // Clicked on empty space - cancel any active modes and start rubber band selection
            if (!e.isControlDown()) {
                clearSelection();
            }
            // Cancel connect mode and element placement
            connectMode = false;
            textMode = false;
            selectedType = null;
            connectionSource = null;
            setCursor(Cursor.getDefaultCursor());
            
            // Notify editor to reset buttons
            if (cancelListener != null) {
                cancelListener.run();
            }
            
            rubberBandStart = new Point(canvasX, canvasY);
            rubberBandRect = new Rectangle(rubberBandStart);
            repaint();
        }
    }
    
    private void handleMouseDragged(MouseEvent e) {
        // Convert screen coordinates to canvas coordinates
        int canvasX = toCanvasX(e.getX());
        int canvasY = toCanvasY(e.getY());
        
        if (draggingLeftHandle && selectedElements.size() == 1) {
            ProcessElement element = selectedElements.iterator().next();
            int dx = canvasX - lastHandlePos.x;
            int dy = canvasY - lastHandlePos.y;
            element.resizeFromLeft(dx, dy);
            lastHandlePos = new Point(canvasX, canvasY);
            repaint();
        } else if (draggingRightHandle && selectedElements.size() == 1) {
            ProcessElement element = selectedElements.iterator().next();
            int dx = canvasX - lastHandlePos.x;
            int dy = canvasY - lastHandlePos.y;
            element.resizeFromRight(dx, dy);
            lastHandlePos = new Point(canvasX, canvasY);
            repaint();
        } else if (draggingRotationHandle && selectedElements.size() == 1) {
            ProcessElement element = selectedElements.iterator().next();
            element.rotateTowards(canvasX, canvasY);
            repaint();
        } else if (draggedWaypoint != null) {
            // Drag waypoint - snap to grid
            draggedWaypoint.x = snapToGrid(canvasX);
            draggedWaypoint.y = snapToGrid(canvasY);
            repaint();
        } else if (draggingLabel && labelDragArrow != null) {
            // Drag arrow label offset
            int dx = canvasX - labelDragStart.x;
            int dy = canvasY - labelDragStart.y;
            labelDragArrow.setLabelOffset(labelInitialOffset.x + dx, labelInitialOffset.y + dy);
            repaint();
        } else if (draggingArrowBody && selectedArrow != null && arrowDragStart != null) {
            // Drag all waypoints of the arrow together
            int dx = canvasX - arrowDragStart.x;
            int dy = canvasY - arrowDragStart.y;
            
            List<Point> waypoints = selectedArrow.getWaypoints();
            for (int i = 0; i < waypoints.size(); i++) {
                Point initialPos = arrowInitialWaypoints.get(i);
                waypoints.get(i).x = snapToGrid(initialPos.x + dx);
                waypoints.get(i).y = snapToGrid(initialPos.y + dy);
            }
            repaint();
        } else if (draggingGroup && groupDragStart != null) {
            // Drag all selected elements together AND their arrow waypoints
            // Calculate raw offset
            int rawDx = canvasX - groupDragStart.x;
            int rawDy = canvasY - groupDragStart.y;
            
            // Snap the first element's CENTER position to determine snapped offset
            // Calculate dx/dy based on either process elements or text elements
            int dx = rawDx;
            int dy = rawDy;
            
            if (!groupInitialPositions.isEmpty()) {
                ProcessElement firstElement = selectedElements.iterator().next();
                Point firstInitialPos = groupInitialPositions.get(0);
                
                // Calculate center position
                int centerX = firstInitialPos.x + firstElement.getWidth() / 2 + rawDx;
                int centerY = firstInitialPos.y + firstElement.getHeight() / 2 + rawDy;
                
                // Snap center to grid
                int snappedCenterX = snapToGrid(centerX);
                int snappedCenterY = snapToGrid(centerY);
                
                // Calculate snapped deltas based on center movement
                dx = snappedCenterX - (firstInitialPos.x + firstElement.getWidth() / 2);
                dy = snappedCenterY - (firstInitialPos.y + firstElement.getHeight() / 2);
                
                int i = 0;
                for (ProcessElement element : selectedElements) {
                    Point initialPos = groupInitialPositions.get(i);
                    element.setPosition(initialPos.x + dx, initialPos.y + dy);
                    i++;
                }
                
                // Also move waypoints of arrows connected to selected elements
                for (Arrow arrow : arrows) {
                    // Move waypoints if both source and target are in selection
                    if (selectedElements.contains(arrow.getSource()) && 
                        selectedElements.contains(arrow.getTarget())) {
                        for (Point wp : arrow.getWaypoints()) {
                            // Find initial position of this waypoint
                            int arrowIndex = arrows.indexOf(arrow);
                            int wpIndex = arrow.getWaypoints().indexOf(wp);
                            wp.x = groupInitialWaypoints.get(arrowIndex).get(wpIndex).x + dx;
                            wp.y = groupInitialWaypoints.get(arrowIndex).get(wpIndex).y + dy;
                        }
                    }
                }
            }
            // Text-only groups use the raw delta so their original spacing is maintained.

            // Move selected text elements
            if (groupInitialTextPositions != null) {
                int i = 0;
                for (TextElement text : selectedTextElements) {
                    if (i < groupInitialTextPositions.size()) {
                        Point initialPos = groupInitialTextPositions.get(i);
                        text.setPosition(initialPos.x + dx, initialPos.y + dy);
                    }
                    i++;
                }
            }
            
            repaint();
        } else if (rubberBandStart != null) {
            // Update rubber band rectangle
            int x = Math.min(rubberBandStart.x, canvasX);
            int y = Math.min(rubberBandStart.y, canvasY);
            int width = Math.abs(canvasX - rubberBandStart.x);
            int height = Math.abs(canvasY - rubberBandStart.y);
            rubberBandRect = new Rectangle(x, y, width, height);
            repaint();
        }
    }
    
    private void handleMouseReleased(MouseEvent e) {
        // Convert screen coordinates to canvas coordinates
        int canvasX = toCanvasX(e.getX());
        int canvasY = toCanvasY(e.getY());
        
        if (draggingLeftHandle || draggingRightHandle || draggingRotationHandle) {
            draggingLeftHandle = false;
            draggingRightHandle = false;
            draggingRotationHandle = false;
            lastHandlePos = null;
        } else if (draggedWaypoint != null) {
            // Waypoint was moved - clear newly created marker
            if (draggedWaypointArrow != null) {
                draggedWaypointArrow.clearNewlyCreatedWaypoint();
            }
            draggedWaypoint = null;
            draggedWaypointArrow = null;
        } else if (draggingArrowBody) {
            // Arrow body was moved - clear newly created marker
            if (selectedArrow != null) {
                selectedArrow.clearNewlyCreatedWaypoint();
            }
            draggingArrowBody = false;
            arrowDragStart = null;
            arrowInitialWaypoints = null;
        } else if (draggingLabel) {
            // Finish label dragging
            draggingLabel = false;
            labelDragArrow = null;
            labelDragStart = null;
            labelInitialOffset = null;
            notifyChange();  // Mark as changed so label offset is saved
        } else if (draggingGroup) {
            draggingGroup = false;
            groupDragStart = null;
            groupInitialPositions = null;
            groupInitialWaypoints = null;
            groupInitialTextPositions = null;
            draggedElement = null;
            updateCanvasSize();  // Allow wheel scrolling to reach repositioned text.
        } else if (connectMode && connectionSource != null) {
            // Complete connection
            for (ProcessElement element : elements) {
                if (element.contains(canvasX, canvasY) && element != connectionSource) {
                    // Validate: T_in transitions can ONLY connect to Places
                    if (connectionSource.getType() == ProcessElement.Type.TRANSITION) {
                        String label = connectionSource.getLabel();
                        boolean isTIn = label != null && label.startsWith("T_in_");
                        
                        if (isTIn && element.getType() != ProcessElement.Type.PLACE) {
                            JOptionPane.showMessageDialog(this,
                                "Cannot connect T_in transition '" + connectionSource.getLabel() + "' to '" + element.getLabel() + "'.\n" +
                                "T_in transitions can ONLY connect to Places.\n" +
                                "Routing decisions (to Terminate, other transitions, etc.) must come from T_out transitions.",
                                "Invalid Connection",
                                JOptionPane.ERROR_MESSAGE);
                            
                            // Cancel connect mode
                            connectMode = false;
                            connectionSource = null;
                            setCursor(Cursor.getDefaultCursor());
                            if (cancelListener != null) {
                                cancelListener.run();
                            }
                            repaint();
                            return;
                        }
                    }
                    
                    // Validate: T_out transitions with TERMINATION cannot have outgoing arrows
                    if (connectionSource.getType() == ProcessElement.Type.TRANSITION) {
                        String label = connectionSource.getLabel();
                        String nodeType = connectionSource.getNodeType();
                        String nodeValue = connectionSource.getNodeValue();
                        
                        boolean isTOut = label != null && label.startsWith("T_out_");
                        boolean isTermination = (nodeType != null && nodeType.toUpperCase().contains("TERMINATE")) ||
                                               (nodeValue != null && nodeValue.toUpperCase().contains("TERMINATE"));
                        
                        if (isTOut && isTermination) {
                            JOptionPane.showMessageDialog(this,
                                "Cannot create outgoing arrow from T_out transition '" + connectionSource.getLabel() + "'.\n" +
                                "TERMINATION transitions should not have outgoing connections.\n" +
                                "This would introduce logical errors in the Petri net.",
                                "Invalid Connection",
                                JOptionPane.ERROR_MESSAGE);
                            
                            // Cancel connect mode
                            connectMode = false;
                            connectionSource = null;
                            setCursor(Cursor.getDefaultCursor());
                            if (cancelListener != null) {
                                cancelListener.run();
                            }
                            repaint();
                            return;
                        }
                    }
                    
                    saveUndoState();  // Save before adding arrow
                    Arrow newArrow = new Arrow(connectionSource, element);
                    arrows.add(newArrow);
                    fixTransitionType(connectionSource); fixTransitionType(element);   // an arc to or from a place sets T_in / T_out
                    
                    // Select the newly created arrow so it's visible (red highlight)
                    selectedArrow = newArrow;
                    selectedElements.clear(); // Clear element selection
                    
                    // Auto-cancel connect mode after drawing arrow
                    connectMode = false;
                    setCursor(Cursor.getDefaultCursor());
                    if (cancelListener != null) {
                        cancelListener.run();
                    }
                    break;
                }
            }
            connectionSource = null;
            repaint();
        } else if (rubberBandStart != null && rubberBandRect != null) {
            // Finalize rubber band selection
            if (e.isControlDown()) {
                // Add to existing selection
                for (ProcessElement element : elements) {
                    Point center = element.getCenter();
                    if (rubberBandRect.contains(center)) {
                        selectedElements.add(element);
                    }
                }
                // Also select text elements
                for (TextElement textElement : textElements) {
                    Point textCenter = new Point(textElement.getX(), textElement.getY());
                    if (rubberBandRect.contains(textCenter)) {
                        selectedTextElements.add(textElement);
                    }
                }
            } else {
                // Replace selection
                selectedElements.clear();
                selectedTextElements.clear();
                for (ProcessElement element : elements) {
                    Point center = element.getCenter();
                    if (rubberBandRect.contains(center)) {
                        selectedElements.add(element);
                    }
                }
                // Also select text elements
                for (TextElement textElement : textElements) {
                    Point textCenter = new Point(textElement.getX(), textElement.getY());
                    if (rubberBandRect.contains(textCenter)) {
                        selectedTextElements.add(textElement);
                    }
                }
            }
            
            rubberBandStart = null;
            rubberBandRect = null;
            selectedArrow = null;  // Clear arrow selection
            selectedTextElement = null;  // Clear single text selection
            repaint();
        }
        
        draggedElement = null;
    }
    
    private void handleDoubleClick(MouseEvent e) {
        // Convert screen coordinates to canvas coordinates
        int canvasX = toCanvasX(e.getX());
        int canvasY = toCanvasY(e.getY());
        
        // Check if double-clicked on a text element
        for (TextElement textElement : textElements) {
            if (textElement.contains(canvasX, canvasY)) {
                showTextEditDialog(textElement);
                return;
            }
        }
        
        // Check if double-clicked on an element
        for (ProcessElement element : elements) {
            if (element.contains(canvasX, canvasY)) {
                showPropertiesDialog(element);
                return;
            }
        }
        
        // Check if double-clicked on a waypoint - delete it
        for (Arrow arrow : arrows) {
            Point wp = arrow.findWaypointAt(canvasX, canvasY);
            if (wp != null) {
                // Double-clicked on waypoint - delete it
                saveUndoState();
                arrow.removeWaypoint(wp);
                repaint();
                return;
            }
        }
        
        // Check if double-clicked near an arrow - add control point
        Arrow closestArrow = findClosestArrow(canvasX, canvasY);
        if (closestArrow != null) {
            // Add control point at click position (snapped to grid)
            saveUndoState();
            closestArrow.addWaypoint(snapToGrid(canvasX), snapToGrid(canvasY));
            selectedArrow = closestArrow;
            notifySelectionChanged(closestArrow);
            repaint();
        }
    }
    
    private void handleRightClick(MouseEvent e) {
        // Convert screen coordinates to canvas coordinates
        int canvasX = toCanvasX(e.getX());
        int canvasY = toCanvasY(e.getY());
        
        // Check if right-clicked on a waypoint
        for (Arrow arrow : arrows) {
            Point wp = arrow.findWaypointAt(canvasX, canvasY);
            if (wp != null) {
                showWaypointMenu(e, arrow, wp);
                return;
            }
        }
        
        // A shape under the pointer wins over arrows: arrows are hit-tested along the line
        // between element centres, which runs through the middle of every place and transition.
        for (ProcessElement element : elements) {
            if (element.contains(canvasX, canvasY)) {
                selectedArrow = null;
                if (!selectedElements.contains(element)) {
                    selectedElements.clear();
                    selectedElements.add(element);
                }
                showElementContextMenu(e);
                repaint();
                return;
            }
        }
        
        // Check if right-clicked on an arrow
        Arrow clickedArrow = findClosestArrow(canvasX, canvasY);
        if (clickedArrow != null) {
            selectedArrow = clickedArrow;
            selectedElements.clear();  // Clear element selection
            showArrowContextMenu(e, clickedArrow, canvasX, canvasY);
            repaint();
            return;
        }
    }
    
    private void showWaypointMenu(MouseEvent e, Arrow arrow, Point waypoint) {
        JPopupMenu popup = new JPopupMenu();
        JMenuItem deleteItem = new JMenuItem("Delete Control Point");
        deleteItem.addActionListener(ev -> {
            saveUndoState();  // Save before removing waypoint
            arrow.removeWaypoint(waypoint);
            repaint();
        });
        popup.add(deleteItem);
        popup.show(this, e.getX(), e.getY());  // Keep screen coordinates for popup
    }
    
    private void showArrowContextMenu(MouseEvent e, Arrow arrow, int canvasX, int canvasY) {
        JPopupMenu menu = new JPopupMenu();
        lastContextMenu = menu;
        
        JMenuItem addWaypointItem = new JMenuItem("Add Control Point");
        addWaypointItem.addActionListener(ev -> {
            // Add waypoint at the click position - snap to grid
            saveUndoState();  // Save before adding waypoint
            arrow.addWaypoint(snapToGrid(canvasX), snapToGrid(canvasY));
            selectedArrow = arrow;
            repaint();
        });
        menu.add(addWaypointItem);
        
        // Add Reset Label Position if label has an offset
        if (arrow.hasLabelOffset()) {
            JMenuItem resetLabelItem = new JMenuItem("Reset Label Position");
            resetLabelItem.addActionListener(ev -> {
                saveUndoState();
                arrow.clearLabelOffset();
                repaint();
            });
            menu.add(resetLabelItem);
        }
        
        JMenuItem propertiesItem = new JMenuItem("Properties...");
        propertiesItem.addActionListener(ev -> {
            showArrowPropertiesDialog(arrow);
        });
        menu.add(propertiesItem);
        
        menu.addSeparator();
        
        JMenuItem deleteItem = new JMenuItem("Delete");
        deleteItem.addActionListener(ev -> {
            saveUndoState();  // Save before deleting
            arrows.remove(arrow);
            selectedArrow = null;
            repaint();
        });
        menu.add(deleteItem);
        
        menu.show(this, e.getX(), e.getY());
    }
    
    private void addDeployMenu(JPopupMenu menu, ProcessElement place) {
        JMenu deployTo = new JMenu("Deploy to");
        String current = nodeFor(place);
        List<ServiceRegistry.Node> nodes = ServiceRegistry.infrastructureNodes(definitionLocation);
        if (nodes.isEmpty()) { JMenuItem none = new JMenuItem("No infrastructure nodes found"); none.setEnabled(false); deployTo.add(none); }
        for (ServiceRegistry.Node node : nodes) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(node.describe(), node.node.equals(current));
            item.addActionListener(ev -> assignNode(place, node.node));
            deployTo.add(item);
        }
        menu.add(deployTo);
        JMenuItem panel = new JMenuItem("Deploy panel...");
        panel.setEnabled(deployAction != null);
        panel.addActionListener(ev -> deployAction.run());
        menu.add(panel);
    }

    /** Last context menu shown (kept for checks of right-click behaviour). */
    JPopupMenu lastContextMenu;

    private void showElementContextMenu(MouseEvent e) {
        JPopupMenu menu = new JPopupMenu();
        lastContextMenu = menu;
        if (selectedElements.size() == 1 && selectedElements.iterator().next().getType() == ProcessElement.Type.PLACE) {
            ProcessElement place = selectedElements.iterator().next();
            addDeployMenu(menu, place);
            menu.addSeparator();
            // The place's own service is seen and finished from here; a service the catalogue lacks is added from here too.
            // Only a domain's catalogue takes services, so on the standard catalogue both wait for Choose/Create catalogue.
            boolean domain = serviceRegistry.hasDomainCatalogue();
            String first = "The standard catalogue is not changed: choose or create this process's catalogue first.";
            JMenuItem chooseCatalogue = new JMenuItem(EditorFrame.CHOOSE_CREATE_CATALOGUE);
            chooseCatalogue.addActionListener(ev -> chooseCatalogue(this));
            menu.add(chooseCatalogue);
            JMenuItem editService = new JMenuItem(serviceRegistry.editServiceLabel());
            editService.setEnabled(serviceRegistry.domainContract(place) != null);
            if (!domain) editService.setToolTipText(first);
            editService.addActionListener(ev -> ServiceDefinitionDialog.open(this, this, place, true));
            menu.add(editService);
            JMenuItem addService = new JMenuItem(serviceRegistry.createServiceLabel());
            addService.setEnabled(domain);
            if (!domain) addService.setToolTipText(first);
            addService.addActionListener(ev -> ServiceDefinitionDialog.open(this, this, place, false));
            menu.add(addService);
            menu.addSeparator();
        }
        
        JMenuItem propertiesItem = new JMenuItem("Properties...");
        propertiesItem.addActionListener(ev -> {
            if (selectedElements.size() == 1) {
                showPropertiesDialog(selectedElements.iterator().next());
            }
        });
        menu.add(propertiesItem);
        
        JMenuItem deleteItem = new JMenuItem("Delete");
        deleteItem.addActionListener(ev -> {
            saveUndoState();  // Save before deleting
            for (ProcessElement element : new HashSet<>(selectedElements)) {
                deleteElement(element);
            }
            selectedElements.clear();
            notifySelectionChanged(null);  // Clear attributes panel after delete
            repaint();
        });
        menu.add(deleteItem);
        
        menu.show(this, e.getX(), e.getY());
    }
    
    public void showPropertiesDialog(ProcessElement element) {
        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this), 
                                     "Element Properties", true);
        dialog.setLayout(new BorderLayout());
        
        JPanel panel = new JPanel(new GridLayout(0, 2, 5, 5));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        
        // Label
        panel.add(new JLabel("Label:"));
        JTextField labelField = new JTextField(element.getLabel(), 30);
        labelField.setPreferredSize(new Dimension(300, 25));
        panel.add(labelField);
        
        JTextField instanceField = new JTextField(element.getServiceInstance(), 30);
        JTextField serviceField = null;
        JTextField operationField = null;
        JTextField nodeTypeField = null;
        JTextField nodeValueField = null;
        
        if (element.getType() == ProcessElement.Type.PLACE) {
            panel.add(new JLabel("Service:"));
            serviceField = new JTextField(element.getService(), 30);
            serviceField.setPreferredSize(new Dimension(300, 25));
            serviceField.setEditable(false);
            panel.add(serviceField);
            panel.add(new JLabel("Deployment instance:"));
            instanceField.setEditable(false);
            panel.add(instanceField);
            
            panel.add(new JLabel("Operations:"));
            String operationsStr = String.join(", ", element.getOperations());
            operationField = new JTextField(operationsStr, 30);
            operationField.setPreferredSize(new Dimension(300, 25));
            operationField.setEditable(false);
            panel.add(operationField);
            panel.add(new JLabel("Service contract:"));
            panel.add(new JLabel("Select service / operation / instance in Attributes."));
        } else {
            panel.add(new JLabel("Node Type:"));
            nodeTypeField = new JTextField(element.getNodeType(), 30);
            nodeTypeField.setPreferredSize(new Dimension(300, 25));
            panel.add(nodeTypeField);
            
            panel.add(new JLabel("Node Value:"));
            nodeValueField = new JTextField(element.getNodeValue(), 30);
            nodeValueField.setPreferredSize(new Dimension(300, 25));
            panel.add(nodeValueField);
        }
        
        dialog.add(panel, BorderLayout.CENTER);
        
        JPanel buttonPanel = new JPanel();
        JButton okButton = new JButton("OK");
        final JTextField finalServiceField = serviceField;
        final JTextField finalOperationField = operationField;
        final JTextField finalNodeTypeField = nodeTypeField;
        final JTextField finalNodeValueField = nodeValueField;
        
        okButton.addActionListener(e -> {
            String newLabel = labelField.getText().trim();
            
            // Validate label
            if (newLabel.isEmpty()) {
                JOptionPane.showMessageDialog(dialog,
                    "Label cannot be empty!",
                    "Invalid Label",
                    JOptionPane.ERROR_MESSAGE);
                return;
            }
            
            if (isLabelDuplicate(newLabel, element)) {
                JOptionPane.showMessageDialog(dialog,
                    "Label '" + newLabel + "' is already used by another element!\nPlease choose a unique label.",
                    "Duplicate Label",
                    JOptionPane.ERROR_MESSAGE);
                return;
            }
            
            // Save undo state before changing
            saveUndoState();
            
            element.setLabel(newLabel);
            if (element.getType() == ProcessElement.Type.PLACE) {
                element.setService(finalServiceField.getText());
                element.setServiceInstance(instanceField.getText().trim());
                

            } else {
                element.setNodeType(finalNodeTypeField.getText());
                element.setNodeValue(finalNodeValueField.getText());
            }
            repaint();
            dialog.dispose();
        });
        buttonPanel.add(okButton);
        
        JButton cancelButton = new JButton("Cancel");
        cancelButton.addActionListener(e -> dialog.dispose());
        buttonPanel.add(cancelButton);
        
        dialog.add(buttonPanel, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }
    
 // =========================================================================
 // REPLACEMENT FOR Canvas.java - showArrowPropertiesDialog method (lines 939-983)
 // =========================================================================
 // This is a MINIMAL change - only the Guard Condition field becomes a dropdown.
 // No auto-populate, no extra logic.
 // =========================================================================

     private void showArrowPropertiesDialog(Arrow arrow) {
         JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this), 
                                      "Arrow Properties", true);
         dialog.setLayout(new BorderLayout());
         
         JPanel panel = new JPanel(new GridLayout(4, 2, 5, 5));
         panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
         
         // Label
         panel.add(new JLabel("Label:"));
         JTextField labelField = new JTextField(arrow.getLabel());
         panel.add(labelField);
         
         // Guard: only arcs leaving a T_out are tested; elsewhere a guard can only be cleared.
         boolean guardApplies = GuardEditing.applies(this, arrow);
         panel.add(new JLabel("Guard Condition:"));
         JComboBox<String> conditionCombo = new JComboBox<>(GuardEditing.CONDITIONS);
         conditionCombo.setSelectedItem(GuardEditing.shown(arrow));
         panel.add(conditionCombo);
         
         // Decision Value
         panel.add(new JLabel("Decision Value:"));
         JTextField decisionValueField = new JTextField(arrow.getDecisionValue());
         panel.add(decisionValueField);
         conditionCombo.addActionListener(e -> {
             boolean value = GuardEditing.takesValue(conditionCombo.getSelectedItem());
             if (!value) decisionValueField.setText("");
             decisionValueField.setEnabled(guardApplies && value);
         });
         decisionValueField.setEnabled(guardApplies && GuardEditing.takesValue(conditionCombo.getSelectedItem()));
         JButton clearGuardButton = new JButton("Clear guard");
         if (!guardApplies) {
             conditionCombo.setEnabled(false);
             decisionValueField.setEnabled(false);
             conditionCombo.setToolTipText(GuardEditing.NOT_HERE);
             decisionValueField.setToolTipText(GuardEditing.NOT_HERE);
             JLabel note = new JLabel(GuardEditing.NOT_HERE + (GuardEditing.guarded(arrow) ? ": this arc's guard is never tested." : "."));
             note.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
             dialog.add(note, BorderLayout.NORTH);
             clearGuardButton.setEnabled(GuardEditing.guarded(arrow));
             clearGuardButton.addActionListener(e -> {
                 saveUndoState();
                 GuardEditing.clear(arrow);
                 labelField.setText(arrow.getLabel());
                 conditionCombo.setSelectedItem(GuardEditing.NONE);
                 decisionValueField.setText("");
                 clearGuardButton.setEnabled(false);
                 notifySelectionChanged(arrow);
                 repaint();
             });
         }
         
         // Endpoint
         panel.add(new JLabel("Endpoint:"));
         JTextField endpointField = new JTextField(arrow.getEndpoint());
         panel.add(endpointField);
         
         dialog.add(panel, BorderLayout.CENTER);
         
         JPanel buttonPanel = new JPanel();
         JButton okButton = new JButton("OK");
         okButton.addActionListener(e -> {
             saveUndoState();
             arrow.setLabel(labelField.getText());
             if (guardApplies) {
                 String condition = (String) conditionCombo.getSelectedItem();
                 if (GuardEditing.NONE.equals(condition) || GuardEditing.OTHERWISE.equals(condition)) GuardEditing.choose(arrow, condition);
                 else { arrow.setGuardCondition(condition); arrow.setDecisionValue(decisionValueField.getText()); }
             }
             arrow.setEndpoint(endpointField.getText());
             notifySelectionChanged(arrow);
             repaint();
             dialog.dispose();
         });
         buttonPanel.add(okButton);
         if (!guardApplies) buttonPanel.add(clearGuardButton);
         
         JButton cancelButton = new JButton("Cancel");
         cancelButton.addActionListener(e -> dialog.dispose());
         buttonPanel.add(cancelButton);
         
         dialog.add(buttonPanel, BorderLayout.SOUTH);
         dialog.pack();
         dialog.setLocationRelativeTo(this);
         dialog.setVisible(true);
     }
    
    private void showTextEditDialog(TextElement textElement) {
        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this), 
                                     "Edit Text", true);
        dialog.setLayout(new BorderLayout());
        
        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        
        panel.add(new JLabel("Text:"), BorderLayout.NORTH);
        JTextField textField = new JTextField(textElement.getText(), 30);
        panel.add(textField, BorderLayout.CENTER);
        
        dialog.add(panel, BorderLayout.CENTER);
        
        JPanel buttonPanel = new JPanel();
        JButton okButton = new JButton("OK");
        okButton.addActionListener(e -> {
            saveUndoState();  // Save before changing text
            textElement.setText(textField.getText());
            repaint();
            dialog.dispose();
        });
        buttonPanel.add(okButton);
        
        JButton cancelButton = new JButton("Cancel");
        cancelButton.addActionListener(e -> dialog.dispose());
        buttonPanel.add(cancelButton);
        
        dialog.add(buttonPanel, BorderLayout.SOUTH);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }
    
    private Arrow findClosestArrow(int x, int y) {
        double minDistance = 15; // Threshold for selection (increased for easier clicking)
        Arrow closest = null;
        
        for (Arrow arrow : arrows) {
            Point sourceCenter = arrow.getSource().getCenter();
            Point targetCenter = arrow.getTarget().getCenter();
            
            // Build path with waypoints
            List<Point> path = new ArrayList<>();
            path.add(sourceCenter);
            path.addAll(arrow.getWaypoints());
            path.add(targetCenter);
            
            // Check distance to each segment
            for (int i = 0; i < path.size() - 1; i++) {
                Point p1 = path.get(i);
                Point p2 = path.get(i + 1);
                double dist = distanceToSegment(x, y, p1.x, p1.y, p2.x, p2.y);
                if (dist < minDistance) {
                    minDistance = dist;
                    closest = arrow;
                }
            }
        }
        
        return closest;
    }
    
    private double distanceToSegment(int px, int py, int x1, int y1, int x2, int y2) {
        double A = px - x1;
        double B = py - y1;
        double C = x2 - x1;
        double D = y2 - y1;
        
        double dot = A * C + B * D;
        double lenSq = C * C + D * D;
        double param = -1;
        
        if (lenSq != 0) param = dot / lenSq;
        
        double xx, yy;
        
        if (param < 0) {
            xx = x1;
            yy = y1;
        } else if (param > 1) {
            xx = x2;
            yy = y2;
        } else {
            xx = x1 + param * C;
            yy = y1 + param * D;
        }
        
        double dx = px - xx;
        double dy = py - yy;
        return Math.sqrt(dx * dx + dy * dy);
    }
    
    private void deleteElement(ProcessElement element) {
        elements.remove(element);
        // Remove all arrows connected to this element
        arrows.removeIf(arrow -> arrow.getSource() == element || arrow.getTarget() == element);
    }
    
    public void clearSelection() {
        selectedElements.clear();
        selectedTextElements.clear();
        selectedArrow = null;
        selectedTextElement = null;
        // Don't notify listener - attributes panel keeps showing last selection
        // Panel only updates when user clicks on a new object
    }
    
    /**
     * Clear selection AND update the attributes panel to show "No selection"
     * Use this only when explicitly wanting to clear the panel (e.g., delete, clear canvas)
     */
    public void clearSelectionAndNotify() {
        selectedElements.clear();
        selectedTextElements.clear();
        selectedArrow = null;
        selectedTextElement = null;
        notifySelectionChanged(null);
    }
    
    /** Small label at the lower right of each place naming the node it runs on (dashed while unsaved). */
    /** A generator that sets the initial marking shows it on the diagram: "M0 x2" above it. */
    private void drawGeneratorRoles(Graphics2D g2) {
        Font previous = g2.getFont();
        g2.setFont(previous.deriveFont(Font.BOLD, 10f));
        FontMetrics metrics = g2.getFontMetrics();
        for (ProcessElement generator : elements) {
            if (generator.getType() != ProcessElement.Type.EVENT_GENERATOR) continue;
            String badge = generatorBadge(generator);
            if (badge == null) continue;
            int w = metrics.stringWidth(badge) + 8, h = metrics.getHeight();
            int x = generator.getX() + generator.getWidth() / 2 - w / 2, y = generator.getY() - h - 3;
            g2.setColor(new Color(237, 228, 255));
            g2.fillRoundRect(x, y, w, h, 8, 8);
            g2.setColor(new Color(90, 50, 160));
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(x, y, w, h, 8, 8);
            g2.drawString(badge, x + 4, y + metrics.getAscent());
            // A marking over several arcs (or with a count) shows each arc's share: "x1" a third of the way along it.
            GeneratorRole role = generatorRole(generator);
            boolean perArc = role.marks.size() > 1;
            for (Mark m : role.marks) if (m.arc.getTokens() != null) perArc = true;
            if (!perArc) continue;
            for (Mark m : role.marks) {
                // On the arc's last stretch, just above it, where it enters its T_in.
                ProcessElement t = m.arc.getTarget();
                List<Point> bends = m.arc.getWaypoints();
                Point from = bends.isEmpty() ? new Point(generator.getX() + generator.getWidth() / 2, generator.getY() + generator.getHeight() / 2) : bends.get(bends.size() - 1);
                Point to = new Point(t.getX() + t.getWidth() / 2, t.getY() + t.getHeight() / 2);
                String share = "\u00d7" + m.count;
                int sw = metrics.stringWidth(share) + 8;
                int sx = (from.x + to.x) / 2 - sw / 2, sy = (from.y + to.y) / 2 - h - 2;
                g2.setColor(new Color(237, 228, 255));
                g2.fillRoundRect(sx, sy, sw, h, 8, 8);
                g2.setColor(new Color(90, 50, 160));
                g2.drawRoundRect(sx, sy, sw, h, 8, 8);
                g2.drawString(share, sx + 4, sy + metrics.getAscent());
            }
        }
        g2.setFont(previous);
    }

    private void drawDeploymentNodes(Graphics2D g2) {
        Font previous = g2.getFont();
        g2.setFont(previous.deriveFont(Font.BOLD, 10f));
        FontMetrics metrics = g2.getFontMetrics();
        for (ProcessElement place : getPlaces()) {
            String node = nodeFor(place);
            if (node.isEmpty()) continue;
            boolean pending = hasPendingNode(place);
            int w = metrics.stringWidth(node) + 8, h = metrics.getHeight();
            int x = place.getX() + place.getWidth() - w / 2, y = place.getY() + place.getHeight() - h / 2;
            g2.setColor(pending ? new Color(255, 243, 205) : new Color(225, 238, 255));
            g2.fillRoundRect(x, y, w, h, 8, 8);
            g2.setColor(pending ? new Color(176, 112, 0) : new Color(40, 80, 150));
            g2.setStroke(pending ? new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {3f, 2f}, 0f) : new BasicStroke(1f));
            g2.drawRoundRect(x, y, w, h, 8, 8);
            g2.drawString(node, x + 4, y + metrics.getAscent());
        }
        g2.setStroke(new BasicStroke(1));
        g2.setFont(previous);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        positionCatalogueStatus();
        // Work on a copy: the overlay child is painted afterwards in unscaled screen pixels.
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        
        // The model is positioned within an extensible scrollable view.
        // Its stored coordinates remain unchanged by panning and zooming.
        g2.translate(viewOriginX, viewOriginY);
        g2.scale(zoomScale, zoomScale);

        int left = (int) Math.floor(-viewOriginX / zoomScale);
        int top = (int) Math.floor(-viewOriginY / zoomScale);
        int right = (int) Math.ceil((getWidth() - viewOriginX) / zoomScale) + GRID_SIZE;
        int bottom = (int) Math.ceil((getHeight() - viewOriginY) / zoomScale) + GRID_SIZE;
        int gridLeft = Math.floorDiv(left, GRID_SIZE) * GRID_SIZE;
        int gridTop = Math.floorDiv(top, GRID_SIZE) * GRID_SIZE;

        // Show the grid in the view-only margins as well as the model area.
        g2.setColor(new Color(173, 216, 230, 100));
        g2.setStroke(new BasicStroke((float) (0.5f / zoomScale)));
        for (int x = gridLeft; x < right; x += GRID_SIZE) {
            g2.drawLine(x, gridTop, x, bottom);
        }
        for (int y = gridTop; y < bottom; y += GRID_SIZE) {
            g2.drawLine(gridLeft, y, right, y);
        }

        g2.setStroke(new BasicStroke(1));
        
        // Draw arrows first (behind elements)
        for (Arrow arrow : arrows) {
            boolean isSelected = (arrow == selectedArrow);
            boolean connectsSelected = selectedElements.contains(arrow.getSource()) && 
                                       selectedElements.contains(arrow.getTarget()) &&
                                       selectedElements.size() > 1;
            
            arrow.draw(g2, isSelected || connectsSelected);
            
            // Draw red highlight overlay if selected OR if connects selected elements
            if (isSelected || connectsSelected) {
                g2.setColor(new Color(255, 0, 0, 100));
                g2.setStroke(new BasicStroke(4));
                Point p1 = arrow.getSource().getCenter();
                Point p2 = arrow.getTarget().getCenter();
                g2.drawLine(p1.x, p1.y, p2.x, p2.y);
                g2.setStroke(new BasicStroke(1));
            }
        }
        
        // Draw elements
        for (ProcessElement element : elements) {
            boolean isSelected = selectedElements.contains(element);
            element.draw(g2, isSelected);
        }
        
        drawDeploymentNodes(g2);
        drawGeneratorRoles(g2);

        // Draw warning indicators for incomplete Places
        g2.setStroke(new BasicStroke(2));
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.PLACE) {
                String service = element.getService();
                List<String> operations = element.getOperations();
                
                // Check if Place is incomplete
                boolean missingService = (service == null || service.trim().isEmpty());
                boolean missingOperations = (operations == null || operations.isEmpty());
                
                if (missingService || missingOperations) {
                    // Draw red warning dot in top-right corner of the Place
                    int dotSize = 10;
                    int dotX = element.getX() + element.getWidth() - dotSize + 2;
                    int dotY = element.getY() - 2;
                    
                    // Draw red circle with white border
                    g2.setColor(Color.RED);
                    g2.fillOval(dotX, dotY, dotSize, dotSize);
                    g2.setColor(Color.WHITE);
                    g2.drawOval(dotX, dotY, dotSize, dotSize);
                }
            }
        }
        g2.setStroke(new BasicStroke(1));
        
        // Draw handles AFTER all elements (so they appear on top)
        for (ProcessElement element : elements) {
            if (selectedElements.contains(element) && element.getType() == ProcessElement.Type.TRANSITION) {
                element.drawHandles(g2);
            }
        }
        
        // Draw text elements
        for (TextElement textElement : textElements) {
            boolean isSelected = (textElement == selectedTextElement) || selectedTextElements.contains(textElement);
            textElement.draw(g2, isSelected);
        }
        
        // Draw rubber band selection rectangle
        if (rubberBandRect != null) {
            g2.setColor(new Color(100, 100, 255, 50));  // Semi-transparent blue
            g2.fill(rubberBandRect);
            g2.setColor(new Color(100, 100, 255, 150));  // Darker blue border
            g2.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{5.0f}, 0.0f));
            g2.draw(rubberBandRect);
            g2.setStroke(new BasicStroke(1));
        }
        
        // Draw connection line if in connect mode (drag mode)
        if (connectMode && connectionSource != null && mousePos != null) {
            g2.setColor(Color.BLUE);
            g2.setStroke(new BasicStroke(2, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{10.0f}, 0.0f));
            Point sourceCenter = connectionSource.getCenter();
            g2.drawLine(sourceCenter.x, sourceCenter.y, mousePos.x, mousePos.y);
            g2.setStroke(new BasicStroke(1));
        }
        
        // Draw click-connect preview with waypoints
        if (clickConnectMode && connectionSource != null) {
            g2.setColor(Color.BLUE);
            g2.setStroke(new BasicStroke(2, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10.0f, new float[]{10.0f}, 0.0f));
            
            Point prevPoint = connectionSource.getCenter();
            
            // Draw lines through all waypoints
            for (Point wp : clickConnectWaypoints) {
                g2.drawLine(prevPoint.x, prevPoint.y, wp.x, wp.y);
                prevPoint = wp;
            }
            
            // Draw line to current mouse position
            if (mousePos != null) {
                g2.drawLine(prevPoint.x, prevPoint.y, mousePos.x, mousePos.y);
            }
            
            g2.setStroke(new BasicStroke(1));
            
            // Draw waypoint markers
            g2.setColor(new Color(0, 100, 255));
            for (Point wp : clickConnectWaypoints) {
                g2.fillOval(wp.x - 4, wp.y - 4, 8, 8);
            }
            
            // Draw source highlight
            g2.setColor(new Color(0, 150, 0, 100));
            Point sc = connectionSource.getCenter();
            g2.fillOval(sc.x - 8, sc.y - 8, 16, 16);
        }
        
        // Draw animated tokens on top of everything
        if (!animatedTokenStates.isEmpty() || !discardedCounts.isEmpty()) {
            drawAnimatedTokens(g2);
        }
        g2.dispose();
    }
    
    /**
     * Draw animated tokens at their current positions based on phase.
     * This includes both traveling tokens and buffered tokens at T_in.
     */
    private void drawAnimatedTokens(Graphics2D g2) {
        // First, draw buffered tokens at T_in transitions
        drawBufferedTokensAtTIn(g2);
        
        // Draw accumulated terminated tokens at Terminate nodes
        drawTerminatedTokens(g2);
        drawDiscardedTokens(g2);
        drawRefusedTokens(g2);
        
        // Keep moving and in-place tokens individual. Completed tokens are rendered once per version at
        // their destination with a count, rather than spread into an ever-growing row of circles.
        List<Point> positions = new ArrayList<>();
        List<Color> colors = new ArrayList<>();
        for (TokenAnimState state : animatedTokenStates.values()) {
            // Skip tokens that aren't visible yet or are buffered
            if (state.phase == null || state.phase == Phase.BUFFERED_AT_TIN
                    || state.phase == Phase.REFUSED_AT_TIN || state.phase == Phase.REFUSAL_FAILED) {
                continue;
            }
            
            // Both completed and consumed termination states are handled by drawTerminatedTokens.
            // In particular, AT_TERMINATE must not also be drawn as individual overlapping circles.
            if (state.phase == Phase.AT_TERMINATE ||
                    (state.phase == Phase.CONSUMED && state.terminateNodeId != null)) {
                continue;
            }
            
            Point pos = calculateTokenPosition(state);
            if (pos != null) {
                positions.add(pos);
                colors.add(tokenColors.getOrDefault(state.tokenId, getVersionColor(state.version)));
            }
        }
        List<Point> spread = spreadOverlapping(positions);
        for (int i = 0; i < spread.size(); i++) {
            Point p = spread.get(i);
            drawToken(g2, p.x, p.y, colors.get(i));
        }
    }

    // Temporary admission refusals are not discarded tokens. One amber marker per T_in, outside
    // the queue bar; a terminal FAILED is represented only by the persistent marker at its recorded location.
    static Map<String, Integer> refusedCounts(Map<String, TokenAnimState> states) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        for (TokenAnimState state : states.values())
            if (state.phase == Phase.REFUSED_AT_TIN && state.tInId != null) counts.merge(state.tInId, 1, Integer::sum);
        return counts;
    }

    private void drawRefusedTokens(Graphics2D g2) {
        Graphics2D marker = (Graphics2D) g2.create();
        try {
            marker.setColor(new Color(0xd97706));
            marker.setStroke(new BasicStroke(1.8f));
            marker.setFont(new Font("SansSerif", Font.BOLD, 11));
            for (Map.Entry<String, Integer> entry : refusedCounts(animatedTokenStates).entrySet()) {
                ProcessElement element = findElementByIdOrLabel(entry.getKey());
                if (element == null) continue;
                Point c = getElementCenter(element);
                int x = c.x - element.getWidth() / 2 - 24, y = c.y - 12;
                marker.drawOval(x - 7, y - 7, 14, 14);
                marker.drawLine(x - 4, y - 4, x + 4, y + 4);
                marker.drawLine(x - 4, y + 4, x + 4, y - 4);
                String label = String.valueOf(entry.getValue());
                marker.drawString(label, x - marker.getFontMetrics().stringWidth(label) / 2, y + 20);
            }
        } finally { marker.dispose(); }
    }

    /** Tokens within a few pixels of each other are spread 12 px apart, centred on where they were. */
    static List<Point> spreadOverlapping(List<Point> positions) {
        List<Point> spread = new ArrayList<>();
        for (Point p : positions) spread.add(new Point(p));
        boolean[] done = new boolean[positions.size()];
        for (int i = 0; i < positions.size(); i++) {
            if (done[i]) continue;
            List<Integer> group = new ArrayList<>();
            for (int j = i; j < positions.size(); j++)
                if (!done[j] && positions.get(i).distance(positions.get(j)) < 6) { group.add(j); done[j] = true; }
            for (int k = 0; k < group.size(); k++) spread.get(group.get(k)).x += (int) Math.round((k - (group.size() - 1) / 2.0) * 12);
        }
        return spread;
    }
    
    /**
     * Draw buffered tokens stacked inside T_in transitions.
     * Tokens are arranged in a neat stack inside the transition bar.
     */
    private void drawBufferedTokensAtTIn(Graphics2D g2) {
        if (tInBufferStates == null || tInBufferStates.isEmpty()) return;
        
        int tokenSize = 8;   // Smaller tokens to fit inside transition
        int spacing = 2;     // Tight spacing
        
        for (Map.Entry<String, List<BufferedToken>> entry : tInBufferStates.entrySet()) {
            String tInId = entry.getKey();
            List<BufferedToken> buffer = entry.getValue();
            
            if (buffer == null || buffer.isEmpty()) continue;
            
            // Find the T_in transition element
            ProcessElement tIn = findTransitionByLabel(tInId);
            if (tIn == null) continue;
            
            // Get transition bounds
            int tInX = tIn.getX();
            int tInY = tIn.getY();
            int tInWidth = tIn.getWidth();
            int tInHeight = tIn.getHeight();
            Point tInCenter = getElementCenter(tIn);
            
            // Transitions are typically vertical bars (narrow width, taller height)
            boolean isVertical = tInHeight > tInWidth;
            
            // Calculate how many tokens can fit inside
            int maxTokensInside;
            if (isVertical) {
                maxTokensInside = Math.max(1, (tInHeight - 4) / (tokenSize + spacing));
            } else {
                maxTokensInside = Math.max(1, (tInWidth - 4) / (tokenSize + spacing));
            }
            
            // Draw tokens inside the transition
            int visibleCount = Math.min(buffer.size(), maxTokensInside);
            
            for (int i = 0; i < visibleCount; i++) {
                BufferedToken bt = buffer.get(i);
                Color color = getVersionColor(bt.version);
                
                int x, y;
                if (isVertical) {
                    // Stack vertically inside the bar, centered horizontally
                    x = tInCenter.x;
                    // Start from top, stack downward
                    int totalStackHeight = visibleCount * (tokenSize + spacing) - spacing;
                    int startY = tInCenter.y - totalStackHeight / 2 + tokenSize / 2;
                    y = startY + i * (tokenSize + spacing);
                } else {
                    // Stack horizontally inside the bar, centered vertically
                    y = tInCenter.y;
                    int totalStackWidth = visibleCount * (tokenSize + spacing) - spacing;
                    int startX = tInCenter.x - totalStackWidth / 2 + tokenSize / 2;
                    x = startX + i * (tokenSize + spacing);
                }
                
                // Draw the buffered token
                drawBufferedToken(g2, x, y, color, tokenSize);
            }
            
            // Draw overflow count badge if more tokens than can fit
            if (buffer.size() > maxTokensInside) {
                int badgeX, badgeY;
                if (isVertical) {
                    // Badge to the left of transition
                    badgeX = tInX - 24;
                    badgeY = tInCenter.y - 7;
                } else {
                    // Badge above transition
                    badgeX = tInCenter.x - 11;
                    badgeY = tInY - 16;
                }
                g2.setColor(new Color(50, 50, 50, 220));
                g2.fillRoundRect(badgeX, badgeY, 22, 14, 4, 4);
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("SansSerif", Font.BOLD, 9));
                g2.drawString(String.valueOf(buffer.size()), badgeX + 4, badgeY + 11);
            }
        }
    }
    
    /**
     * Draw a single buffered token (compact style for buffer visualization)
     */
    private void drawBufferedToken(Graphics2D g2, int x, int y, Color color, int size) {
        // Subtle glow
        g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 30));
        g2.fillOval(x - size/2 - 2, y - size/2 - 2, size + 4, size + 4);
        
        // Token body
        g2.setColor(color);
        g2.fillOval(x - size/2, y - size/2, size, size);
        
        // Border
        g2.setColor(color.darker());
        g2.setStroke(new BasicStroke(1.0f));
        g2.drawOval(x - size/2, y - size/2, size, size);
        g2.setStroke(new BasicStroke(1));
    }
    
    /**
     * Count completed tokens by their replay version. Keeping this independent of drawing makes
     * the markers deterministic even when the animator's state map changes iteration order.
     */
    static Map<String, Integer> terminatedCountsByVersion(List<TokenAnimState> tokens) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        if (tokens != null) {
            for (TokenAnimState token : tokens) {
                if (token != null) counts.merge(token.version == null ? "" : token.version, 1, Integer::sum);
            }
        }
        return counts;
    }

    /**
     * Draw one colour marker per version at each termination destination, with the number of
     * completed tokens underneath. Counts are derived from the current replay snapshot, so
     * seeking backwards also reduces them correctly. Movement and join buffers are unchanged.
     */
    // Terminal outcomes are accumulated outside the active token/queue state.
    private void drawDiscardedTokens(Graphics2D g2) {
        Graphics2D marker = (Graphics2D) g2.create();
        try {
            marker.setFont(new Font("SansSerif", Font.BOLD, 11));
            marker.setStroke(new BasicStroke(1.8f));
            marker.setColor(new Color(0xA33B35));
            for (Map.Entry<String, Integer> entry : discardedCounts.entrySet()) {
                ProcessElement element = findElementByIdOrLabel(entry.getKey());
                if (element == null) continue;
                Point center = getElementCenter(element);
                int x = center.x, y = center.y + element.getHeight() / 2 + 18;
                // When the same transition also terminates successful tokens, keep the symbols apart.
                if (terminatedTokenStates.containsKey(entry.getKey())) x += 85;
                marker.drawOval(x - 7, y - 7, 14, 14);
                marker.drawLine(x - 4, y - 4, x + 4, y + 4);
                marker.drawLine(x - 4, y + 4, x + 4, y - 4);
                String label = entry.getValue() + " discarded";
                marker.drawString(label, x - marker.getFontMetrics().stringWidth(label) / 2, y + 20);
            }
        } finally { marker.dispose(); }
    }

    private void drawTerminatedTokens(Graphics2D g2) {
        if (terminatedTokenStates == null || terminatedTokenStates.isEmpty()) return;

        Font originalFont = g2.getFont();
        try {
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics metrics = g2.getFontMetrics();
            final int maxPerRow = 4;
            final int spacingX = 32;
            final int spacingY = 37;

            for (Map.Entry<String, List<TokenAnimState>> entry : terminatedTokenStates.entrySet()) {
                Map<String, Integer> counts = terminatedCountsByVersion(entry.getValue());
                if (counts.isEmpty()) continue;

                ProcessElement terminateNode = findTerminateNodeByLabel(entry.getKey());
                // A T_out can itself be the termination node, without a separate Terminate element.
                if (terminateNode == null) terminateNode = findElementByIdOrLabel(entry.getKey());
                if (terminateNode == null) continue;

                Point center = getElementCenter(terminateNode);
                int markerY = center.y + terminateNode.getHeight() / 2 + 18;
                int index = 0;
                for (Map.Entry<String, Integer> count : counts.entrySet()) {
                    int row = index / maxPerRow;
                    int column = index % maxPerRow;
                    int rowSize = Math.min(maxPerRow, counts.size() - row * maxPerRow);
                    int x = center.x + (int) Math.round((column - (rowSize - 1) / 2.0) * spacingX);
                    int y = markerY + row * spacingY;

                    drawToken(g2, x, y, getVersionColor(count.getKey()));

                    String label = Integer.toString(count.getValue());
                    g2.setColor(new Color(45, 45, 45));
                    g2.drawString(label, x - metrics.stringWidth(label) / 2, y + 20);
                    index++;
                }
            }
        } finally {
            g2.setFont(originalFont);
        }
    }

    /**
     * Get color for a version string
     */
    /** The replay's version colours, the same as its legend (v001 red, v002 blue, ...). */
    private Color getVersionColor(String version) {
        return TokenAnimator.versionColor(version);
    }

    /**
     * Calculate token position based on its animation phase
     */
    private Point calculateTokenPosition(TokenAnimState state) {
        if (state == null || state.phase == null) return null;
        
        switch (state.phase) {
            case AT_EVENT_GENERATOR:
                // Token at Event Generator
                ProcessElement eventGen = findEventGeneratorByLabel(state.eventGenId);
                if (eventGen != null) {
                    return getElementCenter(eventGen);
                } else {
                    System.out.println("AT_EVENT_GENERATOR_DEBUG: token=" + state.tokenId + 
                        " eventGenId=" + state.eventGenId + " NOT FOUND");
                }
                break;
                
            case TRAVELING_TO_TIN:
                // Interpolate from Event Generator to T_in - follow arrow path if it has waypoints
                ProcessElement eg = findEventGeneratorByLabel(state.eventGenId);
                ProcessElement tIn = findTransitionByLabel(state.tInId);
                
                // DEBUG: Log if elements not found
                if (eg == null || tIn == null) {
                    System.out.println("TRAVELING_TO_TIN_DEBUG: token=" + state.tokenId + 
                        " eventGenId=" + state.eventGenId + " (found=" + (eg != null) + ")" +
                        " tInId=" + state.tInId + " (found=" + (tIn != null) + ")" +
                        " progress=" + state.progress);
                }
                
                if (eg != null && tIn != null) {
                    // Find the arrow connecting event generator to T_in
                    Arrow egToTinArrow = findArrowBetween(eg, tIn);
                    if (egToTinArrow != null && !egToTinArrow.getWaypoints().isEmpty()) {
                        // Follow the arrow's path including waypoints
                        return interpolateAlongArrowPath(egToTinArrow, state.progress);
                    } else {
                        // Direct line (no waypoints)
                        Point start = getElementCenter(eg);
                        Point end = getElementCenter(tIn);
                        return interpolate(start, end, state.progress);
                    }
                }
                break;
                
            case REFUSED_AT_TIN:
            case REFUSAL_FAILED:
                ProcessElement refusedAt = findTransitionByLabel(state.tInId);
                return refusedAt == null ? null : getElementCenter(refusedAt);

            case BUFFERED_AT_TIN:
                // Buffered tokens are drawn separately by drawBufferedTokensAtTIn
                return null;
                
            case TRAVELING_TO_PLACE:
                // Interpolate from T_in to Place
                ProcessElement tInStart = findTransitionByLabel(state.tInId);
                ProcessElement place = findPlaceByName(state.currentPlaceId);
                if (tInStart != null && place != null) return travelAlong(tInStart, place, state.progress);
                break;
                
            case AT_PLACE:
                // Token at Place center
                ProcessElement atPlace = findPlaceByName(state.currentPlaceId);
                if (atPlace != null) {
                    return getElementCenter(atPlace);
                }
                break;
                
            case TRAVELING_TO_TOUT:
                // Interpolate from Place to T_out
                // Try using fromElementId/toElementId first (more reliable)
                ProcessElement fromElemTout = findElementByIdOrLabel(state.fromElementId);
                ProcessElement toElemTout = findElementByIdOrLabel(state.toElementId);
                if (fromElemTout != null && toElemTout != null) return travelAlong(fromElemTout, toElemTout, state.progress);
                // Fallback to original lookup
                ProcessElement fromPlaceToTout = findPlaceByName(state.currentPlaceId);
                ProcessElement tOutDest = findTransitionByLabel(state.tOutId);
                if (fromPlaceToTout != null && tOutDest != null) return travelAlong(fromPlaceToTout, tOutDest, state.progress);
                break;
                
            case REROUTING_TO_TIN:
            case TRAVELING_TO_NEXT_TIN:
                // Interpolate from T_out to next T_in - follow arrow path if it has waypoints
                // Try using fromElementId/toElementId first (more reliable)
                ProcessElement fromElemNext = findElementByIdOrLabel(state.fromElementId);
                ProcessElement toElemNext = findElementByIdOrLabel(state.toElementId);
                if (fromElemNext != null && toElemNext != null) {
                    // Try to find arrow for waypoints
                    Arrow arrowFromTo = findArrowBetween(fromElemNext, toElemNext);
                    if (arrowFromTo != null && !arrowFromTo.getWaypoints().isEmpty()) {
                        return interpolateAlongArrowPath(arrowFromTo, state.progress);
                    } else {
                        Point start = getElementCenter(fromElemNext);
                        Point end = getElementCenter(toElemNext);
                        return interpolate(start, end, state.progress);
                    }
                }
                // Fallback to original lookup
                ProcessElement tOutElem = findTransitionByLabel(state.tOutId);
                ProcessElement nextTIn = findTransitionByLabel(state.nextTInId);
                
                // DEBUG: Log if elements not found
                if (tOutElem == null || nextTIn == null) {
                    System.out.println("TRAVEL_DEBUG: token=" + state.tokenId + 
                        " tOutId=" + state.tOutId + " (found=" + (tOutElem != null) + ")" +
                        " nextTInId=" + state.nextTInId + " (found=" + (nextTIn != null) + ")" +
                        " fromElementId=" + state.fromElementId + " toElementId=" + state.toElementId +
                        " progress=" + state.progress);
                }
                
                if (tOutElem != null && nextTIn != null) {
                    // Find the arrow connecting these elements
                    Arrow connectingArrow = findArrowBetween(tOutElem, nextTIn);
                    if (connectingArrow != null && !connectingArrow.getWaypoints().isEmpty()) {
                        // Follow the arrow's path including waypoints
                        return interpolateAlongArrowPath(connectingArrow, state.progress);
                    } else {
                        // Direct line (no waypoints)
                        Point start = getElementCenter(tOutElem);
                        Point end = getElementCenter(nextTIn);
                        return interpolate(start, end, state.progress);
                    }
                }
                break;
                
            case TRAVELING_TO_TERMINATE:
                // Interpolate from T_out to Terminate node
                // Try using fromElementId/toElementId first
                ProcessElement fromElemTerm = findElementByIdOrLabel(state.fromElementId);
                ProcessElement toElemTerm = findElementByIdOrLabel(state.toElementId);
                if (fromElemTerm != null && toElemTerm != null) return travelAlong(fromElemTerm, toElemTerm, state.progress);
                // Fallback
                ProcessElement tOutForTerminate = findTransitionByLabel(state.tOutId);
                ProcessElement terminateNode = findTerminateNodeByLabel(state.terminateNodeId);
                if (tOutForTerminate != null && terminateNode != null) return travelAlong(tOutForTerminate, terminateNode, state.progress);
                break;
                
            case AT_TERMINATE:
                // Token at Terminate node (briefly visible before disappearing)
                ProcessElement atTerminate = findTerminateNodeByLabel(state.terminateNodeId);
                if (atTerminate == null) atTerminate = findElementByIdOrLabel(state.terminateNodeId);   // ended at its T_out
                if (atTerminate != null) {
                    return getElementCenter(atTerminate);
                }
                break;
                
            case CONSUMED:
                // Token consumed - not visible
                return null;
        }
        
        return null;
    }
    
    /**
     * Find an Event Generator element by its label
     */
    public ProcessElement findEventGeneratorByLabel(String label) {
        if (label == null) return null;
        
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.EVENT_GENERATOR) {
                if (label.equals(element.getLabel())) {
                    return element;
                }
            }
        }
        return null;
    }
    
    /**
     * Find a Terminate node element by its label
     */
    public ProcessElement findTerminateNodeByLabel(String label) {
        if (label == null) return null;
        
        for (ProcessElement element : elements) {
            // Check if element is a Terminate node by its label or node_type/node_value
            String nodeType = element.getNodeType();
            String nodeValue = element.getNodeValue();
            boolean isTermination = (nodeType != null && nodeType.toUpperCase().contains("TERMINATE")) ||
                                   (nodeValue != null && nodeValue.toUpperCase().contains("TERMINATE")) ||
                                   (element.getLabel() != null && element.getLabel().toLowerCase().contains("terminate")) ||
                                   element.isSignalNode();   // a Signal node ends the token here too
            
            if (isTermination && label.equals(element.getLabel())) {
                return element;
            }
        }
        return null;
    }
    
    /**
     * Interpolate between two points
     */
    private Point interpolate(Point start, Point end, double t) {
        t = Math.max(0, Math.min(1, t)); // Clamp to 0-1
        int x = (int)(start.x + (end.x - start.x) * t);
        int y = (int)(start.y + (end.y - start.y) * t);
        return new Point(x, y);
    }
    
    /**
     * Find an arrow connecting source element to target element
     */
    private Arrow findArrowBetween(ProcessElement source, ProcessElement target) {
        for (Arrow arrow : arrows) {
            if (arrow.getSource() == source && arrow.getTarget() == target) {
                return arrow;
            }
        }
        return null;
    }
    
    /**
     * Interpolate along an arrow's full path (source -> waypoints -> target)
     * @param arrow The arrow to follow
     * @param progress 0.0 to 1.0 progress along the path
     * @return The interpolated point
     */
    /** A token moving from one element to the next follows the arc between them, bends included, or a straight line if there is none. */
    Point travelAlong(ProcessElement from, ProcessElement to, double progress) {
        Arrow arc = findArrowBetween(from, to);
        if (arc != null && !arc.getWaypoints().isEmpty()) return interpolateAlongArrowPath(arc, progress);
        return interpolate(getElementCenter(from), getElementCenter(to), progress);
    }

    private Point interpolateAlongArrowPath(Arrow arrow, double progress) {
        // Build the full path: source center -> waypoints -> target center
        List<Point> path = new ArrayList<>();
        path.add(arrow.getSource().getCenter());
        path.addAll(arrow.getWaypoints());
        path.add(arrow.getTarget().getCenter());
        
        if (path.size() < 2) {
            return path.isEmpty() ? null : path.get(0);
        }
        
        // Calculate total path length
        double totalLength = 0;
        double[] segmentLengths = new double[path.size() - 1];
        for (int i = 0; i < path.size() - 1; i++) {
            Point p1 = path.get(i);
            Point p2 = path.get(i + 1);
            segmentLengths[i] = Math.sqrt(Math.pow(p2.x - p1.x, 2) + Math.pow(p2.y - p1.y, 2));
            totalLength += segmentLengths[i];
        }
        
        if (totalLength == 0) {
            return path.get(0);
        }
        
        // Find position at progress along total length
        double targetDistance = progress * totalLength;
        double accumulatedDistance = 0;
        
        for (int i = 0; i < segmentLengths.length; i++) {
            if (accumulatedDistance + segmentLengths[i] >= targetDistance) {
                // We're in this segment
                double segmentProgress = segmentLengths[i] > 0 ? 
                    (targetDistance - accumulatedDistance) / segmentLengths[i] : 0;
                return interpolate(path.get(i), path.get(i + 1), segmentProgress);
            }
            accumulatedDistance += segmentLengths[i];
        }
        
        // At the end
        return path.get(path.size() - 1);
    }
    
    /**
     * Draw a single animated token - smaller, no label
     */
    private void drawToken(Graphics2D g2, int x, int y, Color color) {
        int baseSize = 12;  // Smaller token
        
        // Subtle pulse effect
        float pulse = (float)(1.0 + 0.08 * Math.sin(tokenPulsePhase));
        int size = (int)(baseSize * pulse);
        
        // Glow effect
        g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 40));
        g2.fillOval(x - size/2 - 3, y - size/2 - 3, size + 6, size + 6);
        
        // Token body
        g2.setColor(color);
        g2.fillOval(x - size/2, y - size/2, size, size);
        
        // Border
        g2.setColor(color.darker());
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawOval(x - size/2, y - size/2, size, size);
        g2.setStroke(new BasicStroke(1));
    }
    
    public void setSelectedType(ProcessElement.Type type) {
        this.selectedType = type;
        setCursor(type != null ? Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR) : Cursor.getDefaultCursor());
    }
    
    public void setConnectMode(boolean connect) {
        this.connectMode = connect;
        this.clickConnectMode = false;  // Ensure click-connect is off
        setCursor(connect ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
        if (!connect) {
            connectionSource = null;
            clickConnectWaypoints.clear();
        }
    }
    
    /**
     * Set click-to-connect mode: click source, click to add waypoints, click target to complete.
     * Press Escape to cancel.
     */
    public void setClickConnectMode(boolean connect) {
        this.clickConnectMode = connect;
        this.connectMode = false;  // Ensure drag-connect is off
        setCursor(connect ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
        if (!connect) {
            connectionSource = null;
            clickConnectWaypoints.clear();
        }
    }
    
    /**
     * Complete a click-to-connect connection with the given target element.
     * Includes validation and adds waypoints to the arrow.
     */
    private void completeClickConnection(ProcessElement target) {
        // Validate: T_in transitions can ONLY connect to Places
        if (connectionSource.getType() == ProcessElement.Type.TRANSITION) {
            String label = connectionSource.getLabel();
            boolean isTIn = label != null && label.startsWith("T_in_");
            
            if (isTIn && target.getType() != ProcessElement.Type.PLACE) {
                JOptionPane.showMessageDialog(this,
                    "Cannot connect T_in transition '" + connectionSource.getLabel() + "' to '" + target.getLabel() + "'.\n" +
                    "T_in transitions can ONLY connect to Places.\n" +
                    "Routing decisions (to Terminate, other transitions, etc.) must come from T_out transitions.",
                    "Invalid Connection",
                    JOptionPane.ERROR_MESSAGE);
                cancelClickConnect();
                return;
            }
        }
        
        // Validate: T_out transitions with TERMINATION cannot have outgoing arrows
        if (connectionSource.getType() == ProcessElement.Type.TRANSITION) {
            String label = connectionSource.getLabel();
            String nodeType = connectionSource.getNodeType();
            String nodeValue = connectionSource.getNodeValue();
            
            boolean isTOut = label != null && label.startsWith("T_out_");
            boolean isTermination = (nodeType != null && nodeType.toUpperCase().contains("TERMINATE")) ||
                                   (nodeValue != null && nodeValue.toUpperCase().contains("TERMINATE"));
            
            if (isTOut && isTermination) {
                JOptionPane.showMessageDialog(this,
                    "Cannot create outgoing arrow from T_out transition '" + connectionSource.getLabel() + "'.\n" +
                    "TERMINATION transitions should not have outgoing connections.\n" +
                    "This would introduce logical errors in the Petri net.",
                    "Invalid Connection",
                    JOptionPane.ERROR_MESSAGE);
                cancelClickConnect();
                return;
            }
        }
        
        // Create the arrow with waypoints
        saveUndoState();
        Arrow newArrow = new Arrow(connectionSource, target);
        
        // Add all the waypoints
        for (Point wp : clickConnectWaypoints) {
            newArrow.addWaypoint(wp.x, wp.y);
        }
        
        arrows.add(newArrow);
        fixTransitionType(connectionSource); fixTransitionType(target);   // an arc to or from a place sets T_in / T_out
        
        // Select the newly created arrow
        selectedArrow = newArrow;
        selectedElements.clear();
        
        // Reset for next connection (stay in click-connect mode)
        connectionSource = null;
        clickConnectWaypoints.clear();
        
        if (selectionListener != null) {
            selectionListener.onSelectionChanged(newArrow);
        }
        
        repaint();
    }
    
    /**
     * Cancel click-connect mode and reset state
     */
    private void cancelClickConnect() {
        clickConnectMode = false;
        connectionSource = null;
        clickConnectWaypoints.clear();
        setCursor(Cursor.getDefaultCursor());
        if (cancelListener != null) {
            cancelListener.run();
        }
        repaint();
    }
    
    public void setTextMode(boolean text) {
        this.textMode = text;
        setCursor(text ? Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR) : Cursor.getDefaultCursor());
    }
    
    // Public getters for external access
    public List<ProcessElement> getElements() {
        return elements;
    }
    
    public List<Arrow> getArrows() {
        return arrows;
    }
    
    public List<TextElement> getTextElements() {
        return textElements;
    }
    
    /**
     * Set animated token states for visualization
     * @param states Map of tokenId -> TokenAnimState
     * @param colors Map of tokenId -> Color
     */
    public void setAnimatedTokenStates(Map<String, TokenAnimState> states, Map<String, Color> colors) {
        this.animatedTokenStates = states != null ? states : new HashMap<>();
        this.tokenColors = colors != null ? colors : new HashMap<>();
        this.discardedCounts = java.util.Collections.emptyMap();
        repaint();
    }
    
    /**
     * Set buffer states at T_in transitions
     * @param bufferStates Map of T_in label -> list of buffered tokens
     */
    public void setTInBufferStates(Map<String, List<BufferedToken>> bufferStates) {
        this.tInBufferStates = bufferStates != null ? bufferStates : new HashMap<>();
        repaint();
    }
    
    /**
     * Set both token states and buffer states together (for synchronized updates)
     */
    public void setAnimationState(
            Map<String, TokenAnimState> states,
            Map<String, Color> colors,
            Map<String, List<BufferedToken>> bufferStates) {
        this.animatedTokenStates = states != null ? states : new HashMap<>();
        this.tokenColors = colors != null ? colors : new HashMap<>();
        this.tInBufferStates = bufferStates != null ? bufferStates : new HashMap<>();
        this.discardedCounts = java.util.Collections.emptyMap();
        
        // Accumulate terminated tokens by terminate node
        this.terminatedTokenStates.clear();
        if (states != null) {
            for (TokenAnimState state : states.values()) {
                // Track tokens that have terminated (AT_TERMINATE or CONSUMED with terminateNodeId)
                if (state.terminateNodeId != null && 
                    (state.phase == Phase.AT_TERMINATE || 
                     state.phase == Phase.CONSUMED)) {
                    terminatedTokenStates
                        .computeIfAbsent(state.terminateNodeId, k -> new ArrayList<>())
                        .add(state);
                }
            }
        }
        
        repaint();
    }
    
    /**
     * Set animation state from an AnimationSnapshot (single source of truth).
     * This is the preferred method - use animator.getAnimationSnapshotAt(time) to get the snapshot.
     */
    Map<String, Integer> displayedDiscardedCounts() {
        return new java.util.TreeMap<>(discardedCounts);
    }

    public void setAnimationSnapshot(AnimationSnapshot snapshot, Map<String, Color> colors) {
        if (snapshot == null) {
            clearAnimatedTokens();
            return;
        }
        setAnimationState(snapshot.tokenStates, colors, snapshot.bufferStates);
        this.discardedCounts = snapshot.discardedCounts;
        repaint();
    }
    
    /**
     * Old method for compatibility - not used by new animation
     */
    public void setAnimatedTokens(Map<String, String> positions, Map<String, Color> colors) {
        // Convert to new format - just put tokens at places
        this.animatedTokenStates.clear();
        this.discardedCounts = java.util.Collections.emptyMap();
        this.tokenColors = colors != null ? colors : new HashMap<>();
        repaint();
    }
    
    /**
     * Clear animated tokens and buffer states
     */
    public void clearAnimatedTokens() {
        this.animatedTokenStates.clear();
        this.tokenColors.clear();
        this.tInBufferStates.clear();
        this.terminatedTokenStates.clear();
        this.discardedCounts = java.util.Collections.emptyMap();
        repaint();
    }
    
    /**
     * Set token pulse phase for animation effect
     */
    public void setTokenPulsePhase(float phase) {
        this.tokenPulsePhase = phase;
    }
    
    /**
     * Find a place element by its service name or label
     */
    public ProcessElement findPlaceByName(String name) {
        if (name == null) return null;
        
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.PLACE) {
                String service = element.getService();
                String label = element.getLabel();
                
                // Direct matches
                if (name.equals(service) || name.equals(label)) {
                    return element;
                }
                
                // Try with/without _Place suffix
                if (name.equals(label + "_Place") || (label + "_Place").equals(name)) {
                    return element;
                }
                
                // Service name match
                if (service != null && service.equals(name)) {
                    return element;
                }
                
                // Try stripping _Place suffix from search name
                String nameWithoutSuffix = name.endsWith("_Place") ? 
                    name.substring(0, name.length() - 6) : name;
                if (nameWithoutSuffix.equals(label) || nameWithoutSuffix.equals(service)) {
                    return element;
                }
                
                // Try matching service without _Place suffix
                if (service != null) {
                    String serviceWithoutSuffix = service.endsWith("_Place") ?
                        service.substring(0, service.length() - 6) : service;
                    if (nameWithoutSuffix.equals(serviceWithoutSuffix)) {
                        return element;
                    }
                }
            }
        }
        return null;
    }
    
    /**
     * Find a transition element by its label.
     * Handles service-to-label mapping for T_in/T_out transitions.
     * 
     * When instrumentation generates T_out_P1 (from service P1_Place),
     * but topology labels it T_out_NS_Green (from place label NS_Green),
     * this method resolves the mapping.
     */
    public ProcessElement findTransitionByLabel(String label) {
        if (label == null) return null;
        
        // First try exact match
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.TRANSITION) {
                if (label.equals(element.getLabel())) {
                    return element;
                }
            }
        }
        
        // If not found and it's a T_in_ or T_out_ transition, try service-to-label mapping
        // Instrumentation uses service names (P1_Place → T_out_P1)
        // Topology uses place labels (NS_Green → T_out_NS_Green)
        if (label.startsWith("T_in_") || label.startsWith("T_out_")) {
            String prefix = label.startsWith("T_in_") ? "T_in_" : "T_out_";
            String placePart = label.substring(prefix.length()); // "P1" from "T_out_P1"
            
            // Find the place that has this as its service base name
            // e.g., placePart="P1" matches service="P1_Place"
            for (ProcessElement place : elements) {
                if (place.getType() == ProcessElement.Type.PLACE) {
                    String service = place.getService();
                    if (service != null) {
                        // Check if service matches (P1_Place for P1, or just P1)
                        String serviceBase = service.endsWith("_Place") ? 
                            service.substring(0, service.length() - 6) : service;
                        if (placePart.equals(serviceBase) || placePart.equals(service)) {
                            // Found the place - now look for transition with place's LABEL
                            String placeLabel = place.getLabel();
                            if (placeLabel != null && !placeLabel.equals(placePart)) {
                                // Labels differ - look for T_out_NS_Green instead of T_out_P1
                                String mappedLabel = prefix + placeLabel;
                                for (ProcessElement transition : elements) {
                                    if (transition.getType() == ProcessElement.Type.TRANSITION) {
                                        if (mappedLabel.equals(transition.getLabel())) {
                                            return transition;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        
        return null;
    }
    
    /**
     * Find any element by ID or label - flexible lookup for animation
     * Tries multiple matching strategies to find the element.
     */
    public ProcessElement findElementByIdOrLabel(String idOrLabel) {
        if (idOrLabel == null || idOrLabel.isEmpty()) return null;
        
        for (ProcessElement element : elements) {
            // Exact ID match
            if (idOrLabel.equals(element.getId())) {
                return element;
            }
            // Exact label match
            if (idOrLabel.equals(element.getLabel())) {
                return element;
            }
            // Service name match (for places)
            if (element.getType() == ProcessElement.Type.PLACE) {
                String service = element.getService();
                if (idOrLabel.equals(service)) {
                    return element;
                }
                // Try with/without _Place suffix
                if (service != null && service.endsWith("_Place")) {
                    String serviceBase = service.substring(0, service.length() - 6);
                    if (idOrLabel.equals(serviceBase)) {
                        return element;
                    }
                }
            }
        }
        return null;
    }
    
    /**
     * Get center point of an element
     */
    public Point getElementCenter(ProcessElement element) {
        if (element == null) return null;
        return new Point(
            element.getX() + element.getWidth() / 2,
            element.getY() + element.getHeight() / 2
        );
    }
    
    public List<ProcessElement> getSelectedElements() {
        return new ArrayList<>(selectedElements);
    }
    
    public void startConnection() {
        setConnectMode(true);
    }
    
    public void clearAll() {
        elements.clear();
        arrows.clear();
        selectedElements.clear();
        selectedArrow = null;
        repaint();
    }
    
    private final ServiceRegistry serviceRegistry = new ServiceRegistry();
    private String serviceDeploymentReference = "";
    /** Catalogue of a process that has not been deployed yet; once deployed, the deployment names it. */
    private String catalogueReference = "";
    /** The launcher a picture of a combined run names (kept as written), or "". */
    private String launcherReference = "";
    private java.io.File definitionLocation;
    /** Node choices made on the canvas (place id -> node) that the Deploy panel has not saved yet. */
    private final Map<String, String> pendingNodes = new java.util.LinkedHashMap<>();
    private Runnable deployAction;
    private final List<Runnable> deploymentListeners = new ArrayList<>();
    public void serviceContractChanged() { notifyChange(); repaint(); }
    /** The place now uses service.operation from the (reloaded) catalogue: contract applied, panels and Deploy refreshed. */
    public void useService(ProcessElement place, String service, String operation) {
        saveUndoState();
        place.setService(service); place.setServiceInstance(""); place.setServiceOperations(new ArrayList<>());
        serviceRegistry.applyCatalogue(place, operation);
        notifyChange(); notifySelectionChanged(place); repaint();
        for (Runnable listener : deploymentListeners) listener.run();
    }
    /**
     * Things to finish before the process can be deployed, which do not stop it being saved: draft services,
     * guards that test values a service does not route on, and services still running the editor's starting code.
     */
    /** btsn.common.eventgenerators/TokenFormats beside this process's btsn.common, or null when it cannot be found. */
    public java.io.File tokenFormatFolder() {
        java.io.File common = serviceRegistry.common() != null ? serviceRegistry.common() : ServiceRegistry.findCommon(definitionLocation);
        java.io.File folder = common == null ? null : new java.io.File(common.getParentFile(), "btsn.common.eventgenerators/TokenFormats");
        return folder != null && folder.isDirectory() ? folder : null;
    }

    /** Authored schedules live apart from launcher-generated CSVs, which Build may replace. */
    public java.io.File eventTriggerFolder() {
        java.io.File common = serviceRegistry.common() != null ? serviceRegistry.common() : ServiceRegistry.findCommon(definitionLocation);
        return common == null ? null : new java.io.File(common.getParentFile(), BuildAndRunGenerator.WORKLOAD_FOLDER);
    }

    public List<String> eventTriggerFiles() {
        List<String> names = new ArrayList<>();
        java.io.File folder = eventTriggerFolder();
        java.io.File[] files = folder == null ? null : folder.listFiles(f -> f.isFile() && BuildAndRunGenerator.isWorkloadName(f.getName()));
        if (files != null) for (java.io.File f : files) names.add(f.getName());
        java.util.Collections.sort(names);
        return names;
    }

    /** The token formats a generator can use: btsn.common.eventgenerators/TokenFormats/<name>.json, without Default. */
    public List<String> tokenFormats() {
        List<String> names = new ArrayList<>();
        java.io.File folder = tokenFormatFolder();
        if (folder != null) TokenDataExample.ensure(folder);
        java.io.File[] files = folder == null ? null : folder.listFiles();
        if (files != null) for (java.io.File f : files)
            if (f.getName().endsWith(".json") && !f.getName().equals("Default.json")) names.add(f.getName().substring(0, f.getName().length() - 5));
        java.util.Collections.sort(names);
        return names;
    }

    /** The token format a generator's tokens take their data from: its own choice, else the first place's service, or "". */
    public String tokenFormatOf(ProcessElement generator) {
        if (!generator.getTokenFormat().isEmpty()) return generator.getTokenFormat();
        for (Arrow a : arrows) {
            if (a.getSource() != generator || a.getTarget() == null) continue;
            for (Arrow b : arrows) if (b.getSource() == a.getTarget() && b.getTarget() != null && b.getTarget().getType() == ProcessElement.Type.PLACE)
                return b.getTarget().getService() == null ? "" : b.getTarget().getService();
        }
        return "";
    }

    /** The generator whose tokens arrive at this place (through its T_in), or null. */
    public ProcessElement generatorFeeding(ProcessElement place) {
        for (Arrow b : arrows) {
            if (b.getTarget() != place || b.getSource() == null) continue;
            for (Arrow a : arrows) if (a.getTarget() == b.getSource() && a.getSource() != null && a.getSource().getType() == ProcessElement.Type.EVENT_GENERATOR)
                return a.getSource();
        }
        return null;
    }

    /** The values the service of the place feeding this T_out routes on, for the guards on its arcs: empty when unknown. */
    public List<String> answersBefore(ProcessElement tOut) {
        List<String> answers = new ArrayList<>();
        for (Arrow in : arrows) {
            if (in.getTarget() != tOut || in.getSource() == null || in.getSource().getType() != ProcessElement.Type.PLACE) continue;
            ProcessElement place = in.getSource();
            for (String op : place.getOperations()) {
                ServiceRegistry.Contract c = serviceRegistry.contract(place.getService(), op);
                if (c != null) for (String r : c.routes) if (!answers.contains(r)) answers.add(r);
            }
        }
        return answers;
    }
    public List<String> serviceNotes() { return serviceNotes(true); }
    /** As serviceNotes, without the reminders (starting code, untested guards): what stops Deploy, Build and Run. */
    public List<String> serviceBlockers() { return serviceNotes(false); }
    private List<String> serviceNotes(boolean reminders) {
        List<String> notes = new ArrayList<>();
        if (isAdministrativeProcess()) return notes;
        for (ProcessElement place : getPlaces()) {
            for (String op : place.getOperations()) {
                ServiceRegistry.Contract c = serviceRegistry.contract(place.getService(), op);
                if (c == null) continue;
                if (c.draft) notes.add("Place '" + place.getLabel() + "': " + serviceRegistry.draftReason(place.getService(), op));
                else if (reminders && ServiceStub.isStartingCode(serviceRegistry.common(), c.implementationClass))
                    notes.add("Place '" + place.getLabel() + "': " + c.service + " still runs the starting code the editor wrote; remember to write the real logic in "
                        + c.implementationClass.substring(c.implementationClass.lastIndexOf('.') + 1) + ".java.");
                // Starting code that declares no routes returns true, so that is what its guards must test.
                List<String> routesOn = !c.routes.isEmpty() ? c.routes
                    : ServiceStub.isStartingCode(serviceRegistry.common(), c.implementationClass) ? java.util.Collections.singletonList("true") : c.routes;
                if (routesOn.isEmpty()) continue;
                for (Arrow out : arrows) {
                    if (out.getSource() != place || out.getTarget() == null || out.getTarget().getType() != ProcessElement.Type.TRANSITION) continue;
                    // Reported per T_out, so that one mistyped value is one message: what the arc tests and what to set instead.
                    List<String> wrong = new ArrayList<>();
                    List<Arrow> wrongArcs = new ArrayList<>();
                    for (Arrow route : arrows) {
                        String value = route.getDecisionValue();
                        if (route.getSource() == out.getTarget() && value != null && !value.trim().isEmpty() && !routesOn.contains(value.trim()) && !"BUFFER_FULL".equals(value.trim()))
                            wrongArcs.add(route);
                    }
                    for (Arrow route : wrongArcs) {
                        String value = route.getDecisionValue();
                        wrong.add("Place '" + place.getLabel() + "': the arc from " + out.getTarget().getLabel() + " to " + (route.getTarget() == null ? "?" : route.getTarget().getLabel())
                            + " tests \"" + value.trim() + "\", but " + c.service + (c.routes.isEmpty() ? " (starting code)" : "") + " routes on " + String.join(", ", routesOn)
                            + (c.routes.isEmpty() ? ". Add the values it routes on with " + serviceRegistry.editServiceLabel() : ".") );
                    }
                    // The other way round: a value the service routes on that no arc tests, with no unguarded arc to take it.
                    // The host drops such a token, so the design is fixed before it runs.
                    List<String> tested = new ArrayList<>();
                    boolean unguarded = false, otherwiseArc = false;
                    for (Arrow route : arrows) {
                        if (route.getSource() != out.getTarget() || route.getTarget() == null) continue;
                        String value = route.getDecisionValue();
                        if (GuardEditing.otherwise(route)) otherwiseArc = true;
                        else if (value == null || value.trim().isEmpty()) unguarded = true; else tested.add(value.trim());
                    }
                    if (unguarded && "GatewayNode".equals(out.getTarget().getNodeType())) unguarded = false;   // a gateway never takes an unguarded arc
                    List<String> missing = new ArrayList<>();
                    if (!(otherwiseArc || unguarded || tested.isEmpty() || c.routes.isEmpty()))   // Otherwise takes the values no arc tests
                        for (String r : c.routes) if (!tested.contains(r)) missing.add(r);
                    if (wrongArcs.size() == 1 && missing.size() == 1) {
                        Arrow route = wrongArcs.get(0);
                        notes.add("The arrow from " + out.getTarget().getLabel() + " to " + (route.getTarget() == null ? "?" : route.getTarget().getLabel())
                            + " tests \"" + route.getDecisionValue().trim() + "\", but " + c.service + " answers \"" + missing.get(0)
                            + "\". Click the arrow and, under The service answers, click " + missing.get(0) + ".");
                        continue;
                    }
                    notes.addAll(wrong);
                    if (!missing.isEmpty())
                        notes.add("Place '" + place.getLabel() + "': " + c.service + " routes on " + String.join(", ", missing) + ", but no arc from " + out.getTarget().getLabel()
                            + " tests " + (missing.size() == 1 ? "it" : "them") + ", so those tokens would be dropped. Draw an arc for " + String.join(", ", missing) + " (to a terminate node if the process ends there).");
                }
            }
        }
        notes.addAll(chainMismatches());
        notes.addAll(routingGaps(reminders));
        notes.addAll(transitionTypeConflicts());
        notes.addAll(generatorsWithSeveralArcs());
        notes.addAll(joinsMarkedTwice());
        if (reminders) notes.addAll(generatorMarkings());
        notes.addAll(joinsWithoutPlace());
        notes.addAll(deploymentDifferences());
        // A combined process overlays several versions, so a join may draw every version's arcs.
        if (BuildAndRunGenerator.combinedLauncher(definitionLocation) == null) notes.addAll(joinInputMismatches());
        if (reminders && !typesCorrectedOnLoad.isEmpty())
            notes.add("Transition types corrected from their arcs (" + String.join("; ", typesCorrectedOnLoad) + "). Save to keep the correction.");
        String mismatch = reminders ? domainMismatch() : null;
        if (mismatch != null) notes.add(mismatch);
        return notes;
    }
    /**
     * The type a transition's arcs give it: T_in when it has an arc into a place, T_out when a place's arc leads into
     * it, "both" when it has both (a contradiction), null when it touches no place (its type is then free).
     */
    public String requiredTransitionType(ProcessElement t) {
        if (t == null || t.getType() != ProcessElement.Type.TRANSITION) return null;
        boolean feedsPlace = false, fedByPlace = false;
        for (Arrow a : arrows) {
            if (a.getSource() == t && a.getTarget() != null && a.getTarget().getType() == ProcessElement.Type.PLACE) feedsPlace = true;
            if (a.getTarget() == t && a.getSource() != null && a.getSource().getType() == ProcessElement.Type.PLACE) fedByPlace = true;
        }
        return feedsPlace && fedByPlace ? "both" : feedsPlace ? "T_in" : fedByPlace ? "T_out" : null;
    }
    /** Gives the transition the type its arcs require; true when it changed. */
    boolean fixTransitionType(ProcessElement t) {
        String required = requiredTransitionType(t);
        if (required == null || "both".equals(required) || required.equals(t.getTransitionType())) return false;
        t.setTransitionType(required);
        return true;
    }
    /** Fixes every transition attached to a place; returns "T2: Other -> T_in" for each one corrected. */
    public List<String> fixTransitionTypes() {
        List<String> corrected = new ArrayList<>();
        for (ProcessElement e : elements) {
            String before = e.getTransitionType();
            if (fixTransitionType(e)) corrected.add(e.getLabel() + ": " + (before == null || before.isEmpty() ? "no type" : before) + " -> " + e.getTransitionType());
        }
        return corrected;
    }
    private List<String> typesCorrectedOnLoad = new ArrayList<>();
    /** Once saved, the corrections are in the file. */
    public void markSaved() { typesCorrectedOnLoad = new ArrayList<>(); }
    /** Transitions that both feed a place and are fed by one: a transition is one place's T_in or another's T_out. */
    public List<String> transitionTypeConflicts() {
        List<String> conflicts = new ArrayList<>();
        for (ProcessElement e : elements)
            if ("both".equals(requiredTransitionType(e)))
                conflicts.add("Transition '" + e.getLabel() + "' both feeds a place and is fed by one. A transition is a place's T_in or its T_out: "
                    + "put a T_out after the first place and a T_in before the next, joined by an arc.");
        return conflicts;
    }

    /**
     * Arcs that lead nowhere: a connected transition with nothing after it that is not a Terminate node (tokens
     * reaching it stop with no end recorded, and a gateway arc to it is left out of the rules). With reminders,
     * guards on arcs into a transition, which are never tested.
     */
    public List<String> routingGaps(boolean reminders) {
        List<String> gaps = new ArrayList<>();
        for (ProcessElement element : elements) {
            if (element.getType() != ProcessElement.Type.TRANSITION) continue;
            String kind = (element.getNodeType() + " " + element.getNodeValue()).toUpperCase();
            boolean in = false, out = false;
            for (Arrow a : arrows) { in |= a.getTarget() == element; out |= a.getSource() == element; }
            if (in && !out && !kind.contains("TERMINATE") && !element.isSignalNode())
                gaps.add("Transition '" + element.getLabel() + "' leads nowhere: tokens reaching it stop there. Make it a Terminate node if the process ends there, or connect it to the next place.");
            if (element.isSignalNode() && element.getLaunchProcess().isEmpty())
                gaps.add("Signal node '" + element.getLabel() + "' does not name the process it launches: set its Launches process.");
            else if (element.isSignalNode() && !processDefinitionExists(element.getLaunchProcess()))
                gaps.add("Signal node '" + element.getLabel() + "' launches " + element.getLaunchProcess()
                    + ", which is not a process under ProcessDefinitionFolder.");
            if (element.isSignalNode() && out)
                gaps.add("Signal node '" + element.getLabel() + "' has arcs leading on from it: a Signal node ends the token in this process, so they are never taken.");
            // A gateway follows only the arcs whose guard matches what its place returned; an arc without a guard is
            // never taken. (A picture of a combined run draws several versions' arcs, so it is not checked.)
            if ("GatewayNode".equals(element.getNodeType()) && BuildAndRunGenerator.combinedLauncher(definitionLocation) == null)
                for (Arrow a : arrows)
                    if (a.getSource() == element && a.getTarget() != null && !GuardEditing.otherwise(a) && (a.getDecisionValue() == null || a.getDecisionValue().trim().isEmpty()))
                        gaps.add("The arrow from " + element.getLabel() + " to " + a.getTarget().getLabel() + " needs a guard: " + element.getLabel()
                            + " is a gateway, so it sends tokens only along arrows whose Decision Value matches the service's answer."
                            + " (Or set its Guard Condition to OTHERWISE.)");
            // BUFFER_FULL is a reserved infrastructure outcome, not an obligatory
            // business return. No explicit guard means the host drops the refused token.
            int bufferFull = 0;
            for (Arrow a : arrows) {
                if (a.getSource() != element || !"BUFFER_FULL".equals(a.getDecisionValue())) continue;
                bufferFull++;
                if (!"GatewayNode".equals(element.getNodeType()) && !"XorNode".equals(element.getNodeType()))
                    gaps.add("BUFFER_FULL must be an explicit guard on a GatewayNode or XorNode T_out: " + element.getLabel());
                if (!"DECISION_EQUAL_TO".equals(a.getGuardCondition()))
                    gaps.add("BUFFER_FULL requires an equality guard: " + element.getLabel());
                ProcessElement target = a.getTarget();
                boolean placeAfter = false;
                if (target != null && target.getType() == ProcessElement.Type.TRANSITION && !"JoinNode".equals(target.getNodeType()))
                    for (Arrow b : arrows)
                        if (b.getSource() == target && b.getTarget() != null && b.getTarget().getType() == ProcessElement.Type.PLACE)
                            placeAfter = true;
                if (!placeAfter) gaps.add("BUFFER_FULL must lead to a single-input service T_in: " + element.getLabel());
            }
            if (bufferFull > 1) gaps.add("Only one explicit BUFFER_FULL route may leave " + element.getLabel() + " (no implicit fork).");
            int otherwise = 0;
            for (Arrow a : arrows) if (a.getSource() == element && GuardEditing.otherwise(a)) otherwise++;
            if (otherwise > 1) gaps.add("'" + element.getLabel() + "' has " + otherwise + " Otherwise arcs; a T_out can take only one when no other guard matches. Keep one.");
        }
        if (reminders) for (Arrow a : arrows) {
            String value = a.getDecisionValue();
            if (a.getSource() != null && a.getSource().getType() == ProcessElement.Type.PLACE && a.getTarget() != null && value != null && !value.trim().isEmpty())
                gaps.add("The arc from place " + a.getSource().getLabel() + " into " + a.getTarget().getLabel() + " carries the guard \"" + value.trim()
                    + "\". It does nothing: only the arcs leaving " + a.getTarget().getLabel() + " are tested against what " + a.getSource().getLabel()
                    + " returns. Select that arc and click Clear guard.");
        }
        return gaps;
    }
    /** What the places after this one (one arc away) take as their input, and what the places before it publish. */
    public Set<String> neighbourNames(ProcessElement place, boolean downstream) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Arrow a : arrows) {
            ProcessElement transition = downstream ? (a.getSource() == place ? a.getTarget() : null) : (a.getTarget() == place ? a.getSource() : null);
            if (transition == null || transition.getType() != ProcessElement.Type.TRANSITION) continue;
            for (Arrow b : arrows) {
                ProcessElement next = downstream ? (b.getSource() == transition ? b.getTarget() : null) : (b.getTarget() == transition ? b.getSource() : null);
                if (next == null || next.getType() != ProcessElement.Type.TRANSITION) continue;
                for (Arrow c : arrows) {
                    ProcessElement other = downstream ? (c.getSource() == next ? c.getTarget() : null) : (c.getTarget() == next ? c.getSource() : null);
                    if (other == null || other.getType() != ProcessElement.Type.PLACE) continue;
                    for (ServiceOperation operation : other.getServiceOperations()) {
                        if (downstream && operation.getArguments().size() == 1) names.add(operation.getArguments().get(0).getName());
                        if (!downstream && !operation.getReturnAttribute().isEmpty()) names.add(operation.getReturnAttribute());
                    }
                }
            }
        }
        return names;
    }
    public ServiceRegistry getServiceRegistry() { return serviceRegistry; }
    /** Whether a process (as a Signal node names it, e.g. financial/Workflow/X) is defined; unknown when there is no btsn.common to look in. */
    boolean processDefinitionExists(String process) {
        java.io.File common = ServiceRegistry.findCommon(definitionLocation);
        if (common == null) return true;
        return new java.io.File(common, "ProcessDefinitionFolder/" + process + ".json").isFile();
    }

    /** The processes a Signal node can launch: every process under ProcessDefinitionFolder, as domain/Folder/Name. */
    List<String> processDefinitions() {
        List<String> names = new ArrayList<>();
        java.io.File common = ServiceRegistry.findCommon(definitionLocation);
        if (common == null) return names;
        java.io.File root = new java.io.File(common, "ProcessDefinitionFolder");
        java.util.ArrayDeque<java.io.File> pending = new java.util.ArrayDeque<>(java.util.List.of(root));
        while (!pending.isEmpty()) {
            java.io.File[] files = pending.pop().listFiles();
            if (files == null) continue;
            for (java.io.File f : files) {
                if (f.isDirectory()) pending.push(f);
                else if (f.getName().endsWith(".json")) {
                    String relative = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                    names.add(relative.substring(0, relative.length() - ".json".length()));
                }
            }
        }
        java.util.Collections.sort(names);
        return names;
    }

    /**
     * A process saved under a new name gets its own deployment: a copy of the one it had, named after it
     * (ServiceDeploymentFolder/<domain>/<name>.json), so deploying the copy never changes the original's deployment.
     * True when the copy is now linked to its own deployment.
     */
    public boolean giveOwnDeployment(java.io.File newProcess) {
        if (newProcess == null || !serviceRegistry.hasDeployment()) return false;
        java.io.File old = serviceRegistry.deploymentFile();
        java.io.File common = serviceRegistry.common() != null ? serviceRegistry.common() : ServiceRegistry.findCommon(newProcess);
        if (common == null || old == null) return false;
        String domain = CatalogueChoice.processDomain(common, newProcess);
        String name = newProcess.getName().replaceFirst("(?i)\\.json$", "");
        java.io.File target = new java.io.File(common, "ServiceDeploymentFolder/" + (domain.isEmpty() ? "" : domain + "/") + name + ".json");
        try {
            if (target.getCanonicalFile().equals(old.getCanonicalFile())) return false;
            if (!target.exists()) {
                java.nio.file.Files.createDirectories(target.getParentFile().toPath());
                java.nio.file.Files.copy(old.toPath(), target.toPath());
            }
            serviceRegistry.loadDeployment(target);
            serviceDeploymentReference = serviceRegistry.reference();
            return true;
        } catch (Exception ex) { return false; }
    }

    public void setDefinitionLocation(java.io.File file) { definitionLocation = file; }
    public java.io.File getDefinitionLocation() { return definitionLocation; }
    public String getServiceDeploymentReference() { return serviceDeploymentReference; }
    public String getCatalogueReference() { return serviceRegistry.hasDeployment() ? "" : serviceRegistry.catalogueReference(); }
    /** Opens the Deploy panel; set by the editor window. */
    public void setDeployAction(Runnable action) { deployAction = action; }
    public void addDeploymentListener(Runnable listener) { deploymentListeners.add(listener); }
    public void removeDeploymentListener(Runnable listener) { deploymentListeners.remove(listener); }
    private void deploymentChanged() { for (Runnable listener : new ArrayList<>(deploymentListeners)) listener.run(); repaint(); }
    public List<ProcessElement> getPlaces() {
        List<ProcessElement> places = new ArrayList<>();
        for (ProcessElement element : elements) if (element.getType() == ProcessElement.Type.PLACE) places.add(element);
        return places;
    }
    /** Node a place runs on: an unsaved choice from the canvas or Deploy panel, else its deployed node. */
    public String nodeFor(ProcessElement place) {
        String pending = pendingNodes.get(place.getId());
        return pending != null ? pending : serviceRegistry.nodeFor(place);
    }
    public boolean hasPendingNode(ProcessElement place) { return pendingNodes.containsKey(place.getId()); }
    public void assignNode(ProcessElement place, String node) {
        if (node == null || node.isEmpty() || node.equals(serviceRegistry.nodeFor(place))) pendingNodes.remove(place.getId());
        else pendingNodes.put(place.getId(), node);
        deploymentChanged();
    }
    /** Choose (or create) the catalogue of this process's domain, whose services its places may use. */
    public boolean chooseCatalogue(java.awt.Component parent) {
        return chooseCatalogue(parent, serviceRegistry.hasDomainCatalogue() ? "Choose the catalogue for this process's services." : CatalogueChoice.BEFORE_WE_BEGIN);
    }
    public boolean chooseCatalogue(java.awt.Component parent, String why) {
        java.io.File common = ServiceRegistry.findCommon(definitionLocation);
        java.io.File chosen = CatalogueChoice.ask(parent, common, definitionLocation, why, serviceRegistry.hasDeployment());
        if (chosen == null) return false;
        try { useCatalogue(chosen); return true; }
        catch (Exception ex) { JOptionPane.showMessageDialog(parent, ex.getMessage(), "Invalid catalogue", JOptionPane.ERROR_MESSAGE); return false; }
    }
    /**
     * Once a process with only the standard services is saved under ProcessDefinitionFolder/<domain>, it uses that
     * domain's catalogue, as it would when opened from there. True when it changed.
     */
    public boolean adoptDomainCatalogue() {
        if (definitionLocation == null || serviceRegistry.hasDeployment() || serviceRegistry.hasDomainCatalogue()) return false;
        java.io.File common = ServiceRegistry.findCommon(definitionLocation);
        String reference = common == null ? "" : ServiceRegistry.domainCatalogue(common, definitionLocation);
        if (reference.isEmpty()) return false;
        try { useCatalogue(new java.io.File(common, reference)); return true; }
        catch (Exception ex) { return false; }
    }
    /** The process's services come from this catalogue (with the standard ones); its deployment is set aside. */
    public void useCatalogue(java.io.File catalogue) throws Exception {
        serviceRegistry.loadCatalogue(catalogue);
        serviceDeploymentReference = "";
        pendingNodes.clear();
        notifyChange(); notifySelectionChanged(selectedElements.size() == 1 ? selectedElements.iterator().next() : null); deploymentChanged();
    }
    /**
     * A process and its catalogue belong to one domain: saved under ProcessDefinitionFolder/<domain>, using
     * BusinessServiceDefinitions/<domain>. Null when they agree, the process is unsaved, or it uses only standard services.
     */
    public String domainMismatch() {
        if (!serviceRegistry.hasDomainCatalogue() || definitionLocation == null) return null;
        String processDomain = CatalogueChoice.processDomain(serviceRegistry.common(), definitionLocation);
        String catalogueDomain = serviceRegistry.catalogueDomain();
        if (processDomain.isEmpty() || processDomain.equals(catalogueDomain)) return null;
        return "This process is saved under ProcessDefinitionFolder/" + processDomain + " but uses the " + catalogueDomain + " catalogue ("
            + serviceRegistry.catalogueFile().getName() + "). Save it under ProcessDefinitionFolder/" + catalogueDomain
            + ", so the processes of a domain stay beside the catalogue they share.";
    }
    /**
     * Record a saved service deployment: the process links to it and each place uses its instance.
     * The process itself becomes modified and is saved by the editor as usual.
     */
    public void linkDeployment(java.io.File deployment, Map<ProcessElement, String> instances) throws Exception {
        serviceRegistry.loadDeployment(deployment);
        serviceDeploymentReference = serviceRegistry.reference();
        for (Map.Entry<ProcessElement, String> entry : instances.entrySet()) {
            ProcessElement place = entry.getKey();
            if (place.getServiceOperations().isEmpty()) continue;
            for (ServiceOperation operation : new ArrayList<>(place.getServiceOperations()))
                serviceRegistry.apply(place, operation.getName(), entry.getValue());
        }
        pendingNodes.clear();
        notifyChange(); notifySelectionChanged(selectedElements.size() == 1 ? selectedElements.iterator().next() : null); deploymentChanged();
    }
    /** "T_in_A" or "T_in_A' or 'T_in_B": the transition names a place accepts. */
    private static String either(String prefix, List<String> names) {
        List<String> quoted = new ArrayList<>();
        for (String name : names) quoted.add("'" + prefix + name + "'");
        return String.join(" or ", quoted);
    }
    /** Each node runs one place (its own T_in, place and T_out), so two places on one node cannot both run. */
    public List<String> nodeConflicts() {
        Map<String, List<String>> byNode = new java.util.LinkedHashMap<>();
        for (ProcessElement place : getPlaces()) {
            String node = nodeFor(place);
            if (!node.isEmpty()) byNode.computeIfAbsent(node, k -> new ArrayList<>()).add("'" + place.getLabel() + "'");
        }
        List<String> conflicts = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byNode.entrySet())
            if (entry.getValue().size() > 1)
                conflicts.add("Places " + String.join(" and ", entry.getValue()) + " are deployed to the same node, " + entry.getKey() + "; each node runs one place, so deploy them to different nodes.");
        return conflicts;
    }
    /** Places that the linked deployment does not run (only reported once a deployment is linked). */
    public List<String> deploymentGaps() {
        if (isAdministrativeProcess()) return new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        if (!serviceRegistry.hasDeployment()) return gaps;
        for (ProcessElement place : getPlaces())
            if (!serviceRegistry.isDeployed(place)) gaps.add("Place '" + place.getLabel() + "' is not in the linked service deployment; use Deploy to place it on a node.");
        return gaps;
    }
    public void chooseServiceDeployment(java.awt.Component parent) {
        JFileChooser chooser = new JFileChooser();
        java.io.File common = ServiceRegistry.findCommon(definitionLocation);
        if (common != null) chooser.setCurrentDirectory(new java.io.File(common, "ServiceDeploymentFolder"));
        chooser.setDialogTitle("Choose the process service deployment");
        if (chooser.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) return;
        try {
            serviceRegistry.loadDeployment(chooser.getSelectedFile());
            serviceDeploymentReference = serviceRegistry.reference();
            notifyChange(); notifySelectionChanged(selectedElements.size() == 1 ? selectedElements.iterator().next() : null); repaint();
        } catch (Exception ex) { JOptionPane.showMessageDialog(parent, ex.getMessage(), "Unresolved catalogue", JOptionPane.ERROR_MESSAGE); }
    }
    public List<String> validateServiceContracts() {
        if (isAdministrativeProcess()) return new ArrayList<>();   // the hosts' own services: no catalogue contracts
        List<String> errors = new ArrayList<>();
        for (ProcessElement element : elements) if (element.getType() == ProcessElement.Type.PLACE)
            for (String error : serviceRegistry.validatePlace(element)) errors.add(element.getLabel() + ": " + error);
        // A join whose inputs do not fit yet is still saved (the design is in progress): Validate, Deploy, Build and
        // Run report it instead (serviceBlockers).
        return errors;
    }

    /**
     * A join place names one input for each arc arriving at its join T_in (from T_outs; an event generator's
     * arc brings a join set and is checked by Build and Run). A place with several operations needs one that fits.
     */
    /**
     * A place reached along one arc takes, as its input, what the place before it publishes. When the names differ
     * the host drops the token at run time ("expects attribute ... but received ..."), so it is reported while designing.
     * Joins (several inputs) are checked by joinInputMismatches.
     */
    public List<String> chainMismatches() {
        List<String> problems = new ArrayList<>();
        for (ProcessElement place : getPlaces()) {
            if (place.getServiceOperations().isEmpty()) continue;
            Set<String> takes = new HashSet<>();
            for (ServiceOperation operation : place.getServiceOperations())
                if (operation.getArguments().size() == 1) takes.add(operation.getArguments().get(0).getName());
            if (takes.isEmpty()) continue;
            for (Arrow toPlace : arrows) {
                ProcessElement tIn = toPlace.getTarget() == place ? toPlace.getSource() : null;
                if (tIn == null || tIn.getType() != ProcessElement.Type.TRANSITION || "JoinNode".equals(tIn.getNodeType())) continue;
                for (Arrow toTIn : arrows) {
                    ProcessElement tOut = toTIn.getTarget() == tIn ? toTIn.getSource() : null;
                    if (tOut == null || tOut.getType() != ProcessElement.Type.TRANSITION) continue;
                    for (Arrow fromUpstream : arrows) {
                        ProcessElement upstream = fromUpstream.getTarget() == tOut ? fromUpstream.getSource() : null;
                        if (upstream == null || upstream.getType() != ProcessElement.Type.PLACE || upstream.getServiceOperations().isEmpty()) continue;
                        // Admission refusal produces no business output. The original
                        // named input must be compatible with the alternate's binding.
                        if ("BUFFER_FULL".equals(toTIn.getDecisionValue())) {
                            if (upstream.getServiceOperations().size() != 1 || place.getServiceOperations().size() != 1
                                    || upstream.getServiceOperations().get(0).getArguments().size() != 1
                                    || place.getServiceOperations().get(0).getArguments().size() != 1
                                    || !upstream.getServiceOperations().get(0).getArguments().get(0).getName().equals(
                                            place.getServiceOperations().get(0).getArguments().get(0).getName()))
                                problems.add("BUFFER_FULL binding from '" + upstream.getLabel() + "' to '" + place.getLabel()
                                    + "' must preserve the original named input. Both Places must have one operation with the same single input name.");
                            continue;
                        }
                        // Boolean services travel as tokens under the deployment's aliases, which the boolean-token adapter matches up.
                        if (isBooleanService(place) || isBooleanService(upstream)) continue;
                        Set<String> publishes = new java.util.LinkedHashSet<>();
                        for (ServiceOperation operation : upstream.getServiceOperations()) publishes.add(operation.getReturnAttribute());
                        if (java.util.Collections.disjoint(takes, publishes))
                            problems.add("Place '" + place.getLabel() + "' takes " + String.join(" or ", takes) + ", but '" + upstream.getLabel() + "' publishes "
                                + String.join(" or ", publishes) + "; the names must match, or the token stops at '" + place.getLabel() + "'.");
                    }
                }
            }
        }
        return problems;
    }

    private boolean isBooleanService(ProcessElement place) {
        for (String op : place.getOperations()) {
            ServiceRegistry.Contract c = serviceRegistry.contract(place.getService(), op);
            if (c != null && "boolean".equals(c.resultType)) return true;
        }
        return false;
    }

    /**
     * The arcs into a place's join (its T_in with JoinNode), not counting event generators: the inputs it waits for.
     * 0 when the place is not a join.
     */
    public int joinArcs(ProcessElement place) {
        for (Arrow in : arrows) {
            ProcessElement join = in.getTarget() == place ? in.getSource() : null;
            if (join == null || join.getType() != ProcessElement.Type.TRANSITION || !"JoinNode".equals(join.getNodeType())) continue;
            int arcs = 0;
            for (Arrow into : arrows)
                if (into.getTarget() == join && into.getSource() != null && into.getSource().getType() != ProcessElement.Type.EVENT_GENERATOR) arcs++;
            return arcs;
        }
        return 0;
    }
    /** The inputs a join of n arcs passes on, one per arc: token_branch1 .. token_branchN. */
    public static List<String> joinInputNames(int n) {
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= n; i++) names.add("token_branch" + i);
        return names;
    }
    private boolean isStandardContract(ProcessElement place, ServiceOperation op) {
        ServiceRegistry.Contract c = serviceRegistry.contract(place.getService(), op.getName());
        return c != null && "boolean".equals(c.resultType);
    }
    /**
     * The places that feed a join, each with the join input its arc fills (for advice only: nothing is changed): the k-th arc into the join (in the order
     * drawn, generators aside) fills its place's k-th input, as the hosts assign them.
     */
    public Map<ProcessElement, String> joinSlots() {
        Map<ProcessElement, String> slots = new java.util.LinkedHashMap<>();
        for (ProcessElement join : elements) {
            if (join.getType() != ProcessElement.Type.TRANSITION || !"JoinNode".equals(join.getNodeType())) continue;
            ProcessElement place = null;
            for (Arrow out : arrows) if (out.getSource() == join && out.getTarget() != null && out.getTarget().getType() == ProcessElement.Type.PLACE) place = out.getTarget();
            if (place == null || place.getServiceOperations().isEmpty()) continue;
            List<ServiceArgument> inputs = place.getServiceOperations().get(0).getArguments();
            List<Arrow> incoming = new ArrayList<>();
            for (Arrow in : arrows)
                if (in.getTarget() == join && in.getSource() != null && in.getSource().getType() != ProcessElement.Type.EVENT_GENERATOR) incoming.add(in);
            // Until a standard service at the join names one input per arc, its inputs are taken to be token_branch1..N;
            // a catalogue service's inputs come from its catalogue, so nothing is advised until they fit.
            List<String> names = new ArrayList<>();
            if (inputs.size() == incoming.size()) for (ServiceArgument input : inputs) names.add(input.getName());
            else if (isStandardContract(place, place.getServiceOperations().get(0))) names = joinInputNames(incoming.size());
            else continue;
            for (int k = 0; k < incoming.size(); k++)
                for (Arrow feed : arrows)
                    if (feed.getTarget() == incoming.get(k).getSource() && feed.getSource() != null && feed.getSource().getType() == ProcessElement.Type.PLACE)
                        slots.put(feed.getSource(), names.get(k));
        }
        return slots;
    }
    /** Places whose design no longer matches the saved deployment: they stop Build and Run until Deploy is saved again. */
    public List<String> deploymentDifferences() {
        List<String> notes = new ArrayList<>();
        for (ProcessElement place : getPlaces())
            for (String difference : serviceRegistry.deploymentDifferences(place)) notes.add("Place '" + place.getLabel() + "' " + difference);
        return notes;
    }
    /**
     * An event generator that issues arrivals sends them to one place: it is not a step of the business process, so it
     * does not fork (a fork is a place whose T_out splits). A generator with several arcs sets an initial marking
     * instead, once, which is checked by markingProblems.
     */
    public List<String> generatorsWithSeveralArcs() {
        return new ArrayList<>();
    }
    /** The runtime's own initialisers and collectors (ProcessDefinitionFolder/common), not business processes. */
    public boolean isAdministrativeProcess() {
        if (definitionLocation == null) return false;
        String path = definitionLocation.getAbsolutePath().replace(java.io.File.separatorChar, '/');
        return path.contains("/ProcessDefinitionFolder/common/") || path.contains("/Initializers/") || path.contains("/Collectors/");
    }
    /** Why an initialiser or collector is not deployed or built on its own. */
    public static final String ADMINISTRATIVE = "This is an initialiser or collector: its places run the hosts' own initialisation and collection services, "
        + "not catalogue services, and each run generates one for its hosts. It is not deployed or built on its own.";

    /**
     * What an event generator does, worked out from its arcs.
     * - Arrivals: one arc, into an ordinary T_in, with no token count. One token per arrival into that place.
     * - Initial marking (a closed net's starting tokens): an arc into a JoinNode T_in, several arcs, or an arc with a
     *   token count. Each arc puts its tokens into its place, once: by default one per input of a join's place, or one
     *   for an ordinary T_in; a count on the arc says otherwise. All of them run as one workflow of the generator's
     *   version, so the joins they meet group them.
     */
    public static final class Mark {
        public Arrow arc;                                     // the generator's arc
        public ProcessElement place;                          // the place it marks
        public ProcessElement join;                           // its JoinNode T_in, or null for an ordinary T_in
        public final List<String> available = new ArrayList<>();  // the place's inputs
        public final List<String> inputs = new ArrayList<>();     // the inputs this arc's tokens fill, one token each
        public int count;                                     // tokens this arc puts in
    }
    public static final class GeneratorRole {
        public ProcessElement place;                          // arrivals: the place fed; marking: the first marked place
        public ProcessElement join;                           // the first marked join, or null
        public final List<String> inputs = new ArrayList<>(); // every marked input, in token order
        public final List<Mark> marks = new ArrayList<>();
        public final List<ProcessElement> arrivalChoices = new ArrayList<>();
        public final List<String> problems = new ArrayList<>();
        public boolean marking() { return !marks.isEmpty(); }
        public int tokens() { int n = 0; for (Mark m : marks) n += m.count; return n; }
    }
    /** At most 99 tokens: the marking is one workflow, numbered base + 1 ... base + 99. */
    public static final int MAX_MARKING = 99;

    private ProcessElement placeAfter(ProcessElement next) {
        if (next.getType() == ProcessElement.Type.PLACE) return next;
        for (Arrow onward : arrows)
            if (onward.getSource() == next && onward.getTarget() != null && onward.getTarget().getType() == ProcessElement.Type.PLACE) return onward.getTarget();
        return null;
    }
    public GeneratorRole generatorRole(ProcessElement generator) {
        GeneratorRole role = new GeneratorRole();
        List<Arrow> out = new ArrayList<>();
        for (Arrow a : arrows) if (a.getSource() == generator && a.getTarget() != null) out.add(a);
        if (generator.isRandomArrivals()) {
            if (out.size() < 2) role.problems.add(generator.getLabel() + ": random arrivals require at least two outgoing arcs.");
            for (Arrow a : out) {
                ProcessElement target = a.getTarget(), place = placeAfter(target);
                if (target.getType() != ProcessElement.Type.TRANSITION || "JoinNode".equals(target.getNodeType())
                        || a.getTokens() != null || place == null || place.getServiceOperations().size() != 1
                        || place.getServiceOperations().get(0).getArguments().size() != 1
                        || !"token".equals(place.getServiceOperations().get(0).getArguments().get(0).getName())) {
                    role.problems.add(generator.getLabel() + ": each random arrival arc must feed a non-join T_in with one operation accepting token, and no marking count.");
                    continue;
                }
                if (role.arrivalChoices.contains(place)) role.problems.add(generator.getLabel() + ": duplicate random arrival destination.");
                else role.arrivalChoices.add(place);
            }
            if (!role.arrivalChoices.isEmpty()) role.place = role.arrivalChoices.get(0);
            return role;
        }
        if (out.isEmpty()) return role;
        boolean marking = out.size() > 1;
        for (Arrow a : out) if (a.getTokens() != null || "JoinNode".equals(a.getTarget().getNodeType())) marking = true;
        if (!marking) { role.place = placeAfter(out.get(0).getTarget()); return role; }
        for (Arrow a : out) {
            Mark m = new Mark();
            m.arc = a;
            m.place = placeAfter(a.getTarget());
            if ("JoinNode".equals(a.getTarget().getNodeType())) m.join = a.getTarget();
            if (m.place != null && !m.place.getServiceOperations().isEmpty())
                for (ServiceArgument input : m.place.getServiceOperations().get(0).getArguments()) m.available.add(input.getName());
            if (m.available.isEmpty()) m.available.addAll(m.join != null && m.place != null ? joinInputNames(joinArcs(m.place)) : java.util.Collections.singletonList("token"));
            m.count = a.getTokens() != null ? a.getTokens() : m.join != null ? m.available.size() : 1;
            // A join's tokens fill its inputs in order; an ordinary place takes each token on its one input.
            for (int t = 0; t < m.count; t++)
                m.inputs.add(m.join != null ? (t < m.available.size() ? m.available.get(t) : "") : m.available.get(0));
            role.marks.add(m);
            role.inputs.addAll(m.inputs);
            if (role.place == null) role.place = m.place;
            if (role.join == null) role.join = m.join;
        }
        return role;
    }
    /** "M0 x2" for a generator that sets the initial marking; null for one that issues arrivals. */
    public String generatorBadge(ProcessElement generator) {
        GeneratorRole role = generatorRole(generator);
        return generator.isRandomArrivals() ? "Random" : role.marking() ? "M\u2080 \u00d7" + role.tokens() : null;
    }
    /** One mark in words: "2 into NS_Green's join (token_branch1, token_branch2)", "1 into Left (token)". */
    private static String markText(Mark m) {
        String where = m.place == null ? (m.arc.getTarget().getLabel() + " (no place after it)") : m.join != null ? m.place.getLabel() + "'s join" : m.place.getLabel();
        return m.count + " into " + where + " (" + String.join(", ", m.inputs) + ")";
    }
    /** The generator's role in words, for its Attributes. */
    public String generatorRoleText(ProcessElement generator) {
        GeneratorRole role = generatorRole(generator);
        if (generator.isRandomArrivals()) return "Random arrivals: each independent token chooses exactly one outgoing arc, uniformly. Not an initial marking or a fork.";
        if (role.marking()) {
            if (role.marks.size() == 1) {
                Mark m = role.marks.get(0);
                return "Initial marking: " + m.count + (m.count == 1 ? " token" : " tokens") + ", once, into " + (m.place == null ? m.arc.getTarget().getLabel() : m.join != null ? m.place.getLabel() + "'s join" : m.place.getLabel())
                    + " (" + String.join(", ", m.inputs) + "), so the cycle can start. Rate and token count do not apply.";
            }
            List<String> parts = new ArrayList<>();
            for (Mark m : role.marks) parts.add(markText(m));
            return "Initial marking: " + role.tokens() + " tokens, once: " + String.join("; ", parts)
                + ". They start as one workflow, so the joins they meet group them. Rate and token count do not apply.";
        }
        if (role.place != null) return "Arrivals: one token per arrival into " + role.place.getLabel() + ".";
        return "Not connected yet: draw an arc to the T_in of the place it feeds.";
    }
    /** Reminders that a generator sets the initial marking, so the author knows it is happening. */
    public List<String> generatorMarkings() {
        List<String> notes = new ArrayList<>();
        for (ProcessElement generator : elements) {
            if (generator.getType() != ProcessElement.Type.EVENT_GENERATOR) continue;
            GeneratorRole role = generatorRole(generator);
            if (!role.marking()) continue;
            if (role.marks.size() == 1 && role.join != null)
                notes.add(generator.getLabel() + " sets the initial marking: " + role.tokens() + " tokens, once, into " + role.place.getLabel() + "'s join.");
            else {
                List<String> parts = new ArrayList<>();
                for (Mark m : role.marks) parts.add(markText(m));
                notes.add(generator.getLabel() + " sets the initial marking: " + role.tokens() + (role.tokens() == 1 ? " token" : " tokens") + ", once: " + String.join("; ", parts) + "."
                    + (role.marks.size() > 1 ? " For a stream of arrivals that forks instead, give " + generator.getLabel() + " one arc and make its place's T_out a ForkNode." : ""));
            }
        }
        return notes;
    }
    /**
     * A marking that cannot start: an arc with no place after it, a count below 1, more tokens into a join than it has
     * inputs, more than 99 tokens in all, or a place marked by two generators.
     */
    public List<String> joinsMarkedTwice() {
        List<String> notes = new ArrayList<>();
        if (isAdministrativeProcess()) return notes;   // initialisers and collectors reach every host at once
        Map<ProcessElement, List<String>> byPlace = new java.util.LinkedHashMap<>();
        for (ProcessElement generator : elements) {
            if (generator.getType() != ProcessElement.Type.EVENT_GENERATOR) continue;
            GeneratorRole role = generatorRole(generator);
            notes.addAll(role.problems);
            if (!generator.getEventTriggerFile().isEmpty()) {
                String issue = BuildAndRunGenerator.workloadProblem(eventTriggerFolder(), generator.getEventTriggerFile());
                if (role.marking()) notes.add(generator.getLabel() + ": an initial marking cannot use an arrival schedule.");
                else if (issue != null) notes.add(generator.getLabel() + ": " + issue);
            }
            for (Mark m : role.marks) {
                String arc = generator.getLabel() + " \u2192 " + m.arc.getTarget().getLabel();
                if (m.place == null) notes.add(arc + " marks no place: draw an arc from " + m.arc.getTarget().getLabel() + " into the place it should mark.");
                else if (m.count < 1) notes.add(arc + " puts " + m.count + " tokens in " + m.place.getLabel() + ": a marking arc puts in at least 1 (or delete the arc).");
                else if (m.join != null && m.count > m.available.size())
                    notes.add(arc + " puts " + m.count + " tokens into " + m.place.getLabel() + "'s join, which takes " + m.available.size() + " inputs (" + String.join(", ", m.available)
                        + "). Mark at most one token per input.");
                if (m.place != null) byPlace.computeIfAbsent(m.join != null ? m.join : m.place, x -> new ArrayList<>()).add(generator.getLabel());
            }
            if (role.tokens() > MAX_MARKING)
                notes.add(generator.getLabel() + " marks " + role.tokens() + " tokens; an initial marking holds at most " + MAX_MARKING + " (one workflow, numbered base + 1 to base + 99).");
        }
        for (Map.Entry<ProcessElement, List<String>> entry : byPlace.entrySet())
            if (new java.util.LinkedHashSet<>(entry.getValue()).size() > 1)
                notes.add(entry.getKey().getLabel() + " is marked by " + String.join(" and ", new java.util.LinkedHashSet<>(entry.getValue())) + ". A net's initial marking comes from one generator: "
                    + "each generator runs under its own version, so each would start its own copy of the net. Keep one of them.");
        return notes;
    }

    /** A join waits for its inputs at the T_in of a place; one that leads to no place has nothing to host it. */
    public List<String> joinsWithoutPlace() {
        List<String> notes = new ArrayList<>();
        for (ProcessElement join : elements) {
            if (join.getType() != ProcessElement.Type.TRANSITION || !"JoinNode".equals(join.getNodeType())) continue;
            boolean place = false;
            for (Arrow out : arrows) if (out.getSource() == join && out.getTarget() != null && out.getTarget().getType() == ProcessElement.Type.PLACE) place = true;
            if (!place) notes.add(join.getLabel() + " is a join but no place follows it. A join is the T_in of the place that waits for its inputs, "
                + "so nothing would host " + join.getLabel() + ": draw an arc from " + join.getLabel() + " into a place, and lead that place's T_out on (to a terminate node if the process ends there).");
        }
        return notes;
    }
    public List<String> joinInputMismatches() {
        List<String> errors = new ArrayList<>();
        for (ProcessElement join : elements) {
            if (join.getType() != ProcessElement.Type.TRANSITION || !"JoinNode".equals(join.getNodeType())) continue;
            int arcs = 0;
            for (Arrow in : arrows)
                if (in.getTarget() == join && in.getSource() != null && in.getSource().getType() != ProcessElement.Type.EVENT_GENERATOR) arcs++;
            if (arcs == 0) continue;
            for (Arrow out : arrows) {
                ProcessElement place = out.getSource() == join ? out.getTarget() : null;
                if (place == null || place.getType() != ProcessElement.Type.PLACE || place.getServiceOperations().isEmpty()) continue;
                boolean fits = false; int named = -1;
                for (ServiceOperation operation : place.getServiceOperations()) {
                    named = operation.getArguments().size();
                    if (named == arcs) fits = true;
                }
                if (!fits) {
                    boolean standard = isStandardContract(place, place.getServiceOperations().get(0));
                    errors.add(place.getLabel() + " is a join with " + arcs + " incoming arcs but its service takes " + named + (named == 1 ? " input" : " inputs")
                        + "; a join's place takes one input per arc, e.g. " + String.join(", ", joinInputNames(arcs)) + ". "
                        + (standard ? "Type them in " + place.getLabel() + "'s Inputs field."
                                    : "Use " + serviceRegistry.editServiceLabel() + " on " + place.getLabel() + " to give " + place.getService() + " " + arcs + " inputs."));
                }
            }
        }
        for (Map.Entry<ProcessElement, String> fed : joinSlots().entrySet()) {
            ProcessElement feeder = fed.getKey();
            for (ServiceOperation op : feeder.getServiceOperations())
                if (!fed.getValue().equals(op.getReturnAttribute()))
                    errors.add(feeder.getLabel() + " feeds a join where its arc fills the input " + fed.getValue() + ", but it returns " + op.getReturnAttribute()
                        + "; the join tells its inputs apart by name. " + (isStandardContract(feeder, op)
                            ? "Type " + fed.getValue() + " in " + feeder.getLabel() + "'s Returns field."
                            : "Use " + serviceRegistry.editServiceLabel() + " on " + feeder.getLabel() + " to make " + feeder.getService() + " return " + fed.getValue() + "."));
        }
        return errors;
    }
    public String saveToJSON() {
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        if (!serviceDeploymentReference.isEmpty()) json.append("  \"serviceDeployment\": \"").append(escapeJSON(serviceDeploymentReference)).append("\",\n");
        else if (!getCatalogueReference().isEmpty()) json.append("  \"catalog\": \"").append(escapeJSON(getCatalogueReference())).append("\",\n");
        if (!launcherReference.isEmpty()) json.append("  \"launcher\": \"").append(escapeJSON(launcherReference)).append("\",\n");
        
        // Include metadata if present
        if (metadataJSON != null && !metadataJSON.isEmpty()) {
            json.append("  \"metadata\": ").append(metadataJSON).append(",\n");
        }
        
        // Include processType if present
        if (processType != null && !processType.isEmpty()) {
            json.append("   \"processType\":\"").append(escapeJSON(processType)).append("\",\n");
        }
        
        // Include documentation if present
        if (documentationJSON != null && !documentationJSON.isEmpty()) {
            json.append("  \"documentation\": ").append(documentationJSON).append(",\n");
        }
        
        json.append("  \"elements\": [\n");
        
        // Export elements
        for (int i = 0; i < elements.size(); i++) {
            ProcessElement element = elements.get(i);
            json.append("    {\n");
            json.append("      \"id\": \"").append(escapeJSON(element.getId())).append("\",\n");
            json.append("      \"type\": \"").append(element.getType()).append("\",\n");
            json.append("      \"x\": ").append(element.getX()).append(",\n");
            json.append("      \"y\": ").append(element.getY()).append(",\n");
            json.append("      \"width\": ").append(element.getWidth()).append(",\n");
            json.append("      \"height\": ").append(element.getHeight()).append(",\n");
            json.append("      \"label\": \"").append(escapeJSON(element.getLabel())).append("\"");
            
            if (element.getType() == ProcessElement.Type.PLACE) {
                json.append(",\n      \"service\": \"").append(escapeJSON(element.getService())).append("\"");
                if (!element.getServiceInstance().isEmpty())
                    json.append(",\n      \"serviceInstance\": \"").append(escapeJSON(element.getServiceInstance())).append("\"");
                
                // Save operations as array with arguments
                json.append(",\n      \"operations\": [");
                List<ServiceOperation> serviceOps = element.getServiceOperations();
                for (int j = 0; j < serviceOps.size(); j++) {
                    ServiceOperation op = serviceOps.get(j);
                    json.append("\n        {\n");
                    json.append("          \"name\": \"").append(escapeJSON(op.getName())).append("\"");
                    
                    if (!op.getReturnAttribute().isEmpty()) json.append(",\n          \"returnAttribute\": \"").append(escapeJSON(op.getReturnAttribute())).append("\"");
                    // Save arguments if present
                    List<ServiceArgument> args = op.getArguments();
                    if (!args.isEmpty()) {
                        json.append(",\n          \"arguments\": [");
                        for (int k = 0; k < args.size(); k++) {
                            ServiceArgument arg = args.get(k);
                            json.append("\n            {");
                            json.append("\"name\": \"").append(escapeJSON(arg.getName())).append("\", ");
                            json.append("\"type\": \"").append(escapeJSON(arg.getType())).append("\", ");
                            json.append("\"value\": \"").append(escapeJSON(arg.getValue())).append("\", ");
                            json.append("\"required\": ").append(arg.isRequired());
                            json.append("}");
                            if (k < args.size() - 1) json.append(",");
                        }
                        json.append("\n          ]");
                    }
                    
                    json.append("\n        }");
                    if (j < serviceOps.size() - 1) json.append(",");
                }
                json.append("\n      ]");
            } else if (element.getType() == ProcessElement.Type.EVENT_GENERATOR) {
                // EVENT_GENERATOR is simplified - just label, rate, and version
                // The label serves as the identity (e.g., TRIAGE_EVENTGENERATOR)
                // for instrumentation tracking. Service/operations are not needed
                // as the actual token generation is done by external GenericHealthcareTokenGenerator
                json.append(",\n      \"rotation\": ").append(element.getRotationAngle());
                json.append(",\n      \"generator_rate\": \"").append(escapeJSON(element.getGeneratorRate())).append("\"");
                json.append(",\n      \"token_version\": \"").append(escapeJSON(element.getTokenVersion())).append("\"");
                if (element.isRandomArrivals())
                    json.append(",\n      \"arrival_mode\": \"random\"");
                if (!element.getTokenFormat().isEmpty())
                    json.append(",\n      \"token_format\": \"").append(escapeJSON(element.getTokenFormat())).append("\"");
                if (!element.getEventTriggerFile().isEmpty())
                    json.append(",\n      \"event_trigger_file\": \"").append(escapeJSON(element.getEventTriggerFile())).append("\"");
                
                // A generator feeds one place; forks are a place's T_out, so no fork_behavior is saved.
            } else {
                json.append(",\n      \"rotation\": ").append(element.getRotationAngle());
                json.append(",\n      \"node_type\": \"").append(escapeJSON(element.getNodeType())).append("\"");
                json.append(",\n      \"node_value\": \"").append(escapeJSON(element.getNodeValue())).append("\"");
                json.append(",\n      \"transition_type\": \"").append(escapeJSON(element.getTransitionType())).append("\"");
                // Only save buffer for T_in transitions
                if ("T_in".equals(element.getTransitionType())) {
                    json.append(",\n      \"buffer\": \"").append(escapeJSON(element.getBuffer())).append("\"");
                    if ("JoinNode".equals(element.getNodeType()) && element.getJoinInputCount().matches("\\d+"))
                        json.append(",\n      \"joinInputCount\": ").append(element.getJoinInputCount());
                }
                if (element.isSignalNode() && !element.getLaunchProcess().isEmpty())
                    json.append(",\n      \"launch_process\": \"").append(escapeJSON(element.getLaunchProcess())).append("\"");
            }
            
            // Save colors if custom (applies to all element types)
            if (element.getFillColor() != null) {
                json.append(",\n      \"fill_color\": \"").append(colorToHex(element.getFillColor())).append("\"");
            }
            if (element.getBorderColor() != null) {
                json.append(",\n      \"border_color\": \"").append(colorToHex(element.getBorderColor())).append("\"");
            }
            
            json.append("\n    }");
            if (i < elements.size() - 1) json.append(",");
            json.append("\n");
        }
        
        json.append("  ],\n");
        json.append("  \"arrows\": [\n");
        
        // Export arrows
        for (int i = 0; i < arrows.size(); i++) {
            Arrow arrow = arrows.get(i);
            json.append("    {\n");
            json.append("      \"source\": \"").append(escapeJSON(arrow.getSource().getId())).append("\",\n");
            json.append("      \"target\": \"").append(escapeJSON(arrow.getTarget().getId())).append("\",\n");
            json.append("      \"label\": \"").append(escapeJSON(arrow.getLabel())).append("\",\n");
            json.append("      \"guardCondition\": \"").append(escapeJSON(arrow.getGuardCondition())).append("\",\n");
            json.append("      \"decision_value\": \"").append(escapeJSON(arrow.getDecisionValue())).append("\",\n");
            json.append("      \"endpoint\": \"").append(escapeJSON(arrow.getEndpoint())).append("\"");
            if (arrow.getTokens() != null) json.append(",\n      \"tokens\": ").append(arrow.getTokens());
            
            // Add waypoints if any
            if (!arrow.getWaypoints().isEmpty()) {
                json.append(",\n      \"waypoints\": [\n");
                List<Point> waypoints = arrow.getWaypoints();
                for (int j = 0; j < waypoints.size(); j++) {
                    Point wp = waypoints.get(j);
                    json.append("        {\"x\": ").append(wp.x).append(", \"y\": ").append(wp.y).append("}");
                    if (j < waypoints.size() - 1) json.append(",");
                    json.append("\n");
                }
                json.append("      ]");
            }
            
            // Add label offset if any
            Point labelOffset = arrow.getLabelOffset();
            if (labelOffset != null && (labelOffset.x != 0 || labelOffset.y != 0)) {
                json.append(",\n      \"labelOffsetX\": ").append(labelOffset.x);
                json.append(",\n      \"labelOffsetY\": ").append(labelOffset.y);
            }
            
            // Add connection type and availability for network connections
            if (arrow.isNetworkConnection()) {
                json.append(",\n      \"connection_type\": \"NETWORK\"");
                json.append(",\n      \"availability\": ").append(arrow.getAvailability());
            }
            
            json.append("\n    }");
            if (i < arrows.size() - 1) json.append(",");
            json.append("\n");
        }
        
        json.append("  ],\n");
        json.append("  \"textElements\": [\n");
        
        // Export text elements
        for (int i = 0; i < textElements.size(); i++) {
            TextElement textElement = textElements.get(i);
            json.append("    {\n");
            json.append("      \"x\": ").append(textElement.getX()).append(",\n");
            json.append("      \"y\": ").append(textElement.getY()).append(",\n");
            json.append("      \"text\": \"").append(escapeJSON(textElement.getText())).append("\",\n");
            json.append("      \"fontSize\": ").append(textElement.getFont().getSize()).append(",\n");
            json.append("      \"fontStyle\": ").append(textElement.getFont().getStyle()).append(",\n");
            json.append("      \"color\": ").append(textElement.getColor().getRGB()).append("\n");
            json.append("    }");
            if (i < textElements.size() - 1) json.append(",");
            json.append("\n");
        }
        
        json.append("  ]\n");
        json.append("}\n");
        
        return json.toString();
    }
    
    public void loadFromJSON(String json) throws Exception {
        clear();
        serviceDeploymentReference = extractValue(json, "serviceDeployment");
        if (serviceDeploymentReference == null) serviceDeploymentReference = "";
        catalogueReference = extractValue(json, "catalog");
        launcherReference = extractValue(json, "launcher");
        if (launcherReference == null) launcherReference = "";
        if (catalogueReference == null) catalogueReference = "";
        serviceRegistry.loadProcessReferences(serviceDeploymentReference, catalogueReference, definitionLocation);
        // An initialiser or collector names no catalogue (its places run the hosts' own services): show the standard one.
        if (serviceRegistry.problem() != null && isAdministrativeProcess()) serviceRegistry.useStandardCatalogue(definitionLocation);

        // Extract and store metadata section if present
        if (json.contains("\"metadata\"")) {
            metadataJSON = extractSectionAsJSON(json, "\"metadata\"");
        } else {
            metadataJSON = null;
        }
        
        // Extract and store processType if present
        if (json.contains("\"processType\"")) {
            processType = extractValue(json, "processType");
        } else {
            processType = null;
        }
        
        // Extract and store documentation section if present
        if (json.contains("\"documentation\"")) {
            documentationJSON = extractSectionAsJSON(json, "\"documentation\"");
        } else {
            documentationJSON = null;
        }
        
        // Simple JSON parser for our specific format
        Map<String, ProcessElement> idMap = new HashMap<>();
        
        // Parse elements
        String elementsSection = extractSection(json, "\"elements\"");
        String[] elementBlocks = splitJSONObjects(elementsSection);
        
        for (String block : elementBlocks) {
            if (block.trim().isEmpty()) continue;
            
            String typeStr = extractValue(block, "type");
            ProcessElement.Type type;
            if ("PLACE".equals(typeStr)) {
                type = ProcessElement.Type.PLACE;
            } else if ("EVENT_GENERATOR".equals(typeStr)) {
                type = ProcessElement.Type.EVENT_GENERATOR;
            } else {
                type = ProcessElement.Type.TRANSITION;
            }
            
            int x = Integer.parseInt(extractValue(block, "x"));
            int y = Integer.parseInt(extractValue(block, "y"));
            
            ProcessElement element = new ProcessElement(type, x, y);
            
            // Load width and height if present
            String widthStr = extractValue(block, "width");
            String heightStr = extractValue(block, "height");
            if (widthStr != null && heightStr != null) {
                int width = Integer.parseInt(widthStr);
                int height = Integer.parseInt(heightStr);
                
                element.setWidth(width);
                element.setHeight(height);
            }
            
            // Load rotation for transitions and event generators
            if (type == ProcessElement.Type.TRANSITION || type == ProcessElement.Type.EVENT_GENERATOR) {
                String rotationStr = extractValue(block, "rotation");
                if (rotationStr != null) {
                    element.setRotationAngle(Double.parseDouble(rotationStr));
                }
            }
            
            String id = extractValue(block, "id");
            String label = extractValue(block, "label");
            
            element.setLabel(label);
            
            if (type == ProcessElement.Type.PLACE) {
                String service = extractValue(block, "service");
                if (service != null) element.setService(service);
                element.setServiceInstance(extractValue(block, "serviceInstance"));
                
                // Try to load operations - handle both new format (with arguments) and old format (string array)
                try {
                    String operationsSection = extractArraySection(block, "operations");
                    if (operationsSection != null && !operationsSection.trim().isEmpty()) {
                        // Check if this is the new format (contains objects) or old format (contains strings)
                        if (operationsSection.contains("{")) {
                            // New format: array of operation objects with arguments
                            String[] operationBlocks = splitJSONObjects(operationsSection);
                            for (String opBlock : operationBlocks) {
                                if (opBlock.trim().isEmpty()) continue;
                                
                                String opName = extractValue(opBlock, "name");
                                if (opName != null && !opName.trim().isEmpty()) {
                                    ServiceOperation serviceOp = new ServiceOperation(opName.trim());
                                    String result = extractValue(opBlock, "returnAttribute");
                                    if (result == null) result = extractValue(block, "returnAttribute");
                                    serviceOp.setReturnAttribute(result);
                                    
                                    // Try to load arguments
                                    String argsSection = extractArraySection(opBlock, "arguments");
                                    if (argsSection != null && !argsSection.trim().isEmpty()) {
                                        String[] argBlocks = splitJSONObjects(argsSection);
                                        for (String argBlock : argBlocks) {
                                            if (argBlock.trim().isEmpty()) continue;
                                            
                                            String argName = extractValue(argBlock, "name");
                                            String argType = extractValue(argBlock, "type");
                                            String argValue = extractValue(argBlock, "value");
                                            String argRequired = extractValue(argBlock, "required");
                                            
                                            if (argName != null && !argName.trim().isEmpty()) {
                                                ServiceArgument arg = new ServiceArgument(
                                                    argName.trim(),
                                                    argType != null ? argType : "String",
                                                    argValue != null ? argValue : "",
                                                    "true".equalsIgnoreCase(argRequired)
                                                );
                                                serviceOp.addArgument(arg);
                                            }
                                        }
                                    }
                                    
                                    element.addServiceOperation(serviceOp);
                                }
                            }
                        } else {
                            // Old format: array of operation name strings
                            String[] operationsArray = splitArrayValues(operationsSection);
                            for (String op : operationsArray) {
                                op = op.trim();
                                if (!op.isEmpty()) {
                                    element.addOperation(op);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    // Operations array not found or error parsing, try old format
                    System.out.println("Error parsing operations: " + e.getMessage());
                }
                
                // Backward compatibility: try loading old "operation" field (single operation)
                if (element.getServiceOperations().isEmpty()) {
                    String operation = extractValue(block, "operation");
                    if (operation != null && !operation.trim().isEmpty()) {
                        element.addOperation(operation);
                    }
                }
            } else if (type == ProcessElement.Type.EVENT_GENERATOR) {
                // Load Event Generator specific properties
                // EVENT_GENERATOR is simplified - just rate and version
                // Service/operations not needed as token generation is external
                String generatorRate = extractValue(block, "generator_rate");
                String tokenVersion = extractValue(block, "token_version");
                
                if (generatorRate != null && !generatorRate.isEmpty()) {
                    element.setGeneratorRate(generatorRate);
                }
                if (tokenVersion != null && !tokenVersion.isEmpty()) {
                    element.setTokenVersion(tokenVersion);
                }
                // token_data (fixed name=value fields) from older processes is not kept: a token's data comes from its token data file.
                element.setRandomArrivals("random".equals(extractValue(block, "arrival_mode")));
                String tokenFormat = extractValue(block, "token_format");
                if (tokenFormat != null) element.setTokenFormat(tokenFormat);
                element.setEventTriggerFile(extractValue(block, "event_trigger_file"));
                
                // Parse fork_behavior if present
                if (block.contains("\"fork_behavior\"")) {
                    String forkSection = extractSectionAsJSON(block, "\"fork_behavior\"");
                    if (forkSection != null) {
                        String enabledStr = extractValue(forkSection, "enabled");
                        String childCountStr = extractValue(forkSection, "child_count");
                        String joinTarget = extractValue(forkSection, "join_target");
                        
                        boolean enabled = "true".equalsIgnoreCase(enabledStr);
                        int childCount = 0;
                        if (childCountStr != null) {
                            try {
                                childCount = Integer.parseInt(childCountStr);
                            } catch (NumberFormatException e) {
                                // ignore
                            }
                        }
                        
                        element.setForkEnabled(enabled);
                        element.setForkChildCount(childCount);
                        element.setForkJoinTarget(joinTarget);
                    }
                }
                
                // Note: service and operations are ignored for EVENT_GENERATOR
                // as token generation is handled by external GenericHealthcareTokenGenerator
            } else {
                String nodeType = extractValue(block, "node_type");
                String nodeValue = extractValue(block, "node_value");
                String transitionType = extractValue(block, "transition_type");
                
                // Set defaults if empty or null
                if (nodeType == null || nodeType.trim().isEmpty()) {
                    nodeType = "EdgeNode";
                }
                if (nodeValue == null || nodeValue.trim().isEmpty()) {
                    nodeValue = "EDGE_NODE";
                }
                if (transitionType == null || transitionType.trim().isEmpty()) {
                    // Infer from label if not specified
                    transitionType = element.inferTransitionTypeFromLabel();
                }
                
                element.setNodeType(nodeType);
                element.setNodeValue(nodeValue);
                element.setTransitionType(transitionType);
                
                // Only load buffer for T_in transitions
                if ("T_in".equals(transitionType)) {
                    String buffer = extractValue(block, "buffer");
                    if (buffer == null || buffer.trim().isEmpty()) {
                        buffer = "10";
                    }
                    element.setBuffer(buffer);
                }
                element.setJoinInputCount(extractValue(block, "joinInputCount"));   // kept as written, so saving does not drop it
                element.setLaunchProcess(extractValue(block, "launch_process"));
            }
            
            // Load colors if present (applies to all element types)
            String fillColorStr = extractValue(block, "fill_color");
            if (fillColorStr != null && !fillColorStr.isEmpty()) {
                element.setFillColor(hexToColor(fillColorStr));
            }
            String borderColorStr = extractValue(block, "border_color");
            if (borderColorStr != null && !borderColorStr.isEmpty()) {
                element.setBorderColor(hexToColor(borderColorStr));
            }
            
            elements.add(element);
            idMap.put(id, element);
        }
        
        // Parse arrows
        String arrowsSection = extractSection(json, "\"arrows\"");
        String[] arrowBlocks = splitJSONObjects(arrowsSection);
        
        for (String block : arrowBlocks) {
            if (block.trim().isEmpty()) continue;
            
            String sourceId = extractValue(block, "source");
            String targetId = extractValue(block, "target");
            String label = extractValue(block, "label");
            // Try new key first, fall back to old key for backward compatibility
            String guardCondition = extractValue(block, "guardCondition");
            if (guardCondition == null) {
                guardCondition = extractValue(block, "condition");
            }
            String decisionValue = extractValue(block, "decision_value");
            
            ProcessElement source = idMap.get(sourceId);
            ProcessElement target = idMap.get(targetId);
            
            if (source != null && target != null) {
                Arrow arrow = new Arrow(source, target);
                if (label != null) arrow.setLabel(label);
                if (guardCondition != null) arrow.setGuardCondition(guardCondition);
                if (decisionValue != null) arrow.setDecisionValue(decisionValue);
                
                // Load endpoint if present
                String endpoint = extractValue(block, "endpoint");
                if (endpoint != null) arrow.setEndpoint(endpoint);
                String tokens = extractValue(block, "tokens");
                if (tokens != null && tokens.trim().matches("\\d+")) arrow.setTokens(Integer.valueOf(tokens.trim()));
                
                // Load waypoints if present
                String waypointsSection = extractSection(block, "\"waypoints\"");
                if (!waypointsSection.isEmpty()) {
                    String[] waypointBlocks = splitJSONObjects(waypointsSection);
                    for (String wpBlock : waypointBlocks) {
                        if (wpBlock.trim().isEmpty()) continue;
                        int wpX = Integer.parseInt(extractValue(wpBlock, "x"));
                        int wpY = Integer.parseInt(extractValue(wpBlock, "y"));
                        arrow.getWaypoints().add(new Point(wpX, wpY));
                    }
                }
                
                // Load label offset if present
                String labelOffsetXStr = extractValue(block, "labelOffsetX");
                String labelOffsetYStr = extractValue(block, "labelOffsetY");
                if (labelOffsetXStr != null && labelOffsetYStr != null) {
                    int offsetX = Integer.parseInt(labelOffsetXStr);
                    int offsetY = Integer.parseInt(labelOffsetYStr);
                    arrow.setLabelOffset(offsetX, offsetY);
                }
                
                // Load connection type and availability
                String connectionType = extractValue(block, "connection_type");
                if ("NETWORK".equals(connectionType)) {
                    arrow.setNetworkConnection(true);
                    String availabilityStr = extractValue(block, "availability");
                    if (availabilityStr != null) {
                        try {
                            arrow.setAvailability(Double.parseDouble(availabilityStr));
                        } catch (NumberFormatException e) {
                            arrow.setAvailability(1.0);
                        }
                    }
                }
                
                arrows.add(arrow);
            }
        }
        
        // Auto-cleanup: Remove invalid self-loops on places
        arrows.removeIf(arrow -> {
            if (arrow.getSource() == arrow.getTarget() && 
                arrow.getSource().getType() == ProcessElement.Type.PLACE) {
                System.out.println("Removed invalid self-loop on Place: " + arrow.getSource().getLabel());
                return true;
            }
            return false;
        });
        
        // A transition attached to a place is that place's T_in or T_out, whatever the file says.
        typesCorrectedOnLoad = fixTransitionTypes();

        // Parse text elements if present
        try {
            String textSection = extractSection(json, "\"textElements\"");
            if (!textSection.isEmpty()) {
                String[] textBlocks = splitJSONObjects(textSection);
                
                for (String block : textBlocks) {
                    if (block.trim().isEmpty()) continue;
                    
                    int x = Integer.parseInt(extractValue(block, "x"));
                    int y = Integer.parseInt(extractValue(block, "y"));
                    String text = extractValue(block, "text");
                    
                    TextElement textElement = new TextElement(x, y, text);
                    
                    // Load font size and style if present
                    String fontSizeStr = extractValue(block, "fontSize");
                    String fontStyleStr = extractValue(block, "fontStyle");
                    if (fontSizeStr != null) {
                        textElement.setFontSize(Integer.parseInt(fontSizeStr));
                    }
                    if (fontStyleStr != null) {
                        textElement.setFontStyle(Integer.parseInt(fontStyleStr));
                    }
                    
                    // Load color if present
                    String colorStr = extractValue(block, "color");
                    if (colorStr != null) {
                        textElement.setColor(new Color(Integer.parseInt(colorStr)));
                    }
                    
                    textElements.add(textElement);
                }
            }
        } catch (Exception e) {
            // Text elements section not found or error parsing - that's okay, continue
            System.out.println("No text elements found or error loading text elements: " + e.getMessage());
        }
        
        // Update canvas size based on loaded elements to restore scroll bars
        updateCanvasSize();
        
        repaint();
    }
    
    /**
     * Update canvas preferred size based on element positions and zoom level
     */
    private void updateCanvasSize() {
        int baseWidth = 800;
        int baseHeight = 600;
        
        if (!elements.isEmpty()) {
            for (ProcessElement element : elements) {
                int right = element.getX() + element.getWidth() + 100; // Add margin
                int bottom = element.getY() + element.getHeight() + 100;
                baseWidth = Math.max(baseWidth, right);
                baseHeight = Math.max(baseHeight, bottom);
            }
        }
        // The canvas must also scroll far enough to reach text annotations.
        for (TextElement text : textElements) {
            Rectangle bounds = text.getBounds();
            baseWidth = Math.max(baseWidth, bounds.x + bounds.width + 100);
            baseHeight = Math.max(baseHeight, bounds.y + bounds.height + 100);
        }

        // Waypoints can lie beyond their end Places and must remain scrollable.
        for (Arrow arrow : arrows) {
            for (Point waypoint : arrow.getWaypoints()) {
                baseWidth = Math.max(baseWidth, waypoint.x + 100);
                baseHeight = Math.max(baseHeight, waypoint.y + 100);
            }
        }

        // Leave a viewport's width/height beyond the last element. Otherwise
        // zoom-out close to the right/bottom edge hits the scrollbar limit.
        JViewport viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
        int paddingX = viewport == null ? 0 : viewport.getExtentSize().width;
        int paddingY = viewport == null ? 0 : viewport.getExtentSize().height;
        int scaledWidth = (int) Math.ceil(viewOriginX + baseWidth * zoomScale) + paddingX;
        int scaledHeight = (int) Math.ceil(viewOriginY + baseHeight * zoomScale) + paddingY;

        setPreferredSize(new Dimension(scaledWidth, scaledHeight));
        revalidate();
    }
    
    private String escapeJSON(String str) {
        if (str == null) return "";
        return str.replace("\\", "\\\\")
                  .replace("\"", "\\\"")
                  .replace("\n", "\\n")
                  .replace("\r", "\\r")
                  .replace("\t", "\\t");
    }
    
    /**
     * Convert a Color to hex string (e.g., "#FF5500")
     */
    private String colorToHex(Color c) {
        if (c == null) return "";
        return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }
    
    /**
     * Convert a hex string (e.g., "#FF5500") to Color
     */
    private Color hexToColor(String hex) {
        if (hex == null || hex.isEmpty()) return null;
        try {
            if (hex.startsWith("#")) {
                hex = hex.substring(1);
            }
            int r = Integer.parseInt(hex.substring(0, 2), 16);
            int g = Integer.parseInt(hex.substring(2, 4), 16);
            int b = Integer.parseInt(hex.substring(4, 6), 16);
            return new Color(r, g, b);
        } catch (Exception e) {
            return null;
        }
    }
    
    /**
     * Extract a JSON section (object) as a complete JSON string for preservation
     */
    private String extractSectionAsJSON(String json, String key) {
        int start = json.indexOf(key);
        if (start == -1) return null;
        
        // Find the opening brace after the key
        start = json.indexOf("{", start);
        if (start == -1) return null;
        
        // Count braces to find matching close
        int braceCount = 0;
        int end = start;
        for (int i = start; i < json.length(); i++) {
            if (json.charAt(i) == '{') {
                braceCount++;
            } else if (json.charAt(i) == '}') {
                braceCount--;
                if (braceCount == 0) {
                    end = i;
                    break;
                }
            }
        }
        
        return json.substring(start, end + 1);
    }
    
    private String extractSection(String json, String key) {
        int start = json.indexOf(key + ": [");
        if (start == -1) return "";
        start = json.indexOf("[", start);
        
        // Count brackets to handle nested arrays properly
        int bracketCount = 0;
        int end = start;
        for (int i = start; i < json.length(); i++) {
            if (json.charAt(i) == '[') {
                bracketCount++;
            } else if (json.charAt(i) == ']') {
                bracketCount--;
                if (bracketCount == 0) {
                    end = i;
                    break;
                }
            }
        }
        
        return json.substring(start + 1, end);
    }
    
    private String[] splitJSONObjects(String section) {
        List<String> objects = new ArrayList<>();
        int braceCount = 0;
        int start = 0;
        
        for (int i = 0; i < section.length(); i++) {
            char c = section.charAt(i);
            if (c == '{') {
                if (braceCount == 0) start = i;
                braceCount++;
            } else if (c == '}') {
                braceCount--;
                if (braceCount == 0) {
                    objects.add(section.substring(start, i + 1));
                }
            }
        }
        
        return objects.toArray(new String[0]);
    }
    
    private String extractValue(String block, String key) {
        String pattern = "\"" + key + "\":";
        int start = block.indexOf(pattern);
        if (start == -1) return null;
        
        start = block.indexOf(":", start) + 1;
        while (start < block.length() && Character.isWhitespace(block.charAt(start))) start++;
        
        if (block.charAt(start) == '"') {
            // String value
            start++;
            int end = start;
            while (end < block.length()) {
                if (block.charAt(end) == '"' && block.charAt(end - 1) != '\\') break;
                end++;
            }
            return block.substring(start, end)
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\");
        } else if (block.substring(start).startsWith("true")) {
            // Boolean true
            return "true";
        } else if (block.substring(start).startsWith("false")) {
            // Boolean false
            return "false";
        } else if (block.substring(start).startsWith("null")) {
            // Null value
            return null;
        } else {
            // Number value
            int end = start;
            while (end < block.length() && (Character.isDigit(block.charAt(end)) || block.charAt(end) == '-' || block.charAt(end) == '.')) end++;
            return block.substring(start, end).trim();
        }
    }
    
    private String extractArraySection(String block, String key) {
        String pattern = "\"" + key + "\":";
        int start = block.indexOf(pattern);
        if (start == -1) return null;
        
        start = block.indexOf("[", start);
        if (start == -1) return null;
        
        // Count brackets to handle nested arrays
        int bracketCount = 0;
        int end = start;
        for (int i = start; i < block.length(); i++) {
            if (block.charAt(i) == '[') {
                bracketCount++;
            } else if (block.charAt(i) == ']') {
                bracketCount--;
                if (bracketCount == 0) {
                    end = i;
                    break;
                }
            }
        }
        
        return block.substring(start + 1, end);
    }
    
    private String[] splitArrayValues(String arrayContent) {
        List<String> values = new ArrayList<>();
        boolean inQuotes = false;
        int start = 0;
        
        for (int i = 0; i < arrayContent.length(); i++) {
            char c = arrayContent.charAt(i);
            if (c == '"' && (i == 0 || arrayContent.charAt(i - 1) != '\\')) {
                inQuotes = !inQuotes;
            } else if (c == ',' && !inQuotes) {
                String value = arrayContent.substring(start, i).trim();
                if (value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                // Unescape JSON strings
                value = value.replace("\\n", "\n")
                             .replace("\\r", "\r")
                             .replace("\\t", "\t")
                             .replace("\\\"", "\"")
                             .replace("\\\\", "\\");
                if (!value.isEmpty()) {
                    values.add(value);
                }
                start = i + 1;
            }
        }
        
        // Add last value
        if (start < arrayContent.length()) {
            String value = arrayContent.substring(start).trim();
            if (value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            // Unescape JSON strings
            value = value.replace("\\n", "\n")
                         .replace("\\r", "\r")
                         .replace("\\t", "\t")
                         .replace("\\\"", "\"")
                         .replace("\\\\", "\\");
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        
        return values.toArray(new String[0]);
    }
    
    
    public void clear() {
        elements.clear();
        arrows.clear();
        textElements.clear();
        selectedElements.clear();
        selectedTextElements.clear();
        selectedArrow = null;
        selectedTextElement = null;
        metadataJSON = null;
        documentationJSON = null;
        processType = null;
        serviceDeploymentReference = "";
        launcherReference = "";
        pendingNodes.clear();
        serviceRegistry.useStandardCatalogue(definitionLocation);   // a new process does not inherit the last one's catalogue
        notifySelectionChanged(null);  // Clear attributes panel
        deploymentChanged();
    }
    
    /**
     * Check if a label is already used by another element
     */
    public boolean isLabelDuplicate(String label, ProcessElement excludeElement) {
        for (ProcessElement element : elements) {
            if (element != excludeElement && element.getLabel().equals(label)) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Validate the Petri net for duplicate labels/IDs and other issues
     * @return List of validation error messages (empty if valid)
     */
    public List<String> validatePetriNet() {
        List<String> errors = new ArrayList<>();
        errors.addAll(validateServiceContracts());
        errors.addAll(deploymentGaps());
        errors.addAll(nodeConflicts());
        Map<String, List<ProcessElement>> labelMap = new HashMap<>();
        
        // Check for duplicate labels/IDs
        for (ProcessElement element : elements) {
            String label = element.getLabel();
            if (label == null || label.trim().isEmpty()) {
                errors.add("Element at (" + element.getX() + ", " + element.getY() + ") has no label");
                continue;
            }
            
            labelMap.computeIfAbsent(label, k -> new ArrayList<>()).add(element);
        }
        
        // Report duplicates
        for (Map.Entry<String, List<ProcessElement>> entry : labelMap.entrySet()) {
            if (entry.getValue().size() > 1) {
                StringBuilder locations = new StringBuilder();
                for (ProcessElement elem : entry.getValue()) {
                    if (locations.length() > 0) locations.append(", ");
                    locations.append("(").append(elem.getX()).append(", ").append(elem.getY()).append(")");
                }
                errors.add("Duplicate label '" + entry.getKey() + "' found at positions: " + locations);
            }
        }
        
        // Check for incomplete Places (missing service or operations)
        List<String> incompletePlaces = new ArrayList<>();
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.PLACE) {
                String service = element.getService();
                List<String> operations = element.getOperations();
                
                boolean missingService = (service == null || service.trim().isEmpty());
                boolean missingOperations = (operations == null || operations.isEmpty());
                
                if (missingService && missingOperations) {
                    incompletePlaces.add("Place '" + element.getLabel() + "' is missing both service name and operations");
                } else if (missingService) {
                    incompletePlaces.add("Place '" + element.getLabel() + "' is missing service name");
                } else if (missingOperations) {
                    incompletePlaces.add("Place '" + element.getLabel() + "' is missing operations (empty list)");
                }
            }
        }
        
        if (!incompletePlaces.isEmpty()) {
            StringBuilder message = new StringBuilder(
                "Incomplete Place definitions found. Each Place must have a service name and at least one operation:\n"
            );
            for (String issue : incompletePlaces) {
                message.append("\n  - ").append(issue);
            }
            errors.add(message.toString());
        }
        
        // Check for disconnected arrows (source or target deleted)
        List<Arrow> invalidArrows = new ArrayList<>();
        for (Arrow arrow : arrows) {
            if (!elements.contains(arrow.getSource()) || !elements.contains(arrow.getTarget())) {
                invalidArrows.add(arrow);
            }
        }
        
        if (!invalidArrows.isEmpty()) {
            errors.add(invalidArrows.size() + " arrow(s) have invalid source or target");
        }
        
        // Check for invalid place-to-place connections
        List<String> placeToPlaceConnections = new ArrayList<>();
        List<String> selfLoopPlaces = new ArrayList<>();
        
        for (Arrow arrow : arrows) {
            if (elements.contains(arrow.getSource()) && elements.contains(arrow.getTarget())) {
                ProcessElement source = arrow.getSource();
                ProcessElement target = arrow.getTarget();
                
                // Places cannot connect to places (invalid in Petri nets)
                if (source.getType() == ProcessElement.Type.PLACE && 
                    target.getType() == ProcessElement.Type.PLACE) {
                    
                    if (source == target) {
                        // Self-loop on a place
                        selfLoopPlaces.add(source.getLabel() + " (self-loop - may be invisible)");
                    } else {
                        placeToPlaceConnections.add(source.getLabel() + " -> " + target.getLabel());
                    }
                }
                // Transitions CAN connect to transitions (valid in Petri nets)
            }
        }
        
        if (!selfLoopPlaces.isEmpty()) {
            StringBuilder message = new StringBuilder("Invalid self-loops on Places (these may be invisible):");
            for (String connection : selfLoopPlaces) {
                message.append("\n  - ").append(connection);
            }
            errors.add(message.toString());
        }
        
        if (!placeToPlaceConnections.isEmpty()) {
            StringBuilder message = new StringBuilder("Places cannot connect to Places. Invalid connections found:");
            for (String connection : placeToPlaceConnections) {
                message.append("\n  - ").append(connection);
            }
            errors.add(message.toString());
        }
        
        // Check for T_out TERMINATION transitions with outgoing arrows
        List<String> terminationWithOutgoing = new ArrayList<>();
        
        for (ProcessElement element : elements) {
            if (element.getType() == ProcessElement.Type.TRANSITION) {
                String label = element.getLabel();
                String nodeType = element.getNodeType();
                String nodeValue = element.getNodeValue();
                
                // Check if this is a T_out transition (by label)
                boolean isTOut = label != null && label.startsWith("T_out_");
                
                // Check if it has TERMINATE in either nodeType or nodeValue
                // (matches both "TERMINATION" and "TerminateNode")
                boolean isTermination = (nodeType != null && nodeType.toUpperCase().contains("TERMINATE")) ||
                                       (nodeValue != null && nodeValue.toUpperCase().contains("TERMINATE"));
                
                // If this is a T_out TERMINATION transition, check for outgoing arrows
                if (isTOut && isTermination) {
                    for (Arrow arrow : arrows) {
                        if (arrow.getSource() == element) {
                            String targetLabel = arrow.getTarget().getLabel();
                            terminationWithOutgoing.add(
                                element.getLabel() + " -> " + targetLabel + 
                                " (T_out TERMINATION transitions should not have outgoing connections)"
                            );
                        }
                    }
                }
            }
        }
        
        if (!terminationWithOutgoing.isEmpty()) {
            StringBuilder message = new StringBuilder(
                "T_out TERMINATION transitions with outgoing arrows found. " +
                "TERMINATION transitions mark the end of a workflow and should not have outgoing connections:"
            );
            for (String issue : terminationWithOutgoing) {
                message.append("\n  - ").append(issue);
            }
            errors.add(message.toString());
        }
        
        // Check for missing endpoints at merge points with multi-operation places
        List<String> missingEndpoints = new ArrayList<>();
        
        for (ProcessElement place : elements) {
            if (place.getType() == ProcessElement.Type.PLACE && place.getOperations().size() > 1) {
                // This place has multiple operations
                // Find transitions that lead to this place (incoming transitions)
                List<ProcessElement> incomingTransitions = new ArrayList<>();
                for (Arrow arrow : arrows) {
                    if (arrow.getTarget() == place && 
                        arrow.getSource().getType() == ProcessElement.Type.TRANSITION) {
                        incomingTransitions.add(arrow.getSource());
                    }
                }
                
                // For each incoming transition, check if it's a merge point
                for (ProcessElement transition : incomingTransitions) {
                    // Count arrows coming into this transition
                    List<Arrow> arrowsToTransition = new ArrayList<>();
                    for (Arrow arrow : arrows) {
                        if (arrow.getTarget() == transition) {
                            arrowsToTransition.add(arrow);
                        }
                    }
                    
                    // If this transition has multiple incoming arrows (merge point)
                    if (arrowsToTransition.size() > 1) {
                        // Each incoming arrow must have an endpoint specified
                        for (Arrow arrow : arrowsToTransition) {
                            String endpoint = arrow.getEndpoint();
                            if (endpoint == null || endpoint.trim().isEmpty()) {
                                String sourceLabel = arrow.getSource().getLabel();
                                String transitionLabel = transition.getLabel();
                                String placeLabel = place.getLabel();
                                
                                missingEndpoints.add(
                                    sourceLabel + " -> " + transitionLabel + " -> " + placeLabel + 
                                    " (place has " + place.getOperations().size() + " operations: " + 
                                    String.join(", ", place.getOperations()) + ")"
                                );
                            }
                        }
                    }
                }
            }
        }
        
        if (!missingEndpoints.isEmpty()) {
            StringBuilder message = new StringBuilder(
                "Missing endpoint specification at merge points. " +
                "When multiple paths merge into a transition leading to a multi-operation place, " +
                "each incoming arrow must specify which operation to invoke:\n"
            );
            for (String issue : missingEndpoints) {
                message.append("\n  - ").append(issue);
            }
            errors.add(message.toString());
        }
        
        // Check for T_in_<name> -> <name> -> T_out_<name> pattern consistency
        List<String> namingMismatches = new ArrayList<>();
        
        for (ProcessElement place : elements) {
            if (place.getType() != ProcessElement.Type.PLACE) continue;
            
            String placeName = place.getLabel();
            
            // Find direct incoming transitions (source is transition, target is this place)
            List<ProcessElement> incomingTransitions = new ArrayList<>();
            for (Arrow arrow : arrows) {
                if (arrow.getTarget() == place && 
                    arrow.getSource().getType() == ProcessElement.Type.TRANSITION) {
                    incomingTransitions.add(arrow.getSource());
                }
            }
            
            // Find direct outgoing transitions (source is this place, target is transition)
            List<ProcessElement> outgoingTransitions = new ArrayList<>();
            for (Arrow arrow : arrows) {
                if (arrow.getSource() == place && 
                    arrow.getTarget().getType() == ProcessElement.Type.TRANSITION) {
                    outgoingTransitions.add(arrow.getTarget());
                }
            }
            
            // T_in_<name> and T_out_<name> are named after the place: its label, or the node it is
            // deployed to (the runtime names a host's transitions after its node, e.g. T_in_P2).
            List<String> names = new ArrayList<>(); names.add(placeName);
            String node = nodeFor(place);
            if (!node.isEmpty() && !node.equals(placeName)) names.add(node);
            String inName = null, outName = null;
            for (ProcessElement inTransition : incomingTransitions) {
                String inLabel = inTransition.getLabel();
                if (!inLabel.startsWith("T_in_")) continue;
                String suffix = inLabel.substring(5);
                if (names.contains(suffix)) { if (inName == null) inName = suffix; }
                else namingMismatches.add("T_in transition '" + inLabel + "' connects to Place '" + placeName + "' (expected " + either("T_in_", names) + ")");
            }
            for (ProcessElement outTransition : outgoingTransitions) {
                String outLabel = outTransition.getLabel();
                if (!outLabel.startsWith("T_out_")) continue;
                String suffix = outLabel.substring(6);
                if (names.contains(suffix)) { if (outName == null) outName = suffix; }
                else namingMismatches.add("T_out transition '" + outLabel + "' connects to Place '" + placeName + "' (expected " + either("T_out_", names) + ")");
            }
            // A place with T_in_<name> must leave through T_out_<the same name>.
            if (inName != null && outName == null) {
                if (outgoingTransitions.isEmpty()) {
                    namingMismatches.add("Place '" + placeName + "' has 'T_in_" + inName + "' but no outgoing transition (expected 'T_out_" + inName + "')");
                } else {
                    List<String> outNames = new ArrayList<>();
                    for (ProcessElement outTransition : outgoingTransitions) outNames.add("'" + outTransition.getLabel() + "'");
                    namingMismatches.add("Place '" + placeName + "' has 'T_in_" + inName + "' but connects to " + String.join(", ", outNames) + " instead of 'T_out_" + inName + "'");
                }
            } else if (inName != null && !inName.equals(outName)) {
                namingMismatches.add("Place '" + placeName + "' has 'T_in_" + inName + "' and 'T_out_" + outName + "'; use the same name on both");
            }
        }
        
        if (!namingMismatches.isEmpty()) {
            StringBuilder message = new StringBuilder(
                "Naming pattern inconsistencies detected. " +
                "When using T_in_<name> or T_out_<name> transitions, " +
                "the <name> should be the connected Place's label or the node it is deployed to:\n"
            );
            for (String issue : namingMismatches) {
                message.append("\n  - ").append(issue);
            }
            errors.add(message.toString());
        }
        
        return errors;
    }
    
    /**
     * Copy selected elements, arrows, and text to clipboard
     */
    public void copySelection() {
        System.out.println("=== COPY SELECTION CALLED ===");
        System.out.println("Selected elements: " + selectedElements.size());
        System.out.println("Selected text: " + selectedTextElements.size());
        
        clipboardElements.clear();
        clipboardArrows.clear();
        clipboardTextElements.clear();
        
        // Copy selected elements (store COPIES, not references!)
        for (ProcessElement element : selectedElements) {
            clipboardElements.add(copyElement(element));
        }
        
        // Copy all selected annotations, not just the last clicked one.
        Set<TextElement> textSelection = new HashSet<>(selectedTextElements);
        if (selectedTextElement != null) textSelection.add(selectedTextElement);
        for (TextElement text : textSelection) {
            TextElement textCopy = new TextElement(text.getX(), text.getY(), text.getText());
            textCopy.setFont(text.getFont());
            textCopy.setColor(text.getColor());
            textCopy.setMaxWidth(text.getMaxWidth());
            textCopy.setCenterText(text.isCenterText());
            clipboardTextElements.add(textCopy);
        }
        
        // Copy arrows that connect selected elements (both source and target must be selected)
        // Store arrow DATA (labels + properties), not arrow objects
        clipboardArrows.clear();
        for (Arrow arrow : arrows) {
            if (selectedElements.contains(arrow.getSource()) && 
                selectedElements.contains(arrow.getTarget())) {
                // Create a NEW arrow with clipboard element references
                // Find the clipboard copies of source and target
                ProcessElement clipSource = null;
                ProcessElement clipTarget = null;
                
                for (ProcessElement clipElem : clipboardElements) {
                    if (clipElem.getLabel().equals(arrow.getSource().getLabel())) {
                        clipSource = clipElem;
                    }
                    if (clipElem.getLabel().equals(arrow.getTarget().getLabel())) {
                        clipTarget = clipElem;
                    }
                }
                
                if (clipSource != null && clipTarget != null) {
                    // Create a new arrow referencing clipboard copies
                    Arrow clipArrow = new Arrow(clipSource, clipTarget);
                    clipArrow.setLabel(arrow.getLabel());
                    clipArrow.setGuardCondition(arrow.getGuardCondition());
                    clipArrow.setDecisionValue(arrow.getDecisionValue());
                    clipArrow.setEndpoint(arrow.getEndpoint());
                    clipArrow.setTokens(arrow.getTokens());
                    
                    // Copy waypoints
                    for (Point wp : arrow.getWaypoints()) {
                        clipArrow.getWaypoints().add(new Point(wp.x, wp.y));
                    }
                    
                    // Copy label offset if present
                    if (arrow.getLabelOffset() != null) {
                        clipArrow.setLabelOffset(new Point(arrow.getLabelOffset().x, 
                                                           arrow.getLabelOffset().y));
                    }
                    
                    clipboardArrows.add(clipArrow);
                }
            }
        }
        
        System.out.println("Copied to clipboard:");
        System.out.println("  Elements: " + clipboardElements.size());
        System.out.println("  Arrows: " + clipboardArrows.size());
        System.out.println("  Text: " + clipboardTextElements.size());
    }
    
    /**
     * Paste elements from clipboard with offset
     */
    public void pasteFromClipboard() {
        System.out.println("=== PASTE FROM CLIPBOARD CALLED ===");
        System.out.println("Clipboard contents:");
        System.out.println("  Elements: " + clipboardElements.size());
        System.out.println("  Arrows: " + clipboardArrows.size());
        System.out.println("  Text: " + clipboardTextElements.size());
        
        if (clipboardElements.isEmpty() && clipboardTextElements.isEmpty()) {
            System.out.println("Nothing to paste!");
            return; // Nothing to paste
        }
        
        saveUndoState(); // Save state before pasting
        
        // Clear current selection
        clearSelection();
        
        // Map clipboard elements to new pasted elements
        Map<ProcessElement, ProcessElement> clipToNew = new HashMap<>();
        
        // Paste elements with offset
        for (ProcessElement clipElement : clipboardElements) {
            ProcessElement newElement = copyElement(clipElement);
            newElement.setPosition(clipElement.getX() + PASTE_OFFSET, 
                                  clipElement.getY() + PASTE_OFFSET);
            
            // Ensure unique labels
            String baseLabel = newElement.getLabel();
            if (baseLabel.endsWith("_copy")) {
                baseLabel = baseLabel.substring(0, baseLabel.length() - 5);
            }
            String uniqueLabel = baseLabel + "_copy";
            int counter = 1;
            while (isLabelDuplicate(uniqueLabel, null)) {
                uniqueLabel = baseLabel + "_copy" + counter;
                counter++;
            }
            newElement.setLabel(uniqueLabel);
            
            elements.add(newElement);
            selectedElements.add(newElement); // Select pasted elements
            
            // Map clipboard element to new pasted element
            clipToNew.put(clipElement, newElement);
        }
        
        // Paste arrows - now arrows reference clipboard elements directly
        for (Arrow clipArrow : clipboardArrows) {
            ProcessElement newSource = clipToNew.get(clipArrow.getSource());
            ProcessElement newTarget = clipToNew.get(clipArrow.getTarget());
            
            if (newSource != null && newTarget != null) {
                Arrow newArrow = new Arrow(newSource, newTarget);
                newArrow.setLabel(clipArrow.getLabel());
                newArrow.setGuardCondition(clipArrow.getGuardCondition());
                newArrow.setDecisionValue(clipArrow.getDecisionValue());
                newArrow.setEndpoint(clipArrow.getEndpoint());
                newArrow.setTokens(clipArrow.getTokens());
                
                // Copy waypoints with offset
                for (Point wp : clipArrow.getWaypoints()) {
                    newArrow.getWaypoints().add(new Point(wp.x + PASTE_OFFSET, wp.y + PASTE_OFFSET));
                }
                
                // Copy label offset if present
                if (clipArrow.getLabelOffset() != null) {
                    newArrow.setLabelOffset(new Point(clipArrow.getLabelOffset().x, 
                                                      clipArrow.getLabelOffset().y));
                }
                
                arrows.add(newArrow);
            }
        }
        fixTransitionTypes();
        
        // Paste text elements with offset
        for (TextElement clipText : clipboardTextElements) {
            TextElement newText = new TextElement(clipText.getX() + PASTE_OFFSET, 
                                                 clipText.getY() + PASTE_OFFSET, 
                                                 clipText.getText());
            newText.setFont(clipText.getFont());
            newText.setColor(clipText.getColor());
            newText.setMaxWidth(clipText.getMaxWidth());
            newText.setCenterText(clipText.isCenterText());
            textElements.add(newText);
            selectedTextElements.add(newText);
        }
        selectedTextElement = selectedTextElements.size() == 1
            ? selectedTextElements.iterator().next() : null;
        updateCanvasSize();

        repaint();
        notifyChange();
        
        System.out.println("Pasted " + selectedElements.size() + " elements");
    }
    
    /**
     * Create a deep copy of an element
     */
    private ProcessElement copyElement(ProcessElement original) {
        ProcessElement copy = new ProcessElement(original.getType(), 
                                                    original.getX(), 
                                                    original.getY());
        
        copy.setLabel(original.getLabel());
        copy.setWidth(original.getWidth());
        copy.setHeight(original.getHeight());
        copy.setRotationAngle(original.getRotationAngle());
        
        // Copy Place attributes
        if (original.getType() == ProcessElement.Type.PLACE) {
            copy.setService(original.getService());
            copy.setServiceInstance(original.getServiceInstance());
            // Deep copy ServiceOperations with their arguments
            for (ServiceOperation op : original.getServiceOperations()) {
                ServiceOperation opCopy = new ServiceOperation(op);
                copy.addServiceOperation(opCopy);
            }
        }
        
        if (original.getType() == ProcessElement.Type.EVENT_GENERATOR) {
            copy.setGeneratorRate(original.getGeneratorRate());
            copy.setTokenVersion(original.getTokenVersion());
            copy.setTokenFormat(original.getTokenFormat());
            copy.setRandomArrivals(original.isRandomArrivals());
            copy.setEventTriggerFile(original.getEventTriggerFile());
        }

        // Copy Transition attributes
        if (original.getType() == ProcessElement.Type.TRANSITION) {
            copy.setNodeType(original.getNodeType());
            copy.setNodeValue(original.getNodeValue());
            copy.setTransitionType(original.getTransitionType());
            copy.setBuffer(original.getBuffer());
            copy.setJoinInputCount(original.getJoinInputCount());
        }
        
        return copy;
    }
}