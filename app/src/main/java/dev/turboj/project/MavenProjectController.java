package dev.turboj.project;

import dev.turboj.commandj.swing.*;
import dev.turboj.config.Settings;
import dev.turboj.config.SafeFiles;
import com.google.gson.Gson;
import dev.turboj.mavenj.api.MavenJ;
import dev.turboj.mavenj.api.MavenModels.*;
import dev.turboj.mavenj.core.DefaultMavenJ;
import dev.turboj.mavenj.core.MavenImportDefaults;
import dev.turboj.mavenj.workspace.*;
import dev.turboj.ui.themes.Theme;
import dev.turboj.ui.AsciiChrome;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.swing.*;
import javax.swing.tree.*;

/** Native Maven orchestration. The EDT only captures buffers and publishes immutable results. */
public final class MavenProjectController implements AutoCloseable {
    public interface Host {
        Component owner();
        Path activeFile();
        Map<Path, String> pomOverlays();
        void openFile(Path file);
        default void navigate(Path file, int offset, boolean readOnly) { throw new UnsupportedOperationException("Host does not support source navigation"); }
        void published(Workspace workspace);
        void notice(String text, boolean error);
        /** A Maven goal the user started: a header, Maven's own output verbatim, then the summary. */
        default void actionStart(String action, String subject) { notice(action + " " + subject + "\n", false); }
        default void actionOutput(String text) { notice(text, false); }
        default void actionFinish(boolean success, String detail) { notice(detail + "\n", !success); }
        void previewPom(String title, java.util.function.UnaryOperator<String> edit);
        void stateChanged();
        /** Where Open Project starts browsing: the selected workspace. */
        default Path projectsDirectory() { return Path.of(System.getProperty("user.home")); }
        /**
         * The context menu of an explorer item: a file or folder under the project, shown at {@code x, y} of
         * {@code invoker} (Shift+F10 or a right click).
         */
        default void explorerMenu(Path path, boolean directory, Component invoker, int x, int y) {}
        /** A folder without pom.xml is a plain Java project, which the host owns. */
        default void openPlainProject(Path root) { notice("Not a Maven project (no pom.xml): " + root + "\n", true); }
    }

