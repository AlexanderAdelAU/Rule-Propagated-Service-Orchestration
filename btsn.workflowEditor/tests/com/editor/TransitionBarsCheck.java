package com.editor;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.*;
import java.util.List;
import javax.swing.*;

/**
 * View > Transitions as Bars draws transitions as dark Petri-net bars, with the role written out beneath them in the
 * short form ("T_in · Join", "Buffer = 10"), and event generators as green bars. It is a view setting: saving the model
 * gives the same file in either style, boxes stay the default, and arrows end at the bar rather than the box's edge.
 */
public final class TransitionBarsCheck {
    public static void main(String[] args) throws Exception {
        File root = new File(args[0]).getCanonicalFile();
        File common = new File(root, "btsn.common");
        File dining = new File(common, "ProcessDefinitionFolder/petrinet/Workflow/Dining_Philosophers.json");
        File tutorial = new File(common, "ProcessDefinitionFolder/petrinet/Workflow/P1_Tutorial_Workflow.json");
        Throwable[] failure = new Throwable[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                check(!ProcessElement.isBarStyle(), "Boxes are not the default");
                Canvas boxes = load(dining);
                String savedAsBoxes = boxes.saveToJSON();
                ProcessElement tIn = boxes.findTransitionByLabel("T_in_P1");
                ProcessElement tOut = boxes.findTransitionByLabel("T_out_P1");
                ProcessElement table = boxes.findEventGeneratorByLabel("TABLE");
                check(tIn.getDrawWidth() == tIn.getWidth(), "A box is drawn at its own width");
                BufferedImage boxImage = paint(boxes);

                ProcessElement.setBarStyle(true);
                try {
                    Canvas bars = load(dining);
                    check(savedAsBoxes.equals(bars.saveToJSON()), "The model saved differently in bar style");
                    tIn = bars.findTransitionByLabel("T_in_P1");
                    tOut = bars.findTransitionByLabel("T_out_P1");
                    table = bars.findEventGeneratorByLabel("TABLE");
                    check(tIn.getDrawWidth() == ProcessElement.BAR_THICKNESS, "Bar thickness: " + tIn.getDrawWidth());
                    check(tIn.barCaption().equals(List.of("T_in \u00b7 Join", "Buffer = 10")), "T_in caption: " + tIn.barCaption());
                    check(tOut.barCaption().equals(List.of("T_out \u00b7 Fork")), "T_out caption: " + tOut.barCaption());
                    check(table.barCaption().equals(List.of("TABLE")), "Generator caption: " + table.barCaption());
                    ProcessElement terminate = load(tutorial).findTransitionByLabel("Terminate");
                    check(terminate.barCaption().equals(List.of("Terminate")), "A role repeating the name: " + terminate.barCaption());

                    // Painted: dark inside the bar, and the old box's side margin left unpainted by the bar.
                    BufferedImage barImage = paint(bars);
                    int cx = tIn.getX() + tIn.getWidth() / 2, low = tIn.getY() + tIn.getHeight() - 12;
                    int margin = cx + tIn.getWidth() / 2 - 3;
                    check(dark(barImage.getRGB(sx(bars, cx), sy(bars, low))), "The bar is not dark at its centre");
                    check(!dark(barImage.getRGB(sx(bars, margin), sy(bars, low))), "Bar style painted the box's margin");
                    check(!dark(boxImage.getRGB(sx(boxes, cx), sy(boxes, low))), "Box style is not a white box");
                    int[] green = rgb(barImage.getRGB(sx(bars, table.getX() + table.getWidth() / 2), sy(bars, table.getY() + table.getHeight() - 12)));
                    check(green[1] > green[0] + 60 && green[1] > green[2] + 60, "The generator bar is not green");

                    // Arrows end at the bar, not at the box's edge.
                    Arrow into = null;
                    for (Arrow a : bars.getArrows()) if (a.getTarget() == tIn && Math.abs(a.getSource().getY() - tIn.getY()) < 40) into = a;
                    if (into == null) for (Arrow a : bars.getArrows()) if (a.getTarget() == tIn) into = a;
                    check(into != null, "No arrow into T_in_P1");
                    java.lang.reflect.Method edge = Arrow.class.getDeclaredMethod("getEdgePoint", ProcessElement.class, Point.class, Point.class);
                    edge.setAccessible(true);
                    Point centre = new Point(cx, tIn.getY() + tIn.getHeight() / 2);
                    Point other = new Point(centre.x - 200, centre.y);
                    Point end = (Point) edge.invoke(into, tIn, centre, other);
                    check(Math.abs(centre.x - end.x) <= ProcessElement.BAR_THICKNESS / 2 + 1,
                        "An arrow from the side stops at the box, not the bar: " + (centre.x - end.x) + " px from the centre");
                } finally {
                    ProcessElement.setBarStyle(false);
                }
            } catch (Throwable t) {
                failure[0] = t;
            }
        });
        if (failure[0] != null) {
            failure[0].printStackTrace();
            System.exit(1);
        }
        System.out.println("Transition bars check passed: boxes by default; bars dark with short captions; generators green; the model saved unchanged; arrows end at the bar");
        System.exit(0);
    }

    private static Canvas load(File process) throws Exception {
        Canvas canvas = new Canvas(); canvas.setDefinitionLocation(process); canvas.loadFromJSON(Files.readString(process.toPath()));
        return canvas;
    }

    private static BufferedImage paint(Canvas canvas) {
        canvas.setSize(1400, 1000);
        BufferedImage image = new BufferedImage(1400, 1000, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, 1400, 1000);
        canvas.paint(g);
        g.dispose();
        return image;
    }

    private static int sx(Canvas c, int x) throws Exception { return screen(c, "toScreenX", x); }
    private static int sy(Canvas c, int y) throws Exception { return screen(c, "toScreenY", y); }
    private static int screen(Canvas c, String method, int v) throws Exception {
        java.lang.reflect.Method m = Canvas.class.getDeclaredMethod(method, int.class);
        m.setAccessible(true);
        return (int) m.invoke(c, v);
    }

    private static int[] rgb(int pixel) { return new int[] { (pixel >> 16) & 255, (pixel >> 8) & 255, pixel & 255 }; }
    private static boolean dark(int pixel) { int[] c = rgb(pixel); return c[0] + c[1] + c[2] < 200; }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
