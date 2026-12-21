package com.editor;

import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import javax.swing.table.AbstractTableModel;

/** "Create Build and Run": a few run choices, a summary of the files involved, then the launcher. */
public final class BuildAndRunDialog extends JDialog {
    private final BuildAndRunGenerator.Plan plan;
    /** One row per event generator; each runs under its own rule version. */
    final List<BuildAndRunGenerator.Run> runs = new ArrayList<>();
    final GeneratorModel generators = new GeneratorModel();
    final JSpinner tokens = new JSpinner(new SpinnerNumberModel(10, 1, 10000, 1)); // one version numbers 10,000 workflows
    final JSpinner completion = new JSpinner(new SpinnerNumberModel(120, 1, 86400, 1));
    final JTextField name = new JTextField(28);
    final JComboBox<File> folder;
    final JTextArea summary = new JTextArea(11, 92);
    private final JButton create = new JButton("Create");
    /** Writes the launcher, then packages the hosts that run on other machines (enabled only when there are some). */
    private final JButton packages = new JButton("Build host packages");
    File created;

    public BuildAndRunDialog(Window owner, BuildAndRunGenerator.Plan plan) {
        super(owner, "Create Build and Run", ModalityType.APPLICATION_MODAL);
        this.plan = plan;
        BuildAndRunGenerator.Options d = plan.defaults;
        for (BuildAndRunGenerator.Run run : d.runs) runs.add(run.copy());
        tokens.setValue(d.tokens);
        completion.setValue(d.lifetimeSeconds);
        name.setText(d.launcherName);
        folder = new JComboBox<>(plan.folders.toArray(new File[0]));
        folder.setSelectedItem(d.folder);
        folder.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof File) setText(((File)value).getName());
                return this;
            }
        });

        JTable table = new JTable(generators);
        table.setRowHeight(22);
        table.getColumnModel().getColumn(0).setMaxWidth(45);
        table.getColumnModel().getColumn(3).setCellEditor(new DefaultCellEditor(new JComboBox<>(BuildAndRunGenerator.VERSIONS.toArray(new String[0]))));
        table.setPreferredScrollableViewportSize(new Dimension(620, Math.min(4, Math.max(1, runs.size())) * 22 + 4));
        table.setToolTipText("Every ticked generator fires; give each its own rule version so their tokens stay apart.");
        JScrollPane tablePane = new JScrollPane(table);
        tablePane.setBorder(BorderFactory.createTitledBorder("Event generators (each runs under its own version)"));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(4, 6, 4, 6); c.anchor = GridBagConstraints.WEST; c.fill = GridBagConstraints.HORIZONTAL;
        row(form, c, 0, "Process:", new JLabel(plan.processName));
        tokens.setToolTipText("For regular arrivals only. Selected event triggering files set their own counts; an initial marking is sent once.");
        row(form, c, 1, "Tokens per generator:", tokens);
        completion.setToolTipText("<html>How long each token may live. A token still moving after this is dropped and reported as expired.<br>"
            + "After the last token the run collects as soon as nothing moves, or once every lifetime has run out.<br>"
            + "Set it above the longest time a workflow takes under load. A closed net never finishes, so it runs for this long.</html>");
        row(form, c, 2, "Token lifetime (s):", completion);
        row(form, c, 3, "Launcher name:", name);
        row(form, c, 4, "Folder:", folder);
        java.util.List<ServiceRegistry.Node> nodes = ServiceRegistry.infrastructureNodes(plan.profile);
        row(form, c, 5, "Machines:", new JLabel(RunWindow.describeMachines(ServiceRegistry.selectedInfrastructure(), nodes)));

        summary.setEditable(false);
        summary.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane summaryPane = new JScrollPane(summary);
        summaryPane.setBorder(BorderFactory.createTitledBorder("Files and run"));

        JButton cancel = new JButton("Cancel");
        create.addActionListener(e -> create(false));
        packages.addActionListener(e -> create(true));
        packages.setToolTipText("Write the launcher, then build a self-contained package for each host on another machine: unzip it there and run launch.bat");
        cancel.addActionListener(e -> dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(packages); buttons.add(create); buttons.add(cancel);

        JPanel top = new JPanel(new BorderLayout(6, 6));
        top.add(form, BorderLayout.NORTH);
        top.add(tablePane, BorderLayout.CENTER);
        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        root.add(top, BorderLayout.NORTH);
        root.add(summaryPane, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);
        getRootPane().setDefaultButton(create);

        folder.addActionListener(e -> refresh());
        for (JSpinner spinner : new JSpinner[] {tokens, completion}) spinner.addChangeListener(e -> refresh());
        name.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { refresh(); }
        });
        refresh();
        pack();
        setLocationRelativeTo(owner);
    }

    /** Run | Event generator | Feeds | Version | Interval (ms) */
    final class GeneratorModel extends AbstractTableModel {
        private final String[] columns = {"Run", "Event generator", "Feeds", "Version", "Interval (ms)"};
        public int getRowCount() { return runs.size(); }
        public int getColumnCount() { return columns.length; }
        @Override public String getColumnName(int column) { return columns[column]; }
        @Override public Class<?> getColumnClass(int column) { return column == 0 ? Boolean.class : column == 4 ? Integer.class : String.class; }
        @Override public boolean isCellEditable(int row, int column) {
            // An initial marking is sent once, so it has no interval.
            return column == 0 || column == 3 || (column == 4 && !plan.joins.containsKey(runs.get(row).generatorId)
                && !plan.workloads.containsKey(runs.get(row).generatorId));
        }
        public Object getValueAt(int row, int column) {
            BuildAndRunGenerator.Run run = runs.get(row);
            switch (column) {
                case 0: return run.enabled;
                case 1: return run.generatorId;
                case 2: return plan.targets.get(run.generatorId) + "." + plan.operations.get(run.generatorId)
                    + (plan.joins.containsKey(run.generatorId) ? " \u2014 initial marking: " + plan.joins.get(run.generatorId) + " tokens, once"
                        : plan.workloads.containsKey(run.generatorId) ? " \u2014 " + plan.workloads.get(run.generatorId) : "");
                case 3: return run.version;
                default: return run.intervalMs;
            }
        }
        @Override public void setValueAt(Object value, int row, int column) {
            BuildAndRunGenerator.Run run = runs.get(row);
            if (column == 0) run.enabled = Boolean.TRUE.equals(value);
            else if (column == 3 && value != null) run.version = value.toString();
            else if (column == 4 && value instanceof Integer && (Integer)value > 0) run.intervalMs = (Integer)value;
            fireTableRowsUpdated(row, row);
            refresh();
        }
    }

    private static void row(JPanel form, GridBagConstraints c, int y, String label, JComponent field) {
        c.gridy = y; c.gridx = 0; c.weightx = 0; form.add(new JLabel(label), c);
        c.gridx = 1; c.weightx = 1; form.add(field, c);
    }

    BuildAndRunGenerator.Options options() {
        BuildAndRunGenerator.Options o = new BuildAndRunGenerator.Options();
        for (BuildAndRunGenerator.Run run : runs) o.runs.add(run.copy());
        o.tokens = (Integer)tokens.getValue();
        o.lifetimeSeconds = (Integer)completion.getValue();
        o.launcherName = name.getText().trim();
        o.folder = (File)folder.getSelectedItem();
        return o;
    }

    private void refresh() {
        BuildAndRunGenerator.Options o = options();
        tokens.setEnabled(o.enabled().stream().anyMatch(run -> !plan.joins.containsKey(run.generatorId) && !plan.workloads.containsKey(run.generatorId)));
        if (o.launcherName.isEmpty() || o.folder == null) { summary.setText("Enter a launcher name."); create.setEnabled(false); packages.setEnabled(false); return; }
        create.setEnabled(BuildAndRunGenerator.problems(plan, o).isEmpty());
        packages.setEnabled(create.isEnabled() && !BuildAndRunGenerator.packagedHosts(plan).isEmpty());
        summary.setText(String.join("\n", BuildAndRunGenerator.summary(plan, o)));
        summary.setCaretPosition(0);
    }

    /** Write the files; also used by checks without showing the dialog. */
    File createFiles() throws Exception {
        BuildAndRunGenerator.Options o = options();
        if (!o.launcherName.matches("[A-Za-z0-9_.-]+")) throw new IllegalArgumentException("Use letters, digits, '_', '-' or '.' in the launcher name.");
        created = BuildAndRunGenerator.write(plan, o);
        return created;
    }

    /** After the launcher: the packages for the hosts on other machines, so Run on hosts finds everything ready. */
    private void buildPackages(File launcher, List<String> files) {
        create.setEnabled(false); packages.setEnabled(false);
        summary.setText("Built " + launcher.getName() + ". Building the host packages for "
            + String.join(", ", BuildAndRunGenerator.packagedHosts(plan)) + "...\n");
        String machines = ServiceRegistry.selectedInfrastructure();
        LauncherRun run = new LauncherRun(launcher, plan.root, LauncherRun.analysisFileFor(plan.root, plan.processName), false, RunWindow.antCommand(),
            new LauncherRun.Listener() {
                public void line(String text) { SwingUtilities.invokeLater(() -> { summary.append(text + "\n"); summary.setCaretPosition(summary.getDocument().getLength()); }); }
                public void phase(LauncherRun.Phase phase, String detail) { }
                public void finished(LauncherRun.Phase outcome, File analysis, String message) { SwingUtilities.invokeLater(() -> {
                    if (outcome != LauncherRun.Phase.DONE) {
                        create.setEnabled(true); packages.setEnabled(true);
                        JOptionPane.showMessageDialog(BuildAndRunDialog.this, "The launcher was built, but not the host packages:\n" + message,
                            "Host packages", JOptionPane.ERROR_MESSAGE);
                        return;
                    }
                    File folder = LauncherRun.hostPackagesFolder(plan.root, launcher);
                    JOptionPane.showMessageDialog(BuildAndRunDialog.this,
                        "Built " + launcher.getName() + " and its host packages for " + machines + ".\n\n"
                        + message.replace("; ", "\n") + "\n\n"
                        + "Copy each ZIP to its machine, unzip it and run launch.bat.\n"
                        + "Then click Run on hosts.\n\n" + String.join("\n", files),
                        "Launcher and host packages built", JOptionPane.INFORMATION_MESSAGE);
                    if (folder.isDirectory() && Desktop.isDesktopSupported()) {
                        try { Desktop.getDesktop().open(folder); } catch (Exception ignored) { }
                    }
                    dispose();
                }); }
            }).infrastructure(machines).packagesOnly();
        run.start();
    }

    private void create(boolean withPackages) {
        BuildAndRunGenerator.Options o = options();
        File launcher = plan.launcher(o);
        if (launcher.exists() && JOptionPane.showConfirmDialog(this, launcher.getName() + " already exists. Replace it?",
                "Create Build and Run", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) return;
        try {
            createFiles();
            List<String> lines = BuildAndRunGenerator.summary(plan, o);
            if (withPackages) { buildPackages(launcher, lines); return; }
            JOptionPane.showMessageDialog(this,
                "Created " + launcher.getName() + " in " + o.folder.getName() + ".\n\n"
                + "Run it from Eclipse (right-click > Run As > Ant Build) or with:\n"
                + "    ant -f " + launcher.getName() + "\n"
                + "Default: SingleHost (all orchestration hosts on 127.0.0.1).\n"
                + "For other machines, configure their infrastructure and pass -Dinfrastructure=Name.\n"
                + "Afterwards:  ant -f " + launcher.getName() + " analyse\n\n"
                + String.join("\n", lines),
                "Build and Run created", JOptionPane.INFORMATION_MESSAGE);
            dispose();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Could not create Build and Run", JOptionPane.ERROR_MESSAGE);
        }
    }
}
