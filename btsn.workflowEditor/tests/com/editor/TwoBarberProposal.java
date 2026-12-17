package com.editor;

import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Design-only proposal, using the real Process Editor canvas. No runtime or service implementation. */
public final class TwoBarberProposal {
    public static void main(String[] args) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { design(Path.of(args[0]).toAbsolutePath()); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            System.exit(0);
        } catch (Throwable t) { t.printStackTrace(); System.exit(1); }
    }
    private static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    private static void click(Canvas c, int x, int y) {
        c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
    private static ProcessElement draw(Canvas c, ProcessElement.Type type, int x, int y, String label) {
        int n = c.getElements().size();
        c.setSelectedType(type); click(c,x,y);
        check(c.getElements().size() == n+1, "Canvas did not draw " + label);
        ProcessElement e = c.getElements().get(n);
        e.setLabel(label); return e;
    }
    private static Arrow connect(Canvas c, ProcessElement from, ProcessElement to) {
        int n = c.getArrows().size();
        Point a = c.getElementCenter(from), b = c.getElementCenter(to);
        click(c,a.x,a.y); click(c,b.x,b.y);
        check(c.getArrows().size() == n+1, "Canvas rejected " + from.getLabel() + " -> " + to.getLabel());
        return c.getArrows().get(n);
    }
    private static void role(ProcessElement e, String type, String value) {
        e.setNodeType(type); e.setNodeValue(value);
    }
    private static void note(Canvas c, int x, int y, String text, int size, boolean bold) {
        TextElement t = new TextElement(x,y,text);
        t.setFontSize(size);
        if (bold) t.setFontStyle(Font.BOLD);
        c.getTextElements().add(t);
    }
    private static void design(Path output) throws Exception {
        Files.createDirectories(output);
        Path process = output.resolve("Two_Barbers_Proposal.json");
        Canvas c = new Canvas(); c.setSize(1280, 780); c.setProcessType("PetriNet");
        c.setDefinitionLocation(process.toFile());
        ProcessElement eg = draw(c, ProcessElement.Type.EVENT_GENERATOR, 70, 330, "Customers");
        ProcessElement i1 = draw(c, ProcessElement.Type.TRANSITION, 220, 330, "T_in_P1");
        ProcessElement p1 = draw(c, ProcessElement.Type.PLACE, 350, 330, "P1");
        ProcessElement o1 = draw(c, ProcessElement.Type.TRANSITION, 490, 330, "T_out_P1");
        ProcessElement i2 = draw(c, ProcessElement.Type.TRANSITION, 690, 205, "T_in_P2");
        ProcessElement p2 = draw(c, ProcessElement.Type.PLACE, 815, 205, "P2");
        ProcessElement o2 = draw(c, ProcessElement.Type.TRANSITION, 945, 205, "T_out_P2");
        ProcessElement e2 = draw(c, ProcessElement.Type.TRANSITION, 1120, 205, "End_1");
        ProcessElement i3 = draw(c, ProcessElement.Type.TRANSITION, 690, 465, "T_in_P3");
        ProcessElement p3 = draw(c, ProcessElement.Type.PLACE, 815, 465, "P3");
        ProcessElement o3 = draw(c, ProcessElement.Type.TRANSITION, 945, 465, "T_out_P3");
        ProcessElement e3 = draw(c, ProcessElement.Type.TRANSITION, 1120, 465, "End_2");
        eg.setGeneratorRate("1000"); eg.setTokenVersion("v001");
        i1.setBuffer("3");
        role(e2,"TerminateNode","TERMINATE_NODE"); role(e3,"TerminateNode","TERMINATE_NODE");
        c.setClickConnectMode(true);
        connect(c,eg,i1); connect(c,i1,p1); connect(c,p1,o1);
        Arrow a = connect(c,o1,i2), b = connect(c,o1,i3);
        connect(c,i2,p2); connect(c,p2,o2); connect(c,o2,e2);
        connect(c,i3,p3); connect(c,p3,o3); connect(c,o3,e3);
        c.setClickConnectMode(false);
        role(o1,"GatewayNode","GATEWAY_NODE");
        a.setLabel("Barber 1 claimed"); a.setGuardCondition("DECISION_EQUAL_TO"); a.setDecisionValue("barber1");
        b.setLabel("Barber 2 claimed"); b.setGuardCondition("DECISION_EQUAL_TO"); b.setDecisionValue("barber2");
        for (ProcessElement t : new ProcessElement[]{i1,i2,i3}) check("T_in".equals(t.getTransitionType()),"Input role");
        for (ProcessElement t : new ProcessElement[]{o1,o2,o3}) check("T_out".equals(t.getTransitionType()),"Output role");
        check(c.getElements().size()==12 && c.getArrows().size()==11,"Proposal topology");
        note(c,35,30,"Two sleeping barbers | shared waiting room (design proposal)",22,true);
        note(c,35,65,"Three waiting chairs, two independent barber hosts; one route per customer.",14,false);
        note(c,35,91,"NOT EXECUTABLE: availability-aware claim and dispatch are unresolved. No service bindings or deployment.",13,true);
        note(c,180,265,"Node P1 - shared waiting room",15,true);
        note(c,180,290,"T_in buffer = 3 (intended shared limit)",12,false);
        note(c,680,140,"Node P2 - Barber 1 / Host 1",15,true);
        note(c,680,400,"Node P3 - Barber 2 / Host 2",15,true);
        note(c,180,420,"P1 service unbound: availability claim must be resolved.",12,true);
        note(c,180,445,"Gateway only routes on a returned value; it does not claim a barber.",12,false);
        note(c,35,590,"Proposed behaviour",15,true);
        note(c,35,620,"1. Admit at most three waiting customers; reject full-room arrivals and expire waiting tokens.",13,false);
        note(c,35,646,"2. Claim exactly one free barber before removing a customer from the shared waiting room.",13,false);
        note(c,35,672,"3. Do not create additional waiting rooms at P2 or P3. Return capacity when the haircut ends.",13,false);
        note(c,35,698,"4. Claim / release is a design requirement, not an existing T_in or gateway capability.",13,true);
        Files.writeString(process,c.saveToJSON());
        c.markSaved();
        Canvas loaded = new Canvas(); loaded.setDefinitionLocation(process.toFile()); loaded.loadFromJSON(Files.readString(process));
        check(loaded.getElements().size()==12 && loaded.getArrows().size()==11,"Reloaded topology");
        loaded.setSize(1280,780);
        BufferedImage img = new BufferedImage(1280,780,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=img.createGraphics(); loaded.paint(g); g.dispose();
        ImageIO.write(img,"png",output.resolve("Two_Barbers_Proposal.png").toFile());
        Files.writeString(output.resolve("validation.txt"), "DESIGN ONLY - expected unresolved bindings and dispatch requirements.\n"+String.join("\n",loaded.validatePetriNet())+"\n"+String.join("\n",loaded.serviceBlockers()));
        System.out.println("EDITOR DRAW, SAVE AND REOPEN PASSED: "+process);
    }
}
