package dev.turboj.project;

import dev.turboj.compiler.CompilerDiagnostic;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import jx.development.*;
import static jx.development.PreviewProtocol.Action.*;

/** Native Swing adapter for the running JX service. The host owns documents;
 * the shared gateway owns transport and credentials. No source is saved here. */
public final class JxPreviewController implements AutoCloseable {
    /** Access text only on the EDT, when a changed batch is captured. */
    public record Document(Path path, long version, boolean dirty, Supplier<String> text) {}
    public interface Host {
        List<Document> documents(Path module);
        void diagnostics(Map<Path, List<CompilerDiagnostic>> values, Map<Path, Long> versions);
        void status(String message, boolean error);
    }
    private record Stamp(Path path, long version, boolean dirty) {}
    private final Host host;
    private final PreviewGateway gateway = new PreviewGateway();
    private final ExecutorService discovery = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().daemon().name("turboj-jx-discovery").factory(),
            new ThreadPoolExecutor.AbortPolicy());
    private final Timer timer;
    private Path module;
    private boolean busy, planning, closed;
    private long epoch, revision, nextStatus;
    private List<Stamp> submitted = List.of();
    private Map<Path, String> texts = Map.of();
    private PreviewGateway.Result lastResult;

    public JxPreviewController(Host host) {
        this.host = Objects.requireNonNull(host);
        timer = new Timer(100, ignored -> tick()); timer.start();
    }
    /** Resolve the explicit development action off the UI thread. The caller
     * must apply its project execution trust policy before calling this method. */
    public void developmentModule(Path source, Path workspace, Consumer<Path> launch) {
        discover(source, workspace, project -> launch.accept(project.launchModule()));
    }
    /** Explicit preview action after the host's execution trust check. */
    public void start(Path source, Path workspace) {
        if (module != null) return;
        discover(source, workspace, project -> {
            Path selected = project.module(); long requested = epoch; busy = true;
            request(selected, CLAIM, List.of()).whenComplete((result, failure) -> ui(() -> {
                busy = false;
                if (closed || requested != epoch) {
                    if (failure == null) request(selected, RELEASE, List.of());
                    return;
                }
                if (failure != null) { host.status(message(failure), true); return; }
                module = selected; revision = -1; submitted = List.of(); lastResult = null;
                host.status("JX unsaved preview started", false); tick();
            }));
        });
    }
    private void discover(Path source, Path workspace, Consumer<DevelopmentProject> accept) {
        edt();
        if (closed || planning || busy) return;
        if (source == null || workspace == null) { host.status("Open a source in a trusted JX project first", true); return; }
        planning = true; long requested = ++epoch;
        CompletableFuture.supplyAsync(() -> {
            try {
                var project = DevelopmentProject.discover(source);
                if (!project.launchModule().startsWith(workspace.toRealPath()))
                    throw new java.io.IOException("The JX coordinator must belong to the trusted workspace");
                return project;
            } catch (java.io.IOException failure) { throw new CompletionException(failure); }
        }, discovery).whenComplete((project, failure) -> ui(() -> {
            planning = false;
            if (closed || requested != epoch) return;
            if (failure != null) host.status(message(failure), true); else accept.accept(project);
        }));
    }
    public boolean active() { return module != null || planning; }
    public void stop() {
        edt(); epoch++; planning = false;
        Path previous = module; module = null; submitted = List.of(); texts = Map.of(); lastResult = null;
        host.diagnostics(Map.of(), Map.of());
        if (previous != null) request(previous, RELEASE, List.of()).whenComplete((ignored, failure) -> ui(() -> {
            if (!closed) host.status(failure == null ? "JX preview stopped; saved sources restored" : message(failure), failure != null);
        }));
    }
    private CompletableFuture<PreviewGateway.Result> request(Path selected, PreviewProtocol.Action action, List<PreviewProtocol.Buffer> buffers) {
        return gateway.request(new PreviewGateway.Request(selected.toUri().toString(), action, buffers));
    }
    private List<Stamp> stamps(List<Document> documents) {
        if (documents.size() > 64) throw new IllegalArgumentException("JX preview accepts at most 64 open frontend documents");
        return documents.stream().map(document -> new Stamp(document.path(), document.version(), document.dirty())).toList();
    }
    private void tick() {
        if (closed || module == null || busy) return;
        Path selected = module; long requested = epoch;
        try {
            var documents = host.documents(selected);
            var current = stamps(documents);
            boolean changed = revision < 0 || !current.equals(submitted);
            if (!changed && System.nanoTime() < nextStatus) return;
            CompletableFuture<PreviewGateway.Result> operation;
            if (changed) {
                host.diagnostics(Map.of(), Map.of()); lastResult = null;
                var buffers = new ArrayList<PreviewProtocol.Buffer>(); var captured = new LinkedHashMap<Path, String>();
                for (var document : documents) {
                    String relative = selected.relativize(document.path()).toString().replace('\\', '/');
                    if (!PreviewProtocol.sourcePath(relative)) throw new IllegalArgumentException("Unsupported JX preview source");
                    String text = document.text().get(); captured.put(document.path(), text);
                    if (document.dirty()) buffers.add(new PreviewProtocol.Buffer(relative, document.version(), text));
                }
                submitted = current; texts = Map.copyOf(captured); operation = request(selected, REPLACE, buffers);
            } else operation = request(selected, STATUS, List.of());
            busy = true;
            operation.whenComplete((result, failure) -> ui(() -> {
                busy = false;
                if (closed || requested != epoch || !selected.equals(module)) return;
                if (failure != null) { stop(); host.status(message(failure), true); return; }
                if (changed) revision = result.acceptedRevision();
                nextStatus = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(400);
                try {
                    if (!submitted.equals(stamps(host.documents(selected)))) return;
                } catch (RuntimeException invalid) { stop(); host.status(message(invalid), true); return; }
                if (result.acceptedRevision() != revision || result.completedRevision() != revision) return;
                boolean statusChanged = !result.equals(lastResult);
                lastResult = result;
                var grouped = new LinkedHashMap<Path, List<CompilerDiagnostic>>();
                var versions = new LinkedHashMap<Path, Long>();
                submitted.forEach(stamp -> versions.put(stamp.path(), stamp.version()));
                for (var problem : result.problems()) {
                    Path path = selected.resolve(problem.path()); String text = texts.get(path);
                    if (text == null || problem.end() > text.length()) continue;
                    int line = 1, lineStart = 0;
                    for (int i = 0; i < problem.start(); i++) if (text.charAt(i) == '\n') { line++; lineStart = i + 1; }
                    grouped.computeIfAbsent(path, ignored -> new ArrayList<>()).add(new CompilerDiagnostic(
                            problem.severity(), "JX preview: " + problem.message(), line, problem.start() - lineStart + 1,
                            problem.start(), problem.end()));
                }
                grouped.replaceAll((path, values) -> List.copyOf(values));
                host.diagnostics(Map.copyOf(grouped), Map.copyOf(versions));
                if (statusChanged) host.status("JX preview: " + result.phase().name().toLowerCase(Locale.ROOT), result.phase() == PreviewProtocol.Phase.FAILED);
            }));
        } catch (RuntimeException failure) { stop(); host.status(message(failure), true); }
    }
    private static void edt() { if (!SwingUtilities.isEventDispatchThread()) throw new IllegalStateException("JX editor access requires the EDT"); }
    private static void ui(Runnable action) { SwingUtilities.invokeLater(action); }
    private static String message(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }
    @Override public void close() {
        edt(); if (closed) return;
        timer.stop(); closed = true; epoch++; discovery.shutdownNow();
        Path previous = module; module = null; submitted = List.of(); texts = Map.of(); host.diagnostics(Map.of(), Map.of());
        if (previous == null) gateway.close();
        else request(previous, RELEASE, List.of()).whenComplete((ignored, failure) -> gateway.close());
    }
}
