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
public final class DualBarberEditorCheck {
    public static void main(String[] args) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    Path root = Path.of(args[0]).toAbsolutePath(), output = Path.of(args[1]).toAbsolutePath();
                    if ("published".equals(args[2])) rebuildPublished(root, output);
                    else design(root, output, args[2]);
                }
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
    private static ProcessElement draw(Canvas c, ProcessElement.Type type, int x, int y, String label) {
        int n=c.getElements().size();
        c.setSelectedType(type); click(c,x,y);
        check(c.getElements().size()==n+1,"Canvas did not draw "+label);
        ProcessElement e=c.getElements().get(n); e.setLabel(label); return e;
    }
    private static Arrow connect(Canvas c, ProcessElement from, ProcessElement to) {
        int n=c.getArrows().size();
        Point a=c.getElementCenter(from), b=c.getElementCenter(to);
        click(c,a.x,a.y); click(c,b.x,b.y);
        check(c.getArrows().size()==n+1,"Canvas rejected "+from.getLabel()+" -> "+to.getLabel());
        return c.getArrows().get(n);
    }
    private static void guard(Arrow arc, String value) {
        arc.setGuardCondition("DECISION_EQUAL_TO"); arc.setDecisionValue(value); arc.setLabel(value);
    }
    // Reproduce the user's actual Build action with the published saved model and untouched dialog defaults.
    private static void rebuildPublished(Path root, Path output) throws Exception {
        Path process = root.resolve("btsn.common/ProcessDefinitionFolder/petrinet/Workflow/Dual_Sleeping_Barber.json");
        Canvas canvas = new Canvas(); canvas.setDefinitionLocation(process.toFile()); canvas.loadFromJSON(Files.readString(process));
        check(canvas.validatePetriNet().isEmpty() && canvas.serviceBlockers().isEmpty(), "Published model invalid");
        BuildAndRunGenerator.Plan plan = BuildAndRunGenerator.plan(canvas, process.toFile());
        check(plan.problems.isEmpty(), "Published build plan: " + plan.problems);
        BuildAndRunDialog dialog = new BuildAndRunDialog(null, plan);
        File launcher;
        try {
            check(!dialog.tokens.isEnabled(), "Authored workload must control count");
            launcher = dialog.createFiles();
        } finally { dialog.dispose(); }
        check(Files.readString(launcher.toPath()).contains("name=\"eg1.tokens\" value=\"22\""), "Default desktop Build truncated authored workload");
        Files.createDirectories(output);
        Files.copy(launcher.toPath(), output.resolve(launcher.getName()), StandardCopyOption.REPLACE_EXISTING);
        System.out.println("PUBLISHED MODEL REBUILT THROUGH DEFAULT EDITOR BUILD: " + launcher);
    }
    private static void design(Path root, Path output, String mode) throws Exception {
        Path common=root.resolve("btsn.common");
        Path process=common.resolve("ProcessDefinitionFolder/petrinet/Workflow/Dual_Barber.json");
        Path deployment=common.resolve("ServiceDeploymentFolder/petrinet/Dual_Barber.json");
        Files.createDirectories(output); Files.createDirectories(process.getParent()); Files.createDirectories(deployment.getParent());
        check(!Files.exists(process)&&!Files.exists(deployment),"A hand-written process or deployment already exists");
        boolean control = "no-rule".equals(mode);
        boolean reverse = "reverse".equals(mode);
        boolean binding = "binding".equals(mode);
        boolean random = "random".equals(mode);
        Canvas canvas=new Canvas(); canvas.setSize(1120,620); canvas.setProcessType("PetriNet");
        canvas.setDefinitionLocation(process.toFile());
        canvas.useCatalogue(common.resolve("BusinessServiceDefinitions/petrinet/PetriNetModels.json").toFile());
        ProcessElement eg=draw(canvas,ProcessElement.Type.EVENT_GENERATOR,80,300,"EVENT_GENERATOR");
        ProcessElement i1=draw(canvas,ProcessElement.Type.TRANSITION,260,160,"T_in_P1");
        ProcessElement p1=draw(canvas,ProcessElement.Type.PLACE,460,160,"P1");
        ProcessElement o1=draw(canvas,ProcessElement.Type.TRANSITION,660,160,"T_out_P1");
        ProcessElement e1=draw(canvas,ProcessElement.Type.TRANSITION,900,160,"End_1");
        ProcessElement i2=draw(canvas,ProcessElement.Type.TRANSITION,260,440,"T_in_P2");
        ProcessElement p2=draw(canvas,ProcessElement.Type.PLACE,460,440,"P2");
        ProcessElement o2=draw(canvas,ProcessElement.Type.TRANSITION,660,440,"T_out_P2");
        ProcessElement e2=draw(canvas,ProcessElement.Type.TRANSITION,900,440,"End_2");
        i1.setBuffer("3"); i2.setBuffer("3");
        eg.setGeneratorRate("1000"); eg.setTokenVersion("v001");
        for (ProcessElement end : new ProcessElement[]{e1,e2}) {
            end.setNodeType("TerminateNode"); end.setNodeValue("TERMINATE_NODE");
        }
        canvas.useService(p1,"HaircutService","processToken");
        canvas.useService(p2,"HaircutService","processToken");
        canvas.setClickConnectMode(true);
        connect(canvas,eg,reverse?i2:i1);
        if (random) { eg.setRandomArrivals(true); connect(canvas,eg,i2); }
        connect(canvas,i1,p1); connect(canvas,p1,o1); Arrow done1=connect(canvas,o1,e1);
        connect(canvas,i2,p2); connect(canvas,p2,o2); Arrow done2=connect(canvas,o2,e2);
        if (!control) guard(connect(canvas,o1,i2),"BUFFER_FULL");
        guard(connect(canvas,o2,i1),"BUFFER_FULL");
        canvas.setClickConnectMode(false);
        for (ProcessElement out : new ProcessElement[]{o1,o2}) {
            out.setNodeType("GatewayNode"); out.setNodeValue("GATEWAY_NODE");
        }
        guard(done1,"true"); guard(done2,"true");
        if (binding) {
            p1.getServiceOperations().get(0).setReturnAttribute("barberOneResult");
            p2.getServiceOperations().get(0).setReturnAttribute("barberTwoResult");
            ServiceOperation alternate = p2.getServiceOperations().get(0);
            List<ServiceArgument> original = new java.util.ArrayList<>(alternate.getArguments());
            alternate.setArguments(List.of(new ServiceArgument("wrongInput", "String", "String", false)));
            check(canvas.chainMismatches().stream().anyMatch(m -> m.contains("BUFFER_FULL binding")),
                  "incompatible alternate input must block deployment");
            alternate.setArguments(original);
            check(canvas.chainMismatches().isEmpty(), "compatible original inputs must pass: " + canvas.chainMismatches());
            System.out.println("EDITOR OVERFLOW BINDING: distinct business outputs, compatible inputs; incompatible input rejected");
        }
        check("T_in".equals(i1.getTransitionType())&&"T_in".equals(i2.getTransitionType())&&"T_out".equals(o1.getTransitionType())&&"T_out".equals(o2.getTransitionType()),"Canvas did not derive transition types");
        check(canvas.getElements().size()==9 && canvas.getArrows().size()==(control?8:random?10:9),"Wrong topology");
        check(canvas.validateServiceContracts().isEmpty(),"Design contracts: "+canvas.validateServiceContracts());
        List<String> warnings=canvas.validatePetriNet();
        warnings.removeAll(canvas.deploymentGaps());
        check(warnings.isEmpty(),"Design validation: "+warnings);
        check(canvas.serviceBlockers().isEmpty(),"Design blockers: "+canvas.serviceBlockers());
        Files.writeString(process,canvas.saveToJSON()); canvas.markSaved();
        System.out.println("EDITOR DESIGN VALIDATED AND SAVED: "+process);

        // Same Deploy panel used by the user. Choose P1 on the canvas, then save with its normal validation and link.
        canvas.assignNode(p1,"P1"); canvas.assignNode(p2,"P2");
        InfrastructureDefinitionFrame panel=InfrastructureDefinitionFrame.openForProcess(null,canvas,process.toFile());
        try {
            check(((List<?>)call(panel,"validateDefinition",new Class<?>[0])).isEmpty(),"Deploy validation: "+call(panel,"validateDefinition",new Class<?>[0]));
            // Same save serialization and link operation used by the repository's DeployFlowCheck;
            // only the native filename chooser is omitted, using the explicit new file above.
            Files.writeString(deployment,(String)call(panel,"toJson",new Class<?>[0]));
            Field current=InfrastructureDefinitionFrame.class.getDeclaredField("currentFile"); current.setAccessible(true); current.set(panel,deployment.toFile());
            call(panel,"linkProcess",new Class<?>[]{File.class},deployment.toFile());
        } finally { panel.dispose(); }
        check(canvas.getServiceRegistry().isDeployed(p1)&&canvas.getServiceRegistry().isDeployed(p2)&&"P1".equals(canvas.nodeFor(p1))&&"P2".equals(canvas.nodeFor(p2)),"Deploy link/assignment missing");
        check(canvas.deploymentGaps().isEmpty()&&canvas.validatePetriNet().isEmpty(),"Deployed validation: "+canvas.validatePetriNet());
        check(canvas.serviceBlockers().isEmpty(),"Deployed blockers: "+canvas.serviceBlockers());
        Files.writeString(process,canvas.saveToJSON()); canvas.markSaved();
        System.out.println("EDITOR DEPLOY VALIDATED AND LINKED: "+deployment);

        // Reload the saved process, just as File > Open does, before creating the launcher.
        Canvas loaded=new Canvas(); loaded.setDefinitionLocation(process.toFile()); loaded.loadFromJSON(Files.readString(process));
        check(loaded.validatePetriNet().isEmpty()&&loaded.serviceBlockers().isEmpty(),"Reloaded model: "+loaded.validatePetriNet()+loaded.serviceBlockers());
        if (binding) {
            check(loaded.getPlaces().stream().anyMatch(p -> p.getServiceOperations().stream().anyMatch(o -> "barberOneResult".equals(o.getReturnAttribute())))
                && loaded.getPlaces().stream().anyMatch(p -> p.getServiceOperations().stream().anyMatch(o -> "barberTwoResult".equals(o.getReturnAttribute()))),
                "distinct output bindings must survive normal Deploy and reopen");
        }
        BuildAndRunGenerator.Plan plan=BuildAndRunGenerator.plan(loaded,process.toFile());
        check(plan.problems.isEmpty(),"Build plan: "+plan.problems);
        check(plan.nodes.size()==2&&plan.nodes.containsAll(List.of("P1","P2"))&&(reverse?"P2_Place":"P1_Place").equals(plan.targets.get("EVENT_GENERATOR")),"Wrong build plan: "+plan.nodes+" "+plan.targets);
        if (random) {
            check("P1_Place.processToken;P2_Place.processToken".equals(plan.arrivalChoices.get("EVENT_GENERATOR")), "random choices from actual model");
            check(!plan.joins.containsKey("EVENT_GENERATOR") && !plan.markings.containsKey("EVENT_GENERATOR"), "random arrivals are not marking");
        }
        check(!plan.profileExists,"Profile already existed");
        BuildAndRunDialog dialog=new BuildAndRunDialog(null,plan);
        File launcher;
        try {
            dialog.tokens.setValue(22); dialog.completion.setValue(60);
            dialog.generators.setValueAt(1000,0,4);
            launcher=dialog.createFiles();
        } finally { dialog.dispose(); }
        check(launcher.isFile(),"Launcher not generated");
        loaded.setSize(1120,620);
        BufferedImage img=new BufferedImage(1120,620,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=img.createGraphics(); loaded.paint(g); g.dispose();
        ImageIO.write(img,"png",output.resolve("editor-process.png").toFile());
        Files.copy(process,output.resolve("Dual_Barber.json"));
        Files.copy(deployment,output.resolve("Dual_Barber-deployment.json"));
        Files.copy(launcher.toPath(),output.resolve(launcher.getName()));
        Files.copy(plan.profile.toPath(),output.resolve(plan.profile.getName()));
        Path schedule=root.resolve("btsn.common.eventgenerators/EventTriggeringFile/Dual_Barber_BuildAndRun.csv");
        Files.copy(schedule,output.resolve("editor-generated-schedule.csv"));
        System.out.println("EDITOR GENERATED LAUNCHER: "+launcher);
        System.out.println("EDITOR MODEL, DEPLOYMENT AND BUILD PLAN VALIDATED");
    }
}
