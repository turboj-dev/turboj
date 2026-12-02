package dev.turboj.project;

import dev.turboj.compiler.CompilerDiagnostic;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import jx.development.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class JxPreviewControllerTest {
    @TempDir Path temporary;
    @Test void nativeSwingBuffersUseSharedTransportWithoutSavingAndIgnoreSupersededDiagnostics() throws Exception {
        Path module = temporary.toRealPath(), source = module.resolve("src/main/jx/App.jx");
        Files.createDirectories(source.getParent()); Files.writeString(source, "saved"); Files.writeString(module.resolve("pom.xml"), "<project/>");
        var text = new AtomicReference<>("unsaved"); var version = new AtomicLong(1);
        var messages = new CopyOnWriteArrayList<String>();
        var shown = new AtomicReference<Map<Path, List<CompilerDiagnostic>>>(Map.of());
        var controller = edt(() -> new JxPreviewController(new JxPreviewController.Host() {
            public List<JxPreviewController.Document> documents(Path selected) {
                assertTrue(SwingUtilities.isEventDispatchThread());
                return List.of(new JxPreviewController.Document(source, version.get(), true, () -> {
                    assertTrue(SwingUtilities.isEventDispatchThread()); return text.get();
                }));
            }
            public void diagnostics(Map<Path, List<CompilerDiagnostic>> values, Map<Path, Long> versions) {
                assertTrue(SwingUtilities.isEventDispatchThread()); shown.set(values);
            }
            public void status(String message, boolean error) { if (error) messages.add(message); }
        }));
        try (var session = new PreviewSession(module)) {
            session.phase(PreviewProtocol.Phase.READY);
            assertTrue(session.snapshot().owner().isEmpty());
            edt(() -> { controller.start(source, module); return null; });
            await(() -> session.snapshot().buffers().size() == 1, messages);
            assertEquals("unsaved", session.snapshot().buffers().getFirst().text());
            assertEquals("saved", Files.readString(source));
            var first = session.snapshot();
            session.completed(first, "a".repeat(64), false,
                    List.of(new PreviewProtocol.Problem("src/main/jx/App.jx", 0, 2, "ERROR", "test", "first error")), "");
            await(() -> !shown.get().isEmpty(), messages);
            assertEquals(0, shown.get().get(source).getFirst().start());
            edt(() -> { text.set("newest"); version.incrementAndGet(); return null; });
            await(() -> session.snapshot().revision() > first.revision(), messages);
            session.completed(first, "b".repeat(64), false,
                    List.of(new PreviewProtocol.Problem("src/main/jx/App.jx", 0, 2, "ERROR", "test", "stale")), "");
            session.completed(session.snapshot(), "c".repeat(64), true, List.of(), "");
            await(() -> shown.get().isEmpty(), messages);
            edt(() -> { controller.stop(); return null; });
            await(() -> session.snapshot().owner().isEmpty(), messages);
            assertEquals("saved", Files.readString(source));
            assertEquals(List.of("JX preview: failed"), messages, "Only the deliberately invalid revision reports failure");
        } finally { edt(() -> { controller.close(); return null; }); }
    }
    private static void await(BooleanSupplier condition, List<String> errors) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) { if (condition.getAsBoolean()) return; Thread.sleep(20); }
        fail("Native JX preview did not complete: " + errors);
    }
    private static <T> T edt(Callable<T> action) throws Exception {
        var future = new FutureTask<>(action); SwingUtilities.invokeAndWait(future); return future.get();
    }
}
