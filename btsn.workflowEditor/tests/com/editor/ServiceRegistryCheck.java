package com.editor;
import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import javax.swing.*;
import org.json.simple.*;
import org.json.simple.parser.JSONParser;

/** Verifies catalogue selection, real Swing controls and lossless contract round trips. */
public final class ServiceRegistryCheck {
    public static void main(String[] args) throws Exception {
        File root = new File(args[0]).getCanonicalFile(), common = new File(root, "btsn.common");
        ServiceRegistry registry = new ServiceRegistry();
        // Every catalogued operation says what it does and what it returns, so the editor can explain it.
        List<Path> catalogues = new ArrayList<>();
        try (java.util.stream.Stream<Path> walk = Files.walk(common.toPath().resolve("BusinessServiceDefinitions"))) { walk.filter(p -> p.toString().endsWith(".json")).forEach(catalogues::add); }
        int catalogued = 0;
        for (Path catalogue : catalogues) {
            JSONObject data = (JSONObject)new JSONParser().parse(new String(Files.readAllBytes(catalogue), java.nio.charset.StandardCharsets.UTF_8));
            if (!(data.get("services") instanceof JSONArray)) continue;  // e.g. the Deployment.json profile beside the catalogues
            catalogued++;
            for (Object item : (JSONArray)data.get("services")) {
                JSONObject service = (JSONObject)item;
                if ("draft".equals(service.get("status"))) continue;   // a draft is still being described in the editor
                String name = service.get("service") + "." + service.get("operation");
                for (String field : new String[] {"description", "returns"})
                    check(service.get(field) instanceof String && !((String)service.get(field)).trim().isEmpty(), catalogue.getFileName() + ": " + name + " has no " + field);
            }
        }
        check(catalogued >= 3, "Catalogues not found: " + catalogued);
        registry.loadCatalogue(common.toPath().resolve("BusinessServiceDefinitions/healthcare/Healthcare.json").toFile());
        check(registry.describe("RadiologyService").split("\n").length == 2, "A service with two operations should describe both");
        check(registry.describe("TriageService", "processTriageAssessment").contains("\nReturns: "), "Operation description lacks its result");
        // The standard services follow the domain's own in every process, marked as standard; a domain may not redefine one.
        List<String> healthcare = registry.services();
        check(healthcare.indexOf("AlwaysTrueService") > healthcare.indexOf("TriageService") && registry.isStandard("AlwaysTrueService") && !registry.isStandard("TriageService"),
            "Standard services not offered after the domain's: " + healthcare);
        check(registry.describe("AlwaysTrueService", "processToken").endsWith("Standard service, available to every process."), "Standard service not described as such");
        Path clash = Files.createTempDirectory("standard-clash-").resolve("btsn.common");
        Path standardCopy = clash.resolve(ServiceRegistry.STANDARD_CATALOGUE);
        Files.createDirectories(standardCopy.getParent()); Files.copy(common.toPath().resolve(ServiceRegistry.STANDARD_CATALOGUE), standardCopy);
        Path domain = clash.resolve("BusinessServiceDefinitions/clash/Clash.json");
        Files.createDirectories(domain.getParent());
        Files.write(domain, ("{\"services\":[{\"service\":\"AlwaysTrueService\",\"operation\":\"other\",\"inputs\":[\"x\"],\"returnAttribute\":\"y\","
            + "\"description\":\"d\",\"returns\":\"r\",\"status\":\"active\"}]}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try { new ServiceRegistry().loadCatalogue(domain.toFile()); throw new AssertionError("A domain catalogue redefined a standard service"); }
        catch (java.io.IOException expected) { check(expected.getMessage().contains("redefines the standard service AlwaysTrueService"), expected.getMessage()); }
        check(ServiceRegistry.tooltip("a < b\nc").equals("<html><div style='width:300px'>a &lt; b<br>c</div></html>"), "Tooltip not escaped and wrapped");
        registry.loadDeployment(new File(common, "ServiceDeploymentFolder/petrinet/TrafficLightModels.json"));
        check(new java.util.TreeSet<>(registry.services()).equals(new java.util.TreeSet<>(Arrays.asList("StochasticService", "AlwaysTrueService", "HaircutService"))), "Petri-net dropdown should offer the three standard Boolean services: " + registry.services());
        check(registry.instances("StochasticService", "processToken").size() == 6, "Repeated instances missing");
        check(!registry.validateEndpoint("TypoService", "processToken", "token", Arrays.asList("token"), "boolean-token").isEmpty(), "Unknown service accepted");
        check(!registry.validateEndpoint("StochasticService", "typo", "token", Arrays.asList("token"), "boolean-token").isEmpty(), "Unknown operation accepted");
        check(!registry.validateEndpoint("StochasticService", "processToken", "decision", Arrays.asList("data"), "").isEmpty(), "Boolean adapted implicitly");
        check(!registry.validateEndpoint("StochasticService", "processToken", "token", Arrays.asList("token", "token"), "boolean-token").isEmpty(), "Duplicate adapter inputs accepted");
        registry.loadDeployment(new File(common, "ServiceDeploymentFolder/financial/FinancialSystem.json"));
        check(registry.catalogueAssociationError(new File(common, "ServiceDeploymentFolder/petrinet/TrafficLightModels.json")) != null, "Wrong deployment catalogue association accepted");
        ServiceRegistry.Contract c = registry.contract("ValidationService", "processToken");
        check(registry.validateEndpoint(c.service, c.operation, c.output, c.inputs, "").isEmpty(), "Ordinary JSON service rejected");
        check(!registry.validateEndpoint(c.service, c.operation, c.output, c.inputs, "boolean-token").isEmpty(), "JSON service accepted Boolean adapter");
        Canvas canvas = new Canvas();
        String[] models = {"petrinet/Workflow/TrafficLight_Workflow", "petrinet/Workflow/P1_P2_Deterministic_Workflow", "petrinet/Workflow/P1_to_P6_Double_Join_Workflow",
            "petrinet/Workflow/Dual_Sleeping_Barber", "petrinet/Workflow/P1_Tutorial_Workflow", "petrinet/Workflow/P1_P2_Workflow", "petrinet/Workflow/P1_P2_ForkCompanion_Workflow", "petrinet/Workflow/P1_P2_P3_P4_Fork_Join_Workflow",
            // Business processes open with the catalogue reached through their own service deployment.
            "financial/Workflow/FinancialSystem_P1_P5_Workflow", "financial/Workflow/FinancialSystem_Stage3_PreScreen_Workflow", "financial/Workflow/FinancialSystem_P1_Simple",
            "healthcare/Workflow/Emergency_Department_Patient_Workflow", "healthcare/Workflow/Federated_Radiology_Workflow", "healthcare/Workflow/Triage_Workflow", "healthcare/Workflow/Triage_CanaryTest_Workflow"};
        for (String model : models) {
            File file = new File(common, "ProcessDefinitionFolder/" + model + ".json");
            canvas.setDefinitionLocation(file);
            canvas.loadFromJSON(new String(Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8));
            check(canvas.validateServiceContracts().isEmpty(), model + ": " + canvas.validateServiceContracts());
            String saved = canvas.saveToJSON();
            Canvas reloaded = new Canvas(); reloaded.setDefinitionLocation(file); reloaded.loadFromJSON(saved);
            check(reloaded.validateServiceContracts().isEmpty(), "Round trip lost contract: " + model);
            check(((JSONObject)new JSONParser().parse(saved)).get("serviceDeployment") != null, "Deployment association lost");
        }
        File traffic = new File(common, "ProcessDefinitionFolder/petrinet/Workflow/TrafficLight_Workflow.json");
        canvas.setDefinitionLocation(traffic); canvas.loadFromJSON(new String(Files.readAllBytes(traffic.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        ProcessElement place = null;
        for (ProcessElement element : canvas.getElements()) if (element.getType() == ProcessElement.Type.PLACE) { place = element; break; }
        final ProcessElement selected = place;
        selected.setService("StochasticEntryJoinService");
        check(!canvas.validateServiceContracts().isEmpty(), "Legacy service reference accepted");
        SwingUtilities.invokeAndWait(() -> {
            EditorFrame frame = new EditorFrame(canvas); frame.updateSelection(selected);
            List<JComboBox<?>> controls = combos(frame);
            check(controls.size() >= 3, "Missing service selectors");
            JComboBox service = controls.get(0);
            check(!service.isEditable(), "Service selector allows typing");
            Component renderer = service.getRenderer().getListCellRendererComponent(new JList(), service.getSelectedItem(), -1, false, false);
            check(((JLabel)renderer).getText().startsWith("Unresolved:"), "Legacy service not flagged");
            service.setSelectedItem("StochasticService");
            controls = combos(frame); controls.get(1).setSelectedItem("processToken");
            controls = combos(frame); controls.get(2).setSelectedItem("StochasticInstance8");
            check(canvas.validateServiceContracts().isEmpty(), "Dropdown repair did not apply deployment contract: " + canvas.validateServiceContracts());
            check(selected.getServiceOperations().get(0).getArgumentCount() == 2, "Join transport inputs lost");
            check("token".equals(selected.getServiceOperations().get(0).getReturnAttribute()), "Result contract not applied");
            ProcessElement transition = new ProcessElement(ProcessElement.Type.TRANSITION, 0, 0);
            transition.setLabel("T_in_custom"); transition.setTransitionType("T_in"); transition.setNodeType("ForkNode"); transition.setNodeValue("FORK_NODE");
            frame.updateSelection(transition);
            check("ForkNode".equals(transition.getNodeType()), "Inspecting transition rewrote routing");
            check(combos(frame).stream().anyMatch(combo -> contains(combo, "DecisionNode")), "Full routing type vocabulary unavailable");
        });
        selected.getServiceOperations().get(0).getArguments().get(0).setName("wrong");
        check(canvas.validateServiceContracts().isEmpty() && canvas.serviceBlockers().stream().anyMatch(b -> b.contains("Deploy again")), "Process input mismatch accepted (or it stops saving): " + canvas.serviceBlockers());
        canvas.getServiceRegistry().apply(selected, "processToken", "StochasticInstance8");
        selected.getServiceOperations().get(0).setReturnAttribute("wrong");
        check(canvas.validateServiceContracts().isEmpty() && canvas.serviceBlockers().stream().anyMatch(b -> b.contains("returns wrong but the saved deployment")), "Process result mismatch accepted (or it stops saving): " + canvas.serviceBlockers());
        canvas.getServiceRegistry().apply(selected, "processToken", "StochasticInstance8");
        SwingUtilities.invokeAndWait(() -> {
            try {
                EditorFrame frame = new EditorFrame(canvas); frame.updateSelection(selected); frame.setSize(420, 780); layout(frame);
                java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(420, 780, java.awt.image.BufferedImage.TYPE_INT_RGB);
                frame.paint(image.getGraphics());
                javax.imageio.ImageIO.write(image, "png", new File(args[1]));
            } catch (Exception ex) { throw new RuntimeException(ex); }
        });
        System.out.println("PASS: every catalogue operation described, seven workflow contract round trips, real dropdown repair, legacy/unknown references, JSON/Boolean adapter isolation, argument/result rejection and routing preservation, standard services beside each domain's");
    }
    private static boolean contains(JComboBox<?> combo, String value) { for (int i=0;i<combo.getItemCount();i++) if(value.equals(combo.getItemAt(i))) return true; return false; }
    private static List<JComboBox<?>> combos(Container parent) { List<JComboBox<?>> result = new ArrayList<>(); for(Component c:parent.getComponents()) { if(c instanceof JComboBox) result.add((JComboBox<?>)c); else if(c instanceof Container) result.addAll(combos((Container)c)); } return result; }
    private static void layout(Container parent) { parent.doLayout(); for(Component c:parent.getComponents()) if(c instanceof Container) layout((Container)c); }
    private static void check(boolean condition, String message) { if(!condition) throw new AssertionError(message); }
}
