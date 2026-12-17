package com.editor;

import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Exercise the actual editor's canvas tools, catalogue, Deploy panel and Build and Run dialog.
 * No process/deployment/profile/launcher JSON or XML fixture is used. */
public final class SleepingBarberEditorCheck {
    public static void main(String[] args) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try { design(Path.of(args[0]).toAbsolutePath(), Path.of(args[1]).toAbsolutePath(), Integer.parseInt(args[2])); }
                catch (Exception e) { throw new RuntimeException(e); }
            });
            System.exit(0);
        } catch (Throwable t) { t.printStackTrace(); System.exit(1); }
    }
    private static void check(boolean b, String why) { if (!b) throw new AssertionError(why); }
    private static Object call(Object obj, String method, Class<?>[] types, Object... args) throws Exception {
        Method m = obj.getClass().getDeclaredMethod(method, types); m.setAccessible(true); return m.invoke(obj,args);
    }
    private static void click(Canvas c, int x, int y) {
        c.dispatchEvent(new MouseEvent(c, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),0,x,y,1,false,MouseEvent.BUTTON1));
    }
    private static ProcessElement draw(Canvas c, ProcessElement.Type type, int x, String label) {
        int n=c.getElements().size();
        c.setSelectedType(type); click(c,x,180);
        check(c.getElements().size()==n+1,"Canvas did not draw "+label);
        ProcessElement e=c.getElements().get(n); e.setLabel(label); return e;
    }
    private static void connect(Canvas c, ProcessElement from, ProcessElement to) {
        int n=c.getArrows().size();
        Point a=c.getElementCenter(from), b=c.getElementCenter(to);
        click(c,a.x,a.y); click(c,b.x,b.y);
        check(c.getArrows().size()==n+1,"Canvas rejected "+from.getLabel()+" -> "+to.getLabel());
    }
    private static void design(Path root, Path output, int seconds) throws Exception {
        Path common=root.resolve("btsn.common");
        Path process=common.resolve("ProcessDefinitionFolder/petrinet/Workflow/Sleeping_Barber.json");
        Path deployment=common.resolve("ServiceDeploymentFolder/petrinet/Sleeping_Barber.json");
        Files.createDirectories(output); Files.createDirectories(process.getParent()); Files.createDirectories(deployment.getParent());
        check(!Files.exists(process)&&!Files.exists(deployment),"A hand-written process or deployment already exists");
        Canvas canvas=new Canvas(); canvas.setSize(800,420); canvas.setProcessType("PetriNet");
        canvas.setDefinitionLocation(process.toFile());
        canvas.useCatalogue(common.resolve("BusinessServiceDefinitions/petrinet/PetriNetModels.json").toFile());
        ProcessElement eg=draw(canvas,ProcessElement.Type.EVENT_GENERATOR,80,"EVENT_GENERATOR");
        ProcessElement in=draw(canvas,ProcessElement.Type.TRANSITION,210,"T_in_P1");
        ProcessElement p=draw(canvas,ProcessElement.Type.PLACE,340,"P1");
        ProcessElement out=draw(canvas,ProcessElement.Type.TRANSITION,470,"T_out_P1");
        ProcessElement end=draw(canvas,ProcessElement.Type.TRANSITION,610,"Terminate");
        in.setBuffer("3"); eg.setGeneratorRate("1000"); eg.setTokenVersion("v001");
        end.setNodeType("TerminateNode"); end.setNodeValue("TERMINATE_NODE");
        canvas.useService(p,"HaircutService","processToken");
        canvas.setClickConnectMode(true);
        connect(canvas,eg,in); connect(canvas,in,p); connect(canvas,p,out); connect(canvas,out,end);
        canvas.setClickConnectMode(false);
        check("T_in".equals(in.getTransitionType())&&"T_out".equals(out.getTransitionType()),"Canvas did not derive transition types");
        check(canvas.validateServiceContracts().isEmpty(),"Design contracts: "+canvas.validateServiceContracts());
        List<String> warnings=canvas.validatePetriNet();
        warnings.removeAll(canvas.deploymentGaps());
        check(warnings.isEmpty(),"Design validation: "+warnings);
        check(canvas.serviceBlockers().isEmpty(),"Design blockers: "+canvas.serviceBlockers());
        Files.writeString(process,canvas.saveToJSON()); canvas.markSaved();
        System.out.println("EDITOR DESIGN VALIDATED AND SAVED: "+process);

        // Same Deploy panel used by the user. Choose P1 on the canvas, then save with its normal validation and link.
        canvas.assignNode(p,"P1");
        InfrastructureDefinitionFrame panel=InfrastructureDefinitionFrame.openForProcess(null,canvas,process.toFile());
        try {
            check(((List<?>)call(panel,"validateDefinition",new Class<?>[0])).isEmpty(),"Deploy validation: "+call(panel,"validateDefinition",new Class<?>[0]));
            // Same save serialization and link operation used by the repository's DeployFlowCheck;
            // only the native filename chooser is omitted, using the explicit new file above.
            Files.writeString(deployment,(String)call(panel,"toJson",new Class<?>[0]));
            Field current=InfrastructureDefinitionFrame.class.getDeclaredField("currentFile"); current.setAccessible(true); current.set(panel,deployment.toFile());
            call(panel,"linkProcess",new Class<?>[]{File.class},deployment.toFile());
        } finally { panel.dispose(); }
        check(canvas.getServiceRegistry().isDeployed(p)&&"P1".equals(canvas.nodeFor(p)),"Deploy link/assignment missing");
        check(canvas.deploymentGaps().isEmpty()&&canvas.validatePetriNet().isEmpty(),"Deployed validation: "+canvas.validatePetriNet());
        check(canvas.serviceBlockers().isEmpty(),"Deployed blockers: "+canvas.serviceBlockers());
        Files.writeString(process,canvas.saveToJSON()); canvas.markSaved();
        System.out.println("EDITOR DEPLOY VALIDATED AND LINKED: "+deployment);

        // Reload the saved process, just as File > Open does, before creating the launcher.
        Canvas loaded=new Canvas(); loaded.setDefinitionLocation(process.toFile()); loaded.loadFromJSON(Files.readString(process));
        check(loaded.validatePetriNet().isEmpty()&&loaded.serviceBlockers().isEmpty(),"Reloaded model: "+loaded.validatePetriNet()+loaded.serviceBlockers());
        BuildAndRunGenerator.Plan plan=BuildAndRunGenerator.plan(loaded,process.toFile());
        check(plan.problems.isEmpty(),"Build plan: "+plan.problems);
        check(plan.nodes.size()==1&&plan.nodes.contains("P1")&&"P1_Place".equals(plan.targets.get("EVENT_GENERATOR")),"Wrong build plan");
        check(!plan.profileExists,"Profile already existed");
        BuildAndRunDialog dialog=new BuildAndRunDialog(null,plan);
        File launcher;
        try {
            dialog.tokens.setValue(27); dialog.completion.setValue(seconds);
            dialog.generators.setValueAt(1000,0,4);
            launcher=dialog.createFiles();
        } finally { dialog.dispose(); }
        check(launcher.isFile(),"Launcher not generated");
        loaded.setSize(800,420);
        BufferedImage img=new BufferedImage(800,420,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=img.createGraphics(); loaded.paint(g); g.dispose();
        ImageIO.write(img,"png",output.resolve("editor-process.png").toFile());
        Files.copy(process,output.resolve("Sleeping_Barber.json"));
        Files.copy(deployment,output.resolve("Sleeping_Barber-deployment.json"));
        Files.copy(launcher.toPath(),output.resolve(launcher.getName()));
        Files.copy(plan.profile.toPath(),output.resolve(plan.profile.getName()));
        Path schedule=root.resolve("btsn.common.eventgenerators/EventTriggeringFile/Sleeping_Barber_BuildAndRun.csv");
        Files.copy(schedule,output.resolve("editor-generated-schedule.csv"));
        System.out.println("EDITOR GENERATED LAUNCHER: "+launcher);
        System.out.println("EDITOR MODEL, DEPLOYMENT AND BUILD PLAN VALIDATED");
    }
}
