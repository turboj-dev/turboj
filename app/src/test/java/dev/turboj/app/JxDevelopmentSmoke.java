package dev.turboj.app;

import dev.turboj.commandj.core.CommandContext;
import dev.turboj.commandj.swing.OverlayHost;
import dev.turboj.config.Settings;
import java.awt.*;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import javax.swing.*;
import jx.development.*;

/** Native menu/command/trust and lifecycle boundary proof. The shared preview
 * service is real; the owned Maven process is a controlled long-running fixture.
 * Actual javac/TeaVM/React and Spring compilation is qualified in JX's browser suite. */
public final class JxDevelopmentSmoke {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("turboj-jx-ui-").toRealPath();
        String coordinates = "<groupId>jx.fixture</groupId><artifactId>demo</artifactId><version>1</version>";
        Files.writeString(root.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion>" + coordinates
                + "<packaging>pom</packaging><properties><jx.webModule>web</jx.webModule><jx.serverModule>server</jx.serverModule>"
                + "<jx.contractModule>contract</jx.contractModule></properties></project>");
        for (String name : List.of("web", "server", "contract")) {
            Files.createDirectory(root.resolve(name));
            Files.writeString(root.resolve(name + "/pom.xml"), "<project><modelVersion>4.0.0</modelVersion>" + coordinates + "</project>");
        }
        Path source = root.resolve("web/src/main/jx/demo/App.jx");
        Files.createDirectories(source.getParent());
        String saved = "package demo; class App { String label = \"saved\"; }";
        Files.writeString(source, saved);
        Path worker = root.resolve("LifecycleFixture.java");
        Files.writeString(worker, """
                import java.nio.file.*;
                public class LifecycleFixture {
                    public static void main(String[] args) throws Exception {
                        Files.writeString(Path.of("started"), ProcessHandle.current().pid() + "\\n" + String.join("\\n", args));
                        System.out.println("Owned lifecycle fixture ready");
                        Thread.sleep(120000);
                    }
                }
                """);
        Path java = Path.of(System.getProperty("java.home"), "bin/java");
        Files.writeString(root.resolve("mvnw"), "#!/bin/sh\nexec " + quote(java) + " " + quote(worker) + " \"$@\"\n");
        if (!root.resolve("mvnw").toFile().setExecutable(true)) throw new IllegalStateException("Cannot create fixture wrapper");
        System.setProperty("turboj.config", root.resolve("settings").toString());
        TurboFrame frame = edt(() -> {
            var value = new TurboFrame(new Settings(), Map.of()); value.setVisible(true);
            value.mavenProjects().open(root); return value;
        });
        try (var service = new PreviewSession(root.resolve("web"))) {
            service.phase(PreviewProtocol.Phase.READY);
            await(() -> frame.mavenProjects().workspace() != null && !frame.mavenProjects().busy());
            edt(() -> { frame.openPath(source); return null; });
            await(() -> source.equals(frame.currentFile()));
            check(service.snapshot().owner().isEmpty() && !Files.exists(root.resolve("started")), "Opening JX executes no development action");
            SwingUtilities.invokeLater(() -> frame.commandRegistry().execute("jx.preview", CommandContext.of()));
            await(() -> !OverlayHost.dialogs(frame).isEmpty());
            edt(() -> { button(OverlayHost.dialogs(frame).getLast(), "Cancel").doClick(); return null; });
            check(service.snapshot().owner().isEmpty() && !frame.mavenProjects().trusted(), "Cancelling trust does not attach preview");
            SwingUtilities.invokeLater(() -> frame.commandRegistry().execute("jx.preview", CommandContext.of()));
            await(() -> !OverlayHost.dialogs(frame).isEmpty());
            edt(() -> { button(OverlayHost.dialogs(frame).getLast(), "OK").doClick(); return null; });
            await(() -> !service.snapshot().owner().isEmpty());
            edt(() -> { frame.editor().selectAll(); frame.editor().replaceSelection(saved.replace("saved", "unsaved")); return null; });
            await(() -> service.snapshot().buffers().stream().anyMatch(buffer -> buffer.text().contains("unsaved")));
            check(Files.readString(source).equals(saved), "Native unsaved JX reaches the shared service without saving");
            edt(() -> frame.commandRegistry().execute("jx.stopPreview", CommandContext.of()));
            await(() -> service.snapshot().owner().isEmpty());
            // Both actions occur in one EDT task: no queued launch may execute after Stop.
            edt(() -> { frame.mavenProjects().runJxDevelopment(root); frame.mavenProjects().cancelLifecycle(); return null; });
            await(() -> !frame.mavenProjects().lifecycleRunning());
            check(!Files.exists(root.resolve("started")), "Stop cancels a pending launch before its queued callback");
            edt(() -> frame.commandRegistry().execute("jx.start", CommandContext.of()));
            await(() -> Files.exists(root.resolve("started")));
            List<String> invocation = Files.readAllLines(root.resolve("started"));
            long pid = Long.parseLong(invocation.getFirst());
            check(invocation.contains("dev.jx:jx-maven-plugin:0.1.0-SNAPSHOT:dev"), "Start selects root coordinator and the shared Maven goal");
            check(Files.readString(source).contains("unsaved"), "Explicit Start saves dirty source before launch");
            edt(() -> frame.commandRegistry().execute("jx.stop", CommandContext.of()));
            await(() -> !frame.mavenProjects().lifecycleRunning() && ProcessHandle.of(pid).map(p -> !p.isAlive()).orElse(true));
            check(frame.statusMessages().contains("cancelled"), "Owned process cancellation completes the console action");
            System.out.println("PASS native JX commands, trust, unsaved snapshots, coordinator discovery and cancellation");
        } finally {
            edt(() -> { for (var dialog : OverlayHost.dialogs(frame)) dialog.dispose(); frame.shutdown(); frame.dispose(); return null; });
        }
    }
    private static String quote(Path path) { return "'" + path.toString().replace("'", "'\\''") + "'"; }
    private static JButton button(Container root, String text) {
        for (Component component : root.getComponents()) {
            if (component instanceof JButton button && text.equals(button.getText())) return button;
            if (component instanceof Container child) { JButton result = button(child, text); if (result != null) return result; }
        }
        return null;
    }
    private static void check(boolean valid, String message) { if (!valid) throw new AssertionError(message); System.out.println("PASS " + message); }
    private static void await(Callable<Boolean> condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < until) { if (edt(condition)) return; Thread.sleep(30); }
        throw new AssertionError("Native JX action did not complete");
    }
    private static <T> T edt(Callable<T> action) throws Exception {
        var future = new FutureTask<>(action); SwingUtilities.invokeAndWait(future); return future.get();
    }
}
