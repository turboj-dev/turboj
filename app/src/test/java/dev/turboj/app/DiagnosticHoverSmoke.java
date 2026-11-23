package dev.turboj.app;

import dev.turboj.compiler.CompilerDiagnostic;
import dev.turboj.ui.EditorComponent;
import dev.turboj.ui.themes.Theme;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.*;

/** Explicit desktop check of the real Swing tooltip manager; does not move the system pointer. */
public final class DiagnosticHoverSmoke {
    public static void main(String[] args) throws Exception {
        JFrame frame = new JFrame("TurboJ diagnostic hover verification");
        EditorComponent editor = new EditorComponent();
        ToolTipManager manager = ToolTipManager.sharedInstance();
        int delay = manager.getInitialDelay();
        try {
            edt(() -> {
                editor.setTheme(Theme.bundled("vscode-monokai"));
                editor.setText("Objects::nonNull");
                editor.setDiagnostics(List.of(new CompilerDiagnostic("ERROR",
                        "Stream<String> cannot be converted to List<String>", 1, 1, 0, 16)));
                frame.setContentPane(editor);
                frame.setSize(720, 220);
                frame.setLocation(200, 200);
                frame.setVisible(true);
                frame.toFront();
                editor.requestFocusInWindow();
                manager.setInitialDelay(150);
                return null;
            });
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (!edt(frame::isActive) && System.nanoTime() < deadline) Thread.sleep(20);
            if (!edt(frame::isActive)) throw new AssertionError("Verification window did not become active");
            edt(() -> {
                Rectangle bounds = editor.offsetBounds(3);
                for (int id : new int[]{MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_MOVED})
                    editor.dispatchEvent(new MouseEvent(editor, id, System.currentTimeMillis(), 0,
                            bounds.x + 1, bounds.y + bounds.height / 2, 0, false));
                return null;
            });
            while (System.nanoTime() < deadline) {
                if (edt(() -> {
                    for (Window window : Window.getWindows())
                        if (window.isVisible() && containsTooltip(window, editor)) return true;
                    return false;
                })) {
                    System.out.println("PASS real Swing diagnostic tooltip visible; generic text escaped; Monokai foreground/background preserved; no system pointer movement");
                    return;
                }
                Thread.sleep(20);
            }
            throw new AssertionError("Diagnostic tooltip did not become visible");
        } finally {
            edt(() -> {
                editor.dispatchEvent(new MouseEvent(editor, MouseEvent.MOUSE_EXITED,
                        System.currentTimeMillis(), 0, -1, -1, 0, false));
                manager.setInitialDelay(delay);
                frame.dispose();
                return null;
            });
        }
    }
    private static boolean containsTooltip(Component component, EditorComponent editor) {
        if (component instanceof JToolTip tip && tip.isShowing() && tip.getComponent() == editor) {
            if (!tip.getTipText().contains("Stream&lt;String&gt;")
                    || !tip.getForeground().equals(editor.theme().foreground())
                    || !tip.getBackground().equals(editor.theme().background()))
                throw new AssertionError("Wrong diagnostic text or theme");
            return true;
        }
        if (component instanceof Container container)
            for (Component child : container.getComponents())
                if (containsTooltip(child, editor)) return true;
        return false;
    }
    private static <T> T edt(java.util.concurrent.Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        SwingUtilities.invokeAndWait(future);
        return future.get();
    }
}
