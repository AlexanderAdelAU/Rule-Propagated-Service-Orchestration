package com.editor;

import com.editor.animator.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;
import javax.swing.SwingUtilities;

/** Verify what the actual playback controls deliver to and paint on the Canvas. */
public final class DiscardedReplayControlsCheck {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath();
        Path model = root.resolve("btsn.common/ProcessDefinitionFolder/petrinet/Workflow/Dual_Sleeping_Barber.json");
        Path report = args.length > 1 ? Path.of(args[1]) :
            root.resolve("btsn.common/AnalysisFolder/PetriNet/Analysis_Dual_Sleeping_Barber.txt");
        String recorded = Files.readString(report);
        Map<String, Integer> expected = new TreeMap<>();
        Set<String> ids = new HashSet<>();
        Map<String, Integer> expectedRefusals = new TreeMap<>();
        for (String line : recorded.split("\\R")) {
            if (line.contains("EventType=BUFFER_FULL"))
                expectedRefusals.merge(field(line, "TransitionId"), 1, Integer::sum);
            if (!line.contains("EventType=FAILED")) continue;
            String id = field(line, "Token"), location = field(line, "TransitionId");
            check(location.equals("T_out_P1") || location.equals("T_out_P2"), "Wrong recorded failure location: " + location);
            if (ids.add(id)) expected.merge(location, 1, Integer::sum);
        }
        check(ids.size() == 13, "Expected 13 failures, got " + expected);
        check(expectedRefusals.equals(Map.of("T_in_P1",13,"T_in_P2",13)), "Expected 26 refusals: " + expectedRefusals);
        check(expected.size() == 2, "Expected failures at both T_out transitions");
        SwingUtilities.invokeAndWait(() -> {
            try {
                Canvas canvas = new Canvas(); canvas.setDefinitionLocation(model.toFile());
                canvas.loadFromJSON(Files.readString(model)); canvas.setSize(1400, 900);
                AnimationControlPanel panel = new AnimationControlPanel(canvas);
                panel.loadAnalysisText(recorded);
                TokenAnimator animator = panel.getAnimator();
                check(canvas.displayedDiscardedCounts().isEmpty() && canvas.displayedRefusalCounts().isEmpty(), "Initial display not empty");
                long start = animator.getStartTime(), end = animator.getEndTime();
                panel.setCurrentTime(start + (end - start) / 2);
                check(canvas.displayedDiscardedCounts().equals(expected), "Discard counts lost mid-replay: " + canvas.displayedDiscardedCounts());
                check(canvas.displayedRefusalCounts().equals(expectedRefusals), "Refusals lost mid-replay");
                checkPaint(canvas, expected, expectedRefusals);
                panel.setCurrentTime(end);
                check(canvas.displayedDiscardedCounts().equals(expected), "End display lost discards: " + canvas.displayedDiscardedCounts());
                check(canvas.displayedRefusalCounts().equals(expectedRefusals), "Refusals lost at end");
                checkPaint(canvas, expected, expectedRefusals);
                panel.resetAnimation();
                check(canvas.displayedDiscardedCounts().isEmpty() && canvas.displayedRefusalCounts().isEmpty(), "Reset left stale outcomes");
                panel.setCurrentTime(end);
                check(canvas.displayedDiscardedCounts().equals(expected), "Seeking again did not restore discards");
                check(canvas.displayedRefusalCounts().equals(expectedRefusals), "Seeking again did not restore refusals");
                // Check both editor notations, including the two-line T_in caption.
                boolean oldStyle = ProcessElement.isBarStyle();
                try {
                    ProcessElement.setBarStyle(true);
                    checkPaint(canvas, expected, expectedRefusals);
                    ProcessElement.setBarStyle(false);
                    checkPaint(canvas, expected, expectedRefusals);
                } finally { ProcessElement.setBarStyle(oldStyle); }
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        System.out.println("PASS: actual playback controls and painted persistent markers at both T_outs, exact counts " + expected + ", rewind and persistent refusal counts below captions");
        System.exit(0);
    }

    static String field(String line, String name) {
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?:^|\\s)"+name+"=([^\\s]+)").matcher(line);
        if (!m.find()) throw new AssertionError("Missing "+name+": "+line);
        return m.group(1);
    }

    static void checkPaint(Canvas canvas, Map<String,Integer> expected, Map<String,Integer> refused) throws Exception {
        BufferedImage image = new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics(); canvas.paint(graphics); graphics.dispose();
        Field ox=Canvas.class.getDeclaredField("viewOriginX"), oy=Canvas.class.getDeclaredField("viewOriginY");
        ox.setAccessible(true); oy.setAccessible(true);
        double scale=canvas.getZoomScale();
        Map<String,Integer> all = new TreeMap<>(expected);
        all.putAll(refused);
        for (String id:all.keySet()) {
            ProcessElement element=canvas.findElementByIdOrLabel(id);
            Point center=canvas.getElementCenter(element);
            int x=ox.getInt(canvas)+(int)Math.round(center.x*scale);
            Graphics2D metrics = image.createGraphics();
            int captionBottom = element.replayCaptionBottom(metrics);
            int markerY = Canvas.outcomeMarkerY(metrics, element);
            metrics.dispose();
            check(markerY - 7 > captionBottom, "Marker overlaps caption at "+id);
            int y=oy.getInt(canvas)+(int)Math.round(markerY*scale);
            boolean amber=refused.containsKey(id);
            check(colorIn(image,x-10,y-10,x+10,y+10,amber),"Missing painted crossed marker at "+id);
            check(colorIn(image,x-65,y+10,x+65,y+26,amber),"Missing painted count beneath "+id);
        }
    }
    static boolean colorIn(BufferedImage image,int x1,int y1,int x2,int y2,boolean amber) {
        for(int y=Math.max(0,y1);y<Math.min(image.getHeight(),y2);y++)
            for(int x=Math.max(0,x1);x<Math.min(image.getWidth(),x2);x++){
                Color c=new Color(image.getRGB(x,y));
                if (amber ? c.getRed()>145 && c.getRed()<220 && c.getGreen()>85 && c.getGreen()<150 && c.getBlue()<50
                    : c.getRed()>135 && c.getRed()<205 && c.getGreen()<100 && c.getBlue()<100 && c.getRed()-c.getGreen()>65) return true;
            }
        return false;
    }
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
}