    private final Host host;
    private volatile MavenJ engine;
    private final ScheduledExecutorService worker = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "mavenj-project"); thread.setDaemon(true); return thread;
    });
    private final AtomicLong requests = new AtomicLong();
    private final JPanel panel = new JPanel(new BorderLayout());
    private final JLabel summary = new JLabel(" No Maven project ");
    private final JTree tree = new JTree(new DefaultMutableTreeNode("No project"));
    private volatile Workspace workspace;
    private volatile ImportRequest request;
    private volatile boolean busy, closed;
    private volatile MetadataWatcher watcher;
    private ScheduledFuture<?> pending;
    private volatile MavenLifecycle.Execution execution;
    private boolean lifecycleStarting;
    private final AtomicLong lifecycleRequests = new AtomicLong();
    private volatile boolean trusted;
    private Theme theme;
    private Path mavenExecutable;
    private boolean defaultRepositoryPolicy;
    private Set<String> reportedDiagnostics = Set.of();
    private Set<Path> existingRoots = Set.of();
    private Path plainRoot;
    private List<Path> plainRoots = List.of();
    private boolean plainProject;
    private record Preferences(String userSettings, String globalSettings, String localRepository, String javaHome,
            boolean offline, Set<String> repositories, Set<String> activeProfiles, Set<String> inactiveProfiles, String mavenExecutable,
            Boolean defaultRepositoryPolicy) {}
    private record Entry(String name, Path path, boolean directory) {
        Entry(String name, Path path) { this(name, path, false); }
        @Override public String toString() { return name; }
    }

    public MavenProjectController(Host host) { this(host, null); }

    public MavenProjectController(Host host, MavenJ engine) {
        this.host = Objects.requireNonNull(host); this.engine = engine;
        panel.setPreferredSize(new Dimension(235, 400));
        panel.setMinimumSize(new Dimension(130, 100));
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(summary, BorderLayout.CENTER);
        JButton collapse = new JButton("x");
        collapse.getAccessibleContext().setAccessibleName("Collapse project explorer");
        collapse.setToolTipText("Collapse project explorer");
        collapse.addActionListener(event -> { panel.setVisible(false); host.stateChanged(); });
        footer.add(collapse, BorderLayout.EAST);
        panel.add(new JScrollPane(tree), BorderLayout.CENTER);
        panel.add(footer, BorderLayout.SOUTH);
        tree.setRootVisible(true);
        tree.setShowsRootHandles(true);
        tree.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) { if (event.getClickCount() == 2) activateTree(); }
            // macOS raises the popup on press, other systems on release; a Control-click is a right click on the Mac.
            @Override public void mousePressed(MouseEvent event) { if (event.isPopupTrigger()) popup(event); }
            @Override public void mouseReleased(MouseEvent event) { if (event.isPopupTrigger()) popup(event); }
        });
        tree.getInputMap().put(KeyStroke.getKeyStroke("shift F10"), "context-menu");
        tree.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_CONTEXT_MENU, 0), "context-menu");
        tree.getActionMap().put("context-menu", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { showContextMenu(); } });
        tree.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "open");
        tree.getActionMap().put("open", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { activateTree(); } });
        tree.addTreeWillExpandListener(new javax.swing.event.TreeWillExpandListener() {
            @Override public void treeWillExpand(javax.swing.event.TreeExpansionEvent event) {
                Object node = event.getPath().getLastPathComponent();
                if (node instanceof DefaultMutableTreeNode branch && branch.getUserObject() instanceof Entry entry
                        && branch.getChildCount() == 1 && ((DefaultMutableTreeNode) branch.getFirstChild()).getUserObject().equals("…"))
                    loadDirectory(branch, entry.path());
            }
            @Override public void treeWillCollapse(javax.swing.event.TreeExpansionEvent event) {}
        });
        panel.setVisible(false);
    }

    public JPanel panel() { return panel; }
    public Workspace workspace() { return workspace; }
    public ImportRequest importRequest() { return request; }
    /** A Maven project or a plain Java project is shown in the explorer. */
    public boolean hasProject() { return request != null || plainProject; }
    public boolean busy() { return busy; }
    public boolean lifecycleRunning() { return lifecycleStarting || execution != null && !execution.completion().isDone(); }
    public boolean trusted() { return trusted; }
    public void toggleExplorer() { panel.setVisible(!panel.isVisible()); host.stateChanged(); }

    /** Focus the existing tree; no separate keyboard dispatcher or duplicate model. */
    public void focusExplorer() {
        panel.setVisible(true);
        host.stateChanged();
        if (tree.getSelectionPath() == null && tree.getRowCount() > 0) tree.setSelectionRow(0);
        tree.requestFocusInWindow();
    }

    public boolean hasExplorerFocus() {
        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        return focus != null && SwingUtilities.isDescendingFrom(focus, panel);
    }

    public void openSelectedItem() { activateTree(); }

    /** The file or folder selected in the explorer, or null. */
    public Path selectedPath() {
        return tree.getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof Entry entry
                ? entry.path() : null;
    }

    /** The selected item's context menu, under its row: Shift+F10, the context-menu key, or the Find Action command. */
    public void showContextMenu() {
        var path = tree.getSelectionPath();
        if (path == null || !(path.getLastPathComponent() instanceof DefaultMutableTreeNode node) || !(node.getUserObject() instanceof Entry entry)) return;
        var bounds = tree.getPathBounds(path);
        if (bounds == null) return;
        tree.scrollPathToVisible(path);
        host.explorerMenu(entry.path(), entry.directory() || Files.isDirectory(entry.path()), tree, bounds.x + 12, bounds.y + bounds.height);
    }

    private void popup(MouseEvent event) {
        var path = tree.getPathForLocation(event.getX(), event.getY());
        if (path == null) return;
        tree.setSelectionPath(path);
        if (path.getLastPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof Entry entry)
            host.explorerMenu(entry.path(), entry.directory() || Files.isDirectory(entry.path()), tree, event.getX(), event.getY());
    }

    /**
     * The project's Java source folders, main and test, where folders are packages and files are compilation units.
     * Generated sources are left out: they are rewritten by the build.
     */
    public List<Path> javaRoots() {
        var model = workspace;
        if (model != null) return model.modules().stream().flatMap(module -> Stream.concat(module.sourceRoots().stream(), module.testRoots().stream()))
                .map(root -> root.toAbsolutePath().normalize()).distinct().toList();
        return plainRoots;
    }

    /** The project folder, or null. */
    public Path projectRoot() {
        var model = workspace;
        return model != null ? model.root() : plainRoot;
    }

    /**
     * Reloads every folder the tree has loaded, after files were created, renamed, moved or deleted; folders that were
     * open stay open, and {@code select} is selected once it appears.
     */
    public void refresh(Path select) {
        requireEdt();
        var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        var expanded = new HashSet<Path>();
        var loaded = new ArrayList<DefaultMutableTreeNode>();
        var nodes = root.breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            var node = (DefaultMutableTreeNode) nodes.nextElement();
            if (!(node.getUserObject() instanceof Entry entry) || !entry.directory()) continue;
            if (tree.isExpanded(new TreePath(node.getPath()))) expanded.add(entry.path());
            if (listing(node) && isTop(node)) loaded.add(node);
        }
        for (var node : loaded) {
            Path path = ((Entry) node.getUserObject()).path();
            if (Files.isDirectory(path)) loadDirectory(node, path, expanded, select);
        }
    }

    /** A folder whose listing was loaded: a directory entry whose children are files and folders, not groups. */
    private static boolean listing(DefaultMutableTreeNode node) {
        if (!(node.getUserObject() instanceof Entry entry) || !entry.directory()) return false;
        if (node.getChildCount() == 1 && "…".equals(((DefaultMutableTreeNode) node.getFirstChild()).getUserObject())) return false;
        for (int i = 0; i < node.getChildCount(); i++) {
            Object child = ((DefaultMutableTreeNode) node.getChildAt(i)).getUserObject();
            if (!(child instanceof Entry) && !(child instanceof String text && text.startsWith("Unavailable"))) return false;
        }
        return true;
    }

    /** A loaded folder whose ancestors are not reloaded too: their reload replaces it. */
    private static boolean isTop(DefaultMutableTreeNode node) {
        for (var parent = (DefaultMutableTreeNode) node.getParent(); parent != null; parent = (DefaultMutableTreeNode) parent.getParent())
            if (listing(parent)) return false;
        return true;
    }

    public void expandSelectedItem(boolean expand) {
        var path = tree.getSelectionPath();
        if (path == null) return;
        if (expand) tree.expandPath(path); else tree.collapsePath(path);
    }

    public void focusDependencies() {
        focusExplorer();
        var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
        var nodes = root.breadthFirstEnumeration();
        while (nodes.hasMoreElements()) {
            var node = (DefaultMutableTreeNode) nodes.nextElement();
            if (node.toString().equals("Dependencies")) {
                var path = new javax.swing.tree.TreePath(node.getPath());
                tree.setSelectionPath(path);
                tree.expandPath(path);
                tree.scrollPathToVisible(path);
                return;
            }
        }
    }

    public void chooseProject() {
        var chooser = new EmbeddedFileChooser();
        // Any folder is a project: with pom.xml it is Maven, otherwise plain Java. Enter opens the selected folder.
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setDialogTitle("Open Project — Enter opens the folder · → browses into it");
        Path start = host.projectsDirectory();
        if (start != null && Files.isDirectory(start)) chooser.setCurrentDirectory(start.toFile());
        if (chooser.showOpenDialog(host.owner()) != JFileChooser.APPROVE_OPTION) return;
        Path selected = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (Files.isDirectory(selected) && !Files.isRegularFile(selected.resolve("pom.xml"))) host.openPlainProject(selected);
        else open(selected);
    }

    /** Explorer view of a plain Java project; any previous Maven model is released. */
    public void showPlainProject(Path root, List<Path> sourceRoots) {
        clearProject();
        long ticket = requests.get();
        worker.execute(() -> {
            Set<Path> directories = sourceRoots.stream().filter(Files::isDirectory).collect(java.util.stream.Collectors.toSet());
            SwingUtilities.invokeLater(() -> {
                if (closed || ticket != requests.get()) return;
                existingRoots = directories;
                plainProject = true;
                plainRoot = root.toAbsolutePath().normalize();
                plainRoots = sourceRoots.stream().map(path -> path.toAbsolutePath().normalize()).toList();
                if (theme != null) panel.setBorder(new AsciiBorder("Project", AsciiChrome.editor(theme), AsciiBorder.Line.SINGLE));
                summary.setText(" Java project · TurboJ Native "); summary.setToolTipText(root.toString());
                Path properties = root.resolve(".turboj/project.properties");
                var top = new DefaultMutableTreeNode(Files.isRegularFile(properties)
                        ? new Entry(root.getFileName().toString(), properties) : new Entry(root.getFileName().toString(), root, true));
                // A conventional test root holds tests; every other configured root is a source root.
                addRoots(top, "Sources", sourceRoots.stream().filter(path -> !isTestRoot(root, path)).toList(), root);
                addRoots(top, "Tests", sourceRoots.stream().filter(path -> isTestRoot(root, path)).toList(), root);
                tree.setModel(new DefaultTreeModel(top));
                // Ready but hidden: TurboJ is keyboard first, and Focus Project Explorer reveals it on demand.
                for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
                host.stateChanged();
            });
        });
    }

    private static boolean isTestRoot(Path project, Path path) {
        if (!path.startsWith(project)) return false;
        for (Path segment : project.relativize(path)) if (segment.toString().equals("test")) return true;
        return false;
    }

    /** Switch to a plain Java project without retaining a previous Maven model. */
    public void clearProject() {
        requireEdt();
        if (lifecycleRunning()) throw new IllegalStateException("Stop the Maven goal before switching projects.");
        requests.incrementAndGet();
        if (pending != null) pending.cancel(false);
        if (watcher != null) { watcher.close(); watcher = null; }
        request = null; workspace = null; busy = false; trusted = false; plainProject = false;
        reportedDiagnostics = Set.of(); panel.setVisible(false); host.stateChanged();
    }

    public void open(Path project) {
        requireEdt();
        Path normalized = project.toAbsolutePath().normalize();
        if (workspace != null && workspace.moduleFor(normalized).isPresent()) return;
        if (request != null && (request.project().equals(normalized) || workspace != null && (workspace.root().equals(normalized) || workspace.rootPom().equals(normalized)))) return;
        trusted = false;
        reportedDiagnostics = Set.of();
        workspace = null;
        if (watcher != null) { watcher.close(); watcher = null; }
        request = MavenImportDefaults.online(normalized);
        defaultRepositoryPolicy = true;
        mavenExecutable = null;
        long opening = requests.incrementAndGet(); busy = true; summary.setText(" Loading Maven configuration… "); host.stateChanged();
        worker.execute(() -> {
            Preferences preferences = readPreferences(normalized);
            SwingUtilities.invokeLater(() -> {
                if (closed || requests.get() != opening) return;
                if (preferences != null) {
                    defaultRepositoryPolicy = Boolean.TRUE.equals(preferences.defaultRepositoryPolicy());
                    request = new ImportRequest(normalized, preferencePath(preferences.userSettings()), preferencePath(preferences.globalSettings()), preferencePath(preferences.localRepository()),
                            nonnull(preferences.activeProfiles()), nonnull(preferences.inactiveProfiles()), Map.of(), preferences.offline(), nonnull(preferences.repositories()), false,
                            preferencePath(preferences.javaHome()), Map.of());
                    mavenExecutable = preferencePath(preferences.mavenExecutable());
                }
                reload(false);
            });
        });
    }

    public void reload(boolean refreshDependencies) {
        requireEdt();
        if (request == null || closed) return;
        ImportRequest base = request;
        ImportRequest capture = new ImportRequest(base.project(), base.userSettings(), base.globalSettings(), base.localRepository(),
                base.activeProfiles(), base.inactiveProfiles(), base.userProperties(), base.offline(), base.allowedRepositoryUrls(),
                refreshDependencies, base.javaHome(), host.pomOverlays());
        boolean useUserRepositories = defaultRepositoryPolicy;
        long ticket = requests.incrementAndGet();
        busy = true;
        summary.setText(" Synchronizing… " ); host.stateChanged();
        worker.execute(() -> {
            try {
                ImportRequest effectiveRequest = useUserRepositories ? MavenImportDefaults.withUserRepositories(capture) : capture;
                Workspace imported = engine().open(effectiveRequest, () -> closed || ticket != requests.get());
                var selected = Toolchains.select(imported, Path.of(System.getProperty("user.home"), ".m2", "toolchains.xml"));
                Workspace value = selected.workspace();
                Workspace publication = value;
                Set<Path> directories = publication.modules().stream().flatMap(module -> Stream.of(module.sourceRoots(), module.testRoots(), module.generatedSourceRoots(), module.generatedTestRoots(),
                        module.resources().stream().map(ResourceRoot::directory).toList(), module.testResources().stream().map(ResourceRoot::directory).toList()).flatMap(Collection::stream))
                        .filter(Files::isDirectory).collect(java.util.stream.Collectors.toUnmodifiableSet());
                SwingUtilities.invokeLater(() -> {
                    if (closed || requests.get() != ticket) return;
                    if (useUserRepositories) request = new ImportRequest(base.project(), base.userSettings(), base.globalSettings(), base.localRepository(),
                            base.activeProfiles(), base.inactiveProfiles(), base.userProperties(), base.offline(), effectiveRequest.allowedRepositoryUrls(),
                            false, base.javaHome(), Map.of());
                    workspace = publication; busy = false; existingRoots = directories;
                    buildTree(publication);
                    host.published(publication);
                    host.notice(statusText(publication) + "\n", false);
                    var diagnostics = new LinkedHashSet<String>();
                    for (Diagnostic diagnostic : diagnostics(publication).toList()) {
                        String key = diagnostic.code() + ": " + diagnostic.message();
                        if (diagnostics.add(key) && !reportedDiagnostics.contains(key)) host.notice(key + "\n", diagnostic.severity() == Severity.ERROR);
                    }
                    reportedDiagnostics = Set.copyOf(diagnostics);
                    if (!publication.resolved()) host.notice(publication.offline()
                            ? "Dependencies are incomplete while Maven is offline. Check Offline in Project → Maven Settings and any offline option in settings.xml or .mvn/maven.config, then Refresh Dependencies.\n"
                            : "Dependencies are incomplete. Check the messages above and Project → Maven Settings (repositories, mirrors and credentials), then Refresh Dependencies.\n", true);
                    host.stateChanged();
                    worker.execute(() -> updateWatcher(publication, ticket));
                });
            } catch (CancellationException ignored) {
            } catch (Exception failure) {
                SwingUtilities.invokeLater(() -> {
                    if (closed || ticket != requests.get()) return;
                    busy = false; summary.setText(" Import failed — see messages ");
                    host.notice("Maven import: " + message(failure) + "\n", true); host.stateChanged();
                });
            }
        });
    }

    private synchronized void updateWatcher(Workspace value, long ticket) {
        if (closed || ticket != requests.get()) return;
        try {
            if (watcher == null) watcher = new MetadataWatcher(value.observedFiles(), Duration.ofMillis(450), () -> SwingUtilities.invokeLater(() -> reload(false)));
            else watcher.update(value.observedFiles());
            if (closed) watcher.close();
        } catch (Exception failure) { host.notice("Maven file watch: " + message(failure) + "\n", true); }
    }

    /** Called only for configuration buffers. Ordinary Java edits never resolve dependencies. */
    public void configurationChanged(Path file) {
        if (request == null || file == null || !file.getFileName().toString().equals("pom.xml")) return;
        if (pending != null) pending.cancel(false);
        pending = worker.schedule(() -> SwingUtilities.invokeLater(() -> reload(false)), 550, TimeUnit.MILLISECONDS);
    }

    public static String statusText(Workspace value) {
        String java = value.modules().stream().filter(module -> !module.packaging().equals("pom")).map(module -> module.mainJava().languageLevel())
                .filter(level -> !level.isBlank()).distinct().sorted().reduce((a,b) -> a + "/" + b).orElse("unspecified");
        return "MAVEN PROJECT — " + value.root().getFileName() + " | Modules " + value.modules().size() + " | Java " + java
                + " | Dependencies " + (value.resolved() ? "Resolved" : "Incomplete") + " | TurboJ Native"
                + (value.modules().stream().anyMatch(module -> module.fastPath() != FastPath.SUPPORTED) ? " (Maven verification required)" : "")
                + (value.offline() ? " | Offline" : "");
    }

    private static Stream<Diagnostic> diagnostics(Workspace value) {
        return Stream.concat(value.diagnostics().stream(), value.modules().stream().flatMap(module -> module.diagnostics().stream())).distinct();
    }

    private void buildTree(Workspace value) {
        if (theme != null) panel.setBorder(new AsciiBorder("Project", AsciiChrome.editor(theme), AsciiBorder.Line.SINGLE));
        summary.setText(" " + value.modules().size() + " modules · " + (value.resolved() ? "Dependencies resolved" : "Dependencies incomplete") + " ");
        summary.setToolTipText(statusText(value));
        var root = new DefaultMutableTreeNode(new Entry(value.root().getFileName().toString(), value.rootPom()));
        for (var module : value.modules()) {
            if (module.pom().equals(value.rootPom()) && module.packaging().equals("pom")) continue;
            var branch = new DefaultMutableTreeNode(new Entry(module.coordinates().artifactId() + " · Java " + module.mainJava().languageLevel(), module.pom()));
            root.add(branch);
            if (!module.packaging().equals("pom")) {
                addRoots(branch, "Sources", module.sourceRoots(), module.directory()); addRoots(branch, "Tests", module.testRoots(), module.directory());
                addRoots(branch, "Generated sources", module.generatedSourceRoots(), module.directory()); addRoots(branch, "Generated tests", module.generatedTestRoots(), module.directory());
                addRoots(branch, "Resources", module.resources().stream().map(ResourceRoot::directory).toList(), module.directory());
                addRoots(branch, "Test resources", module.testResources().stream().map(ResourceRoot::directory).toList(), module.directory());
            }
            var dependencies = new DefaultMutableTreeNode("Dependencies"); branch.add(dependencies);
            for (Dependency dependency : module.dependencies()) dependencies.add(new DefaultMutableTreeNode(dependency.coordinates().gav() + " [" + dependency.scope() + "]"));
        }
        tree.setModel(new DefaultTreeModel(root));
        tree.expandRow(0);
        if (root.getChildCount() <= 5) for (int index = 0; index < root.getChildCount(); index++)
            tree.expandPath(new TreePath(((DefaultMutableTreeNode) root.getChildAt(index)).getPath()));
    }

    private void addRoots(DefaultMutableTreeNode parent, String label, List<Path> paths, Path module) {
        if (paths.isEmpty()) return;
        var group = new DefaultMutableTreeNode(label); parent.add(group);
        for (Path path : paths) {
            boolean exists = existingRoots.contains(path);
            String display = path.startsWith(module) ? module.relativize(path).toString() : path.toString();
            var root = new DefaultMutableTreeNode(new Entry(display + (exists ? "" : " (not created)"), path, true));
            if (exists) root.add(new DefaultMutableTreeNode("…")); group.add(root);
        }
    }

    private void loadDirectory(DefaultMutableTreeNode node, Path path) { loadDirectory(node, path, Set.of(), null); }

    private void loadDirectory(DefaultMutableTreeNode node, Path path, Set<Path> expanded, Path select) {
        long ticket = requests.get();
        worker.execute(() -> {
            var children = new ArrayList<DefaultMutableTreeNode>();
            try (var files = Files.list(path)) {
                for (Path child : files.sorted(Comparator.comparing((Path entry) -> !Files.isDirectory(entry)).thenComparing(entry -> entry.getFileName().toString())).limit(10000).toList()) {
                    boolean directory = Files.isDirectory(child);
                    var entry = new DefaultMutableTreeNode(new Entry(child.getFileName().toString(), child, directory));
                    if (directory && !Files.isSymbolicLink(child)) entry.add(new DefaultMutableTreeNode("…"));
                    children.add(entry);
                }
            } catch (Exception failure) { children.add(new DefaultMutableTreeNode("Unavailable: " + message(failure))); }
            SwingUtilities.invokeLater(() -> {
                if (closed || ticket != requests.get()) return;
                node.removeAllChildren(); children.forEach(node::add);
                ((DefaultTreeModel) tree.getModel()).nodeStructureChanged(node);
                if (expanded.contains(path)) tree.expandPath(new TreePath(node.getPath()));
                for (var child : children) {
                    if (!(child.getUserObject() instanceof Entry entry)) continue;
                    var childPath = new TreePath(child.getPath());
                    if (entry.path().equals(select)) { tree.setSelectionPath(childPath); tree.scrollPathToVisible(childPath); }
                    // Reopening a folder loads it, and it reopens its own open folders in turn.
                    if (entry.directory() && expanded.contains(entry.path())) {
                        child.removeAllChildren();
                        loadDirectory(child, entry.path(), expanded, select);
                    } else if (entry.directory() && select != null && select.startsWith(entry.path()) && !select.equals(entry.path())) {
                        child.removeAllChildren();
                        loadDirectory(child, entry.path(), expanded, select);
                    }
                }
            });
        });
    }

    private void activateTree() {
        var selected = tree.getLastSelectedPathComponent();
        if (!(selected instanceof DefaultMutableTreeNode node) || !(node.getUserObject() instanceof Entry entry)) return;
        // Only concrete files are opened; roots are expanded asynchronously through the tree.
        if (!entry.directory()) host.openFile(entry.path());
        else if (node.getChildCount() > 0) tree.expandPath(new TreePath(node.getPath()));
    }

    public void showStructure() {
        Workspace value = workspace; if (value == null) return;
        StringBuilder text = new StringBuilder(statusText(value)).append("\n\n");
        for (var module : value.modules()) text.append(module.id()).append(" [").append(module.packaging()).append("]\n")
                .append("  POM: ").append(module.pom()).append("\n  Java: ").append(module.mainJava().languageLevel()).append("\n  JDK: ").append(module.mainJava().javaHome())
                .append("\n  Encoding: ").append(module.mainJava().encoding()).append("\n  Main roots: ").append(module.sourceRoots())
                .append("\n  Test roots: ").append(module.testRoots()).append("\n  Fast path: ").append(module.fastPath()).append("\n  Profiles: ").append(module.activeProfiles()).append("\n\n");
        text.append("Build order: ").append(value.buildOrder()).append("\n\n");
        diagnostics(value).forEach(diagnostic -> text.append(diagnostic.severity()).append(" ").append(diagnostic.code()).append(": ").append(diagnostic.message()).append('\n'));
        showText("Maven Project Structure", text.toString());
    }

    public void showDependencies() {
        Workspace value = workspace; if (value == null) return;
        StringBuilder text = new StringBuilder("Local repository: ").append(value.localRepository()).append("\n\n");
        for (var module : value.modules()) {
            text.append(module.id()).append('\n');
            for (Dependency dependency : module.dependencies()) text.append("  ").append(dependency.coordinates().key()).append(" [").append(dependency.scope()).append("]")
                    .append(dependency.optional() ? " optional" : "").append("\n    ").append(dependency.reactorModule().isBlank() ? dependency.file() : "Reactor: " + dependency.reactorModule())
                    .append("\n    Children: ").append(dependency.children()).append('\n');
            for (ClasspathScope scope : ClasspathScope.values()) text.append("  ").append(scope).append(": ").append(module.classpaths().forScope(scope)).append("\n  Module path: ").append(module.classpaths().modulesForScope(scope)).append('\n');
            text.append('\n');
        }
        showText("Maven Dependencies", text.toString());
    }

    public void showProfiles() {
        if (request == null) return;
        String value = EmbeddedOptionPane.showInputDialog(host.owner(), "Active profiles (comma separated; prefix ! to deactivate):", String.join(",", request.activeProfiles()));
        if (value == null) return;
        Set<String> active = new LinkedHashSet<>(), inactive = new LinkedHashSet<>();
        for (String part : value.split("[,\\s]+")) if (!part.isBlank()) { if (part.startsWith("!")) inactive.add(part.substring(1)); else active.add(part); }
        request = new ImportRequest(request.project(), request.userSettings(), request.globalSettings(), request.localRepository(), active, inactive,
                request.userProperties(), request.offline(), request.allowedRepositoryUrls(), false, request.javaHome(), Map.of());
        savePreferences();
        reload(false);
    }

    public void showSettings() {
        if (request == null) return;
        var form = new JPanel(new GridLayout(0, 2, 8, 8));
        JTextField user = field(form, "User settings.xml", request.userSettings());
        JTextField global = field(form, "Global settings.xml", request.globalSettings());
        JTextField local = field(form, "Local repository", request.localRepository());
        JTextField home = field(form, "Project JDK home (optional)", request.javaHome());
        JTextField executable = field(form, "Maven executable (wrapper takes precedence)", mavenExecutable);
        JCheckBox offline = new JCheckBox("Offline", request.offline()); form.add(offline); form.add(new JLabel("Uses Maven's local repository"));
        JTextField repositories = field(form, "Allowed repository URLs (comma separated)", String.join(",", request.allowedRepositoryUrls()));
        form.add(new JLabel("Repository permission does not trust project code.")); form.add(new JLabel("No credentials are stored here."));
        if (EmbeddedOptionPane.showConfirmDialog(host.owner(), form, "Maven Settings", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        try {
            request = new ImportRequest(request.project(), path(user), path(global), path(local), request.activeProfiles(), request.inactiveProfiles(), request.userProperties(),
                    offline.isSelected(), repositoryPermissions(repositories.getText()), false, path(home), Map.of());
            defaultRepositoryPolicy = false;
            mavenExecutable = path(executable); savePreferences();
            reload(false);
        } catch (RuntimeException error) { host.notice("Maven settings: " + message(error) + "\n", true); }
    }

    public boolean requireTrust() {
        if (trusted) return true;
        if (request == null) return false;
        int choice = EmbeddedOptionPane.showConfirmDialog(host.owner(), "Trust this project for this session?\n" + request.project()
                + "\n\nRunning Java, tests, Maven plugins, wrappers or annotation processors executes project-controlled code.\nPassive import and dependency inspection do not need this permission.",
                "Project Trust", JOptionPane.OK_CANCEL_OPTION);
        trusted = choice == JOptionPane.OK_OPTION;
        host.stateChanged(); return trusted;
    }

    public void runLifecycle(String goal) {
        runLifecycle(goal, null, true);
    }

    /** Called by the explicit JX development action after saving authored files.
     * The selected coordinator is inside this trusted project; Maven retains
     * ownership of startup, output and cancellation. */
    public void runJxDevelopment(Path module) {
        runLifecycle("dev.jx:jx-maven-plugin:0.1.0-SNAPSHOT:dev", module, false);
    }

    private void runLifecycle(String goal, Path selectedModule, boolean confirmCommand) {
        if (request == null || lifecycleRunning()) return;
        String actual = goal;
        if (actual == null) actual = EmbeddedOptionPane.showInputDialog(host.owner(), "Maven goals (space separated):", "verify");
        if (actual == null || actual.isBlank() || !requireTrust()) return;
        List<String> goals = List.of(actual.trim().split("\\s+"));
        Workspace value = workspace;
        Path root = value == null ? (request.project().getFileName().toString().equals("pom.xml") ? request.project().getParent() : request.project()) : value.root();
        Path javaHome = request.javaHome();
        if (javaHome == null && value != null) javaHome = value.modules().stream().map(module -> module.mainJava().javaHome()).filter(Objects::nonNull).findFirst().orElse(null);
        var lifecycle = new MavenLifecycle.Request(selectedModule == null ? root : selectedModule, goals, List.copyOf(request.activeProfiles()), javaHome, mavenExecutable, true, request.offline(),
                confirmCommand ? Duration.ofMinutes(30) : Duration.ofHours(24), request.userProperties(),
                request.userSettings(), request.globalSettings(), request.localRepository(), List.copyOf(request.inactiveProfiles()));
        long lifecycleRequest = lifecycleRequests.incrementAndGet();
        lifecycleStarting = true; host.stateChanged();
        worker.execute(() -> {
            try {
                if (selectedModule != null && !selectedModule.toRealPath().startsWith(root.toRealPath()))
                    throw new java.io.IOException("JX development must run within the trusted Maven project");
                var description = MavenLifecycle.inspect(lifecycle);
                SwingUtilities.invokeLater(() -> {
                    if (closed || lifecycleRequest != lifecycleRequests.get()) return;
                    String details = "Command: " + String.join(" ", description.command()) + "\nDirectory: " + description.workingDirectory()
                            + "\nMaven: " + description.distribution() + "\nJDK: " + description.javaHome() + "\nProfiles: " + description.profiles();
                    for (Diagnostic diagnostic : description.diagnostics()) host.notice(diagnostic.code() + ": " + diagnostic.message() + "\n", diagnostic.severity() == Severity.ERROR);
                    if (confirmCommand && EmbeddedOptionPane.showConfirmDialog(host.owner(), details, "Run Maven Build", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
                        lifecycleStarting = false; host.stateChanged(); return;
                    }
                    host.actionStart("Maven", String.join(" ", description.command()));
                    host.actionOutput(details.replaceFirst("^Command: [^\n]*\n", "") + "\n");
                    worker.execute(() -> {
                        try {
                            if (closed || lifecycleRequest != lifecycleRequests.get()) return;
                            var running = MavenLifecycle.start(lifecycle, host::actionOutput);
                            execution = running;
                            if (closed || lifecycleRequest != lifecycleRequests.get()) {
                                running.cancel(); if (execution == running) execution = null; return;
                            }
                            SwingUtilities.invokeLater(() -> {
                                if (closed || lifecycleRequest != lifecycleRequests.get()) { running.cancel(); return; }
                                lifecycleStarting = false; host.stateChanged();
                            });
                            running.completion().whenComplete((result, failure) -> SwingUtilities.invokeLater(() -> {
                                if (closed || lifecycleRequest != lifecycleRequests.get()) return;
                                host.actionFinish(failure == null && result.success(), failure == null ? "exit " + result.exitCode()
                                        + (result.cancelled() ? " · cancelled" : "") + (result.timedOut() ? " · timed out" : "") : message(failure));
                                if (execution == running) execution = null;
                                host.stateChanged(); reload(false);
                            }));
                        } catch (Exception error) { SwingUtilities.invokeLater(() -> {
                            if (closed || lifecycleRequest != lifecycleRequests.get()) return;
                            lifecycleStarting = false; host.stateChanged(); host.actionFinish(false, message(error));
                        }); }
                    });
                });
            } catch (Exception error) { SwingUtilities.invokeLater(() -> {
                if (closed || lifecycleRequest != lifecycleRequests.get()) return;
                lifecycleStarting = false; host.stateChanged(); host.notice("Maven command: " + message(error) + "\n", true);
            }); }
        });
    }

    public void cancelLifecycle() {
        // A running execution owns its completion and console footer. Invalidate
        // only a pending launch, so Stop cannot start it later from the EDT queue.
        var running = execution;
        if (running != null) running.cancel();
        else {
            lifecycleRequests.incrementAndGet();
            if (lifecycleStarting && !closed) host.actionFinish(false, "cancelled before launch");
        }
        lifecycleStarting = false;
        if (!closed) host.stateChanged();
    }

    public void showEffectivePom() {
        Workspace value = workspace; if (value == null) return;
        var module = value.moduleFor(host.activeFile() == null ? value.rootPom() : host.activeFile()).orElse(value.modules().getFirst());
        showText("Effective POM — " + module.coordinates().artifactId(), module.effectivePom());
    }

    public void openParentPom() {
        Workspace value = workspace; if (value == null) return;
        var module = value.moduleFor(host.activeFile() == null ? value.rootPom() : host.activeFile()).orElse(value.modules().getFirst());
        var parent = value.module(module.parentId());
        if (parent.isPresent()) { host.navigate(parent.get().pom(), 0, false); return; }
        worker.execute(() -> {
            Path found = externalPom(value, module.parentId());
            SwingUtilities.invokeLater(() -> {
                if (closed || workspace != value) return;
                if (found != null) host.navigate(found, 0, true);
                else host.notice(module.parentId().isBlank() ? "This POM has no parent.\n" : "Parent POM is not in the resolved local repository: " + module.parentId() + "\n", false);
            });
        });
    }

    private static Path externalPom(Workspace workspace, String gav) {
        String[] parts = gav.split(":", -1); if (parts.length != 3 || workspace.localRepository() == null) return null;
        Path directory = workspace.localRepository().resolve(parts[0].replace('.', '/')).resolve(parts[1]).resolve(parts[2]).normalize();
        if (!directory.startsWith(workspace.localRepository())) return null;
        Path direct = directory.resolve(parts[1] + "-" + parts[2] + ".pom");
        if (Files.isRegularFile(direct)) return direct;
        return workspace.observedFiles().stream().filter(path -> path.getParent().equals(directory) && path.getFileName().toString().endsWith(".pom") && Files.isRegularFile(path)).sorted().findFirst().orElse(null);
    }

    /** Resolves POM navigation using validated XML ranges and the effective Maven model. */
    public void navigatePom(Path pom, String xml, int offset) {
        Workspace value = workspace; if (value == null) return;
        try {
            var elements = PomEdits.elements(xml);
            int propertyStart = xml.lastIndexOf("${", Math.min(offset, xml.length()));
            int propertyEnd = propertyStart < 0 ? -1 : xml.indexOf('}', propertyStart);
            if (propertyStart >= 0 && propertyEnd >= offset) {
                String name = xml.substring(propertyStart + 2, propertyEnd);
                var declaration = elements.stream().filter(element -> element.path().size() >= 2 && element.path().get(element.path().size() - 2).equals("properties")
                        && element.path().getLast().equals(name)).findFirst();
                if (declaration.isPresent()) { navigate(value, pom, declaration.get().contentStart(), false); return; }
                var module = value.moduleFor(pom);
                if (module.isPresent()) {
                    var parent = value.module(module.get().parentId());
                    Path parentPom = parent.map(dev.turboj.mavenj.api.MavenModels.Module::pom).orElseGet(() -> externalPom(value, module.get().parentId()));
                    if (parentPom != null) {
                        String parentXml = SafeFiles.readXmlSnapshot(parentPom).text();
                        var inherited = PomEdits.elements(parentXml).stream().filter(element -> element.path().size() >= 2 && element.path().get(element.path().size() - 2).equals("properties")
                                && element.path().getLast().equals(name)).findFirst();
                        if (inherited.isPresent()) { navigate(value, parentPom, inherited.get().contentStart(), parent.isEmpty()); return; }
                    }
                }
                host.notice("Property ${" + name + "} is inherited, supplied by settings/profiles, or has no writable source declaration in this POM.\n", false); return;
            }
            var selected = elements.stream().filter(element -> element.start() <= offset && element.end() >= offset)
                    .min(Comparator.comparingInt(element -> element.end() - element.start()));
            if (selected.isPresent() && selected.get().path().getLast().equals("module")) {
                String configured = selected.get().text();
                Path target = pom.getParent().resolve(configured).normalize();
                if (!target.getFileName().toString().equals("pom.xml")) target = target.resolve("pom.xml");
                Path modulePom = target;
                if (value.modules().stream().anyMatch(module -> module.pom().equals(modulePom))) { navigate(value, modulePom, 0, false); return; }
                host.notice("Module has not resolved: " + target + "\n", true); return;
            }
            var dependency = elements.stream().filter(element -> element.path().getLast().equals("dependency") && element.start() <= offset && element.end() >= offset).findFirst();
            if (dependency.isPresent()) {
                var fields = new HashMap<String, String>();
                elements.stream().filter(element -> element.start() > dependency.get().start() && element.end() < dependency.get().end() && element.path().size() == dependency.get().path().size() + 1)
                        .forEach(element -> fields.put(element.path().getLast(), element.text()));
                var module = value.moduleFor(pom);
                if (module.isPresent()) {
                    String group = interpolate(fields.getOrDefault("groupId", ""), module.get().properties());
                    String artifact = interpolate(fields.getOrDefault("artifactId", ""), module.get().properties());
                    var resolved = module.get().dependencies().stream().filter(candidate -> candidate.coordinates().groupId().equals(group) && candidate.coordinates().artifactId().equals(artifact)).findFirst();
                    if (resolved.isPresent()) {
                        var reactor = value.module(resolved.get().reactorModule());
                        Path target = reactor.map(dev.turboj.mavenj.api.MavenModels.Module::pom).orElseGet(() -> externalPom(value, resolved.get().coordinates().gav()));
                        if (target != null) { navigate(value, target, 0, reactor.isEmpty()); return; }
                    }
                }
                host.notice("Dependency has no resolved POM attachment in the current model.\n", false); return;
            }
            if (selected.isPresent() && selected.get().path().contains("parent")) { SwingUtilities.invokeLater(this::openParentPom); return; }
            host.notice("Place the caret in a property reference, module path, parent or dependency declaration.\n", false);
        } catch (Exception failure) { host.notice("POM navigation: " + message(failure) + "\n", true); }
    }

    private void navigate(Workspace expected, Path file, int offset, boolean readOnly) {
        SwingUtilities.invokeLater(() -> { if (!closed && workspace == expected) host.navigate(file, offset, readOnly); });
    }
    private static String interpolate(String source, Map<String, String> properties) {
        String result = source;
        for (var property : properties.entrySet()) result = result.replace("${" + property.getKey() + "}", property.getValue());
        return result;
    }

    public void downloadAttachment(String classifier) {
        Workspace value = workspace; if (value == null) return;
        var module = value.moduleFor(host.activeFile() == null ? value.rootPom() : host.activeFile()).orElse(value.modules().getFirst());
        List<Dependency> candidates = module.dependencies().stream().filter(dependency -> dependency.reactorModule().isBlank()).toList();
        if (candidates.isEmpty()) { host.notice("No external dependencies in this module.\n", false); return; }
        Object choice = EmbeddedOptionPane.showInputDialog(host.owner(), "Dependency " + classifier + " attachment:", "Dependency Attachment", JOptionPane.PLAIN_MESSAGE,
                null, candidates.stream().map(dependency -> dependency.coordinates().key()).toArray(), candidates.getFirst().coordinates().key());
        if (choice == null) return;
        Dependency dependency = candidates.stream().filter(candidate -> candidate.coordinates().key().equals(choice.toString())).findFirst().orElseThrow();
        ImportRequest options = request; long ticket = requests.get();
        worker.execute(() -> {
            try {
                Attachment result = engine().attachment(options, module.id(), dependency.coordinates(), classifier, () -> closed || ticket != requests.get());
                SwingUtilities.invokeLater(() -> {
                    if (closed || ticket != requests.get()) return;
                    if (result.file() != null) host.notice("Attached " + result.file() + "\n", false);
                    result.diagnostics().forEach(diagnostic -> host.notice(diagnostic.message() + "\n", diagnostic.severity() == Severity.ERROR));
                    reload(false);
                });
            } catch (Exception error) { host.notice("Dependency attachment: " + message(error) + "\n", true); }
        });
    }

    public void editPom(String operation) {
        if (workspace == null) return;
        if (host.activeFile() == null || !host.activeFile().getFileName().toString().equals("pom.xml")) {
            host.openFile(workspace.rootPom());
            host.notice("POM opened. Invoke " + operation + " again to edit its current buffer.\n", false); return;
        }
        if (operation.equals("Add Module")) {
            String module = EmbeddedOptionPane.showInputDialog(host.owner(), "Module path relative to this POM:");
            if (module != null && !module.isBlank()) host.previewPom(operation, xml -> PomEdits.addModule(xml, module).result());
            return;
        }
        var form = new JPanel(new GridLayout(0, 2, 8, 8));
        JTextField group = field(form, "Group ID", ""); JTextField artifact = field(form, "Artifact ID", "");
        JTextField version = operation.equals("Remove Dependency") ? null : field(form, "Version (property references preserved)", "");
        JTextField scope = operation.equals("Add Dependency") ? field(form, "Scope", "compile") : null;
        if (EmbeddedOptionPane.showConfirmDialog(host.owner(), form, operation, JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        host.previewPom(operation, xml -> switch (operation) {
            case "Add Dependency" -> PomEdits.addDependency(xml, group.getText().trim(), artifact.getText().trim(), version.getText().trim(), scope.getText().trim()).result();
            case "Update Dependency Version" -> PomEdits.updateDependencyVersion(xml, group.getText().trim(), artifact.getText().trim(), version.getText().trim()).result();
            case "Remove Dependency" -> PomEdits.removeDependency(xml, group.getText().trim(), artifact.getText().trim()).result();
            default -> throw new IllegalArgumentException("Unknown POM action: " + operation);
        });
    }

    public void findFile(boolean modulesOnly) {
        Workspace value = workspace; if (value == null) return;
        String query = EmbeddedOptionPane.showInputDialog(host.owner(), modulesOnly ? "Find module:" : "Find project file:");
        if (query == null) return;
        String match = query.toLowerCase(Locale.ROOT);
        worker.execute(() -> {
            List<Path> results;
            try {
                if (modulesOnly) results = value.modules().stream().filter(module -> module.id().toLowerCase(Locale.ROOT).contains(match)).map(dev.turboj.mavenj.api.MavenModels.Module::pom).toList();
                else try (var files = Files.walk(value.root(), 30)) {
                    results = files.limit(50000).filter(Files::isRegularFile).filter(path -> !path.toString().contains("/.git/") && !path.toString().contains("/target/"))
                            .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).contains(match)).limit(500).sorted().toList();
                }
                SwingUtilities.invokeLater(() -> {
                    if (closed || workspace != value) return;
                    Object selected = EmbeddedOptionPane.showInputDialog(host.owner(), results.isEmpty() ? "No matches" : "Choose file:", "Project Search", JOptionPane.PLAIN_MESSAGE,
                            null, results.toArray(), results.isEmpty() ? null : results.getFirst());
                    if (selected instanceof Path path) host.openFile(path);
                });
            } catch (Exception error) { host.notice("Project search: " + message(error) + "\n", true); }
        });
    }

    public void setTheme(Theme value) {
        theme = value;
        AsciiPalette palette = AsciiChrome.editor(value);
        AsciiStyle.apply(panel, palette);
        panel.setBorder(new AsciiBorder("Project", palette, AsciiBorder.Line.SINGLE));
        tree.setFont(palette.font());
        tree.setRowHeight(tree.getFontMetrics(tree.getFont()).getHeight());
        Insets edge = panel.getInsets();
        var layout = (BorderLayout) panel.getLayout();
        var scroll = (JScrollPane) layout.getLayoutComponent(BorderLayout.CENTER);
        int footerHeight = layout.getLayoutComponent(BorderLayout.SOUTH).getPreferredSize().height;
        panel.setMinimumSize(new Dimension(130, edge.top + edge.bottom + footerHeight
                + tree.getRowHeight() + scroll.getHorizontalScrollBar().getPreferredSize().height));
        if (tree.getCellRenderer() instanceof DefaultTreeCellRenderer renderer) {
            renderer.setLeafIcon(null); renderer.setOpenIcon(null); renderer.setClosedIcon(null);
            renderer.setBackgroundNonSelectionColor(palette.background()); renderer.setTextNonSelectionColor(palette.foreground());
            renderer.setBackgroundSelectionColor(palette.selectionBackground()); renderer.setTextSelectionColor(palette.selectionForeground());
            renderer.setBorderSelectionColor(palette.selectionBackground());
        }
    }

    private void showText(String title, String text) {
        var dialog = new EmbeddedDialog(host.owner(), title, false);
        var area = new JTextArea(text); area.setEditable(false); area.setCaretPosition(0); area.setFont(AsciiChrome.font());
        dialog.setContentPane(new JScrollPane(area)); dialog.setSize(760, 500); dialog.setLocationRelativeTo(host.owner()); dialog.setVisible(true);
    }

    private static JTextField field(JPanel panel, String label, Object value) {
        panel.add(new JLabel(label)); var input = new JTextField(value == null ? "" : value.toString(), 28); panel.add(input); return input;
    }
    private static Path path(JTextField value) { return value.getText().isBlank() ? null : Path.of(value.getText().trim()).toAbsolutePath().normalize(); }
    private static Set<String> split(String value) { return new LinkedHashSet<>(Arrays.stream(value.split("[,\\s]+")).filter(text -> !text.isBlank()).toList()); }
    private static Set<String> repositoryPermissions(String text) {
        Set<String> values = split(text);
        for (String value : values) {
            java.net.URI uri = java.net.URI.create(value);
            if (uri.getScheme() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null)
                throw new IllegalArgumentException("Use repository base URLs without embedded credentials or query tokens; configure credentials in Maven settings.xml");
        }
        return values;
    }
    private static String message(Throwable failure) { while (failure.getCause() != null) failure = failure.getCause(); return Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()); }
    private static void requireEdt() { if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException("Capture project state on EDT"); }

    private synchronized MavenJ engine() {
        if (closed) throw new CancellationException();
        if (engine == null) engine = new DefaultMavenJ();
        if (closed) { engine.close(); throw new CancellationException(); }
        return engine;
    }

    private static Path preferencesFile(Path project) {
        Path root = project.getFileName().toString().equals("pom.xml") ? project.getParent() : project;
        try {
            String key = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(root.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return Settings.directory().resolve("maven-projects").resolve(key + ".json");
        } catch (java.security.NoSuchAlgorithmException failure) { throw new AssertionError(failure); }
    }
    private Preferences readPreferences(Path project) {
        try { Path file = preferencesFile(project); return Files.isRegularFile(file) && Files.size(file) < 65536 ? new Gson().fromJson(Files.readString(file), Preferences.class) : null; }
        catch (Exception failure) { host.notice("Maven preferences ignored: " + message(failure) + "\n", true); return null; }
    }
    private void savePreferences() {
        ImportRequest value = request; Path executable = mavenExecutable;
        var preferences = new Preferences(string(value.userSettings()), string(value.globalSettings()), string(value.localRepository()), string(value.javaHome()),
                value.offline(), value.allowedRepositoryUrls(), value.activeProfiles(), value.inactiveProfiles(), string(executable), defaultRepositoryPolicy);
        worker.execute(() -> {
            try { Path file = preferencesFile(value.project()); Files.createDirectories(file.getParent()); SafeFiles.atomicWrite(file, new Gson().toJson(preferences)); }
            catch (Exception failure) { host.notice("Maven preferences: " + message(failure) + "\n", true); }
        });
    }
    private static String string(Path path) { return path == null ? "" : path.toString(); }
    private static Path preferencePath(String value) { return value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize(); }
    private static Set<String> nonnull(Set<String> values) { return values == null ? Set.of() : values; }

    @Override public void close() {
        closed = true; requests.incrementAndGet();
        if (pending != null) pending.cancel(false);
        if (watcher != null) watcher.close();
        cancelLifecycle();
        worker.shutdownNow();
        MavenJ current = engine;
        if (current != null) Thread.ofPlatform().daemon().name("mavenj-close").start(current::close);
    }
}
