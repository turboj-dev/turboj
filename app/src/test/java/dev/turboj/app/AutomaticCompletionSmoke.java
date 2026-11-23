package dev.turboj.app;

import dev.turboj.config.Settings;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.Callable;
import javax.swing.SwingUtilities;

/** Owned native window, isolated profile, real JDT and Swing key dispatch; no AI/network. */
public final class AutomaticCompletionSmoke {
    private static TurboFrame activeFrame;
    private static final String SOURCE = "import java.util.*; import java.util.stream.*; class Main { void f() {"
        + " List<String> technologies = Arrays.asList(\" Java \", null);"
        + " List<String> result = technologies.stream().filter(Objects::nonNull)"
        + ".map(string -> string).collect(Collectors.toList()); }}";
    public static void main(String[] args) throws Exception {
        var config = Files.createTempDirectory("turboj-auto-completion-");
        System.setProperty("turboj.config", config.toString());
        check(Settings.load().automaticJavaCompletion, "fresh profile default");
        Files.writeString(config.resolve("config.json"), "{}");
        check(Settings.load().automaticJavaCompletion, "legacy profile default");
        Settings settings = Settings.load(); settings.automaticJavaCompletion = false; settings.save();
        check(!Settings.load().automaticJavaCompletion, "disabled preference persistence");
        settings.automaticJavaCompletion = true;
        TurboFrame frame = edt(() -> { var f = new TurboFrame(settings, Map.of()); f.setVisible(true);
            f.toFront(); java.awt.Desktop.getDesktop().requestForeground(true); f.editor().requestFocusInWindow(); return f; });
        activeFrame = frame;
        try {
            await(() -> frame.editor().isFocusOwner(), "editor focus");
            edt(() -> { frame.editor().setText(SOURCE); frame.editor().gotoOffset(SOURCE.indexOf("string).") + 6); return null; });
            type(frame, '.');
            try { await(() -> frame.intelligence().alternativesVisible(), "automatic member list"); } catch (AssertionError e) {
                throw new AssertionError("source=" + edt(() -> frame.editor().getText()) + " caret=" + edt(() -> frame.editor().caretOffset()) + " focus=" + edt(() -> frame.editor().isFocusOwner()) + " result=" + edt(() -> frame.intelligence().lastCompletion()) + " metrics=" + edt(() -> frame.intelligence().metrics()), e); }
            check(edt(() -> frame.intelligence().lastCompletion().proposals().stream()
                    .anyMatch(p -> p.text().startsWith("strip("))), "String.strip present");
            type(frame, 's'); type(frame, 't'); type(frame, 'r'); type(frame, 'i'); type(frame, 'p');
            await(() -> frame.intelligence().alternativesVisible()
                && frame.intelligence().lastCompletion().proposals().stream().allMatch(p -> p.text().startsWith("strip")), "prefix filtering");
            System.out.println("PASS typed dot and filtered strip");
            String before = edt(() -> frame.editor().getText());
            key(frame, KeyEvent.VK_ENTER);
            check(edt(() -> frame.editor().getText().contains("string.strip()")), "Enter accepts strip");
            edt(() -> { frame.editor().undo(); return null; });
            check(edt(() -> frame.editor().getText().equals(before)), "single undo");
            edt(() -> { frame.intelligence().complete(true); return null; });
            await(() -> frame.intelligence().alternativesVisible(), "explicit completion");
            key(frame, KeyEvent.VK_ESCAPE);
            Thread.sleep(250);
            check(!edt(() -> frame.intelligence().alternativesVisible()), "Escape stays dismissed");
            edt(() -> { frame.intelligence().setAutomaticCompletion(false); return null; });
            type(frame, 'L'); Thread.sleep(250);
            check(!edt(() -> frame.intelligence().alternativesVisible()), "automatic disabled");
            edt(() -> { frame.intelligence().complete(true); return null; });
            await(() -> frame.intelligence().alternativesVisible(), "manual remains available when disabled");

            key(frame, KeyEvent.VK_TAB);
            check(edt(() -> frame.editor().getText().contains("string.stripLeading()")), "Tab accepts filtered method: " + edt(() -> frame.editor().getText()));
            edt(() -> { frame.intelligence().setAutomaticCompletion(true);
                String local = "import java.util.*; class Main { void f(){ List<String> nonNullValues = List.of(); System.out.println(); }}";
                frame.editor().setText(local); frame.editor().gotoOffset(local.indexOf("println(") + 8); return null; });
            type(frame, 'n');
            try { await(() -> frame.intelligence().alternativesVisible() && frame.intelligence().lastCompletion().proposals().stream()
                .anyMatch(p -> p.text().equals("nonNullValues")), "automatic local variable list"); }
            catch (AssertionError failure) { throw new AssertionError(state(frame), failure); }
            key(frame, KeyEvent.VK_DOWN); key(frame, KeyEvent.VK_UP); key(frame, KeyEvent.VK_ESCAPE);
            edt(() -> {
                String declaration = "class CreditBureau {} class Main { void f(){ CreditBureau } }";
                frame.editor().setText(declaration); frame.editor().gotoOffset(declaration.lastIndexOf("CreditBureau") + 12); return null; });
            type(frame, ' ');
            try { await(() -> frame.intelligence().alternativesVisible() && frame.intelligence().lastCompletion().proposals().stream()
                    .anyMatch(p -> p.text().equals("creditBureau")), "type-derived name after space"); }
            catch (AssertionError failure) { throw new AssertionError("source=" + edt(() -> frame.editor().getText())
                    + " caret=" + edt(() -> frame.editor().caretOffset()) + " focus=" + edt(() -> frame.editor().isFocusOwner())
                    + " result=" + edt(() -> frame.intelligence().lastCompletion()), failure); }
            type(frame, 'c'); type(frame, 'r');
            await(() -> frame.intelligence().alternativesVisible() && frame.intelligence().lastCompletion().proposals().stream()
                    .allMatch(p -> p.text().startsWith("cr")), "name prefix");
            String declarationBefore = edt(() -> frame.editor().getText());
            key(frame, KeyEvent.VK_TAB);
            check(edt(() -> frame.editor().getText().contains("CreditBureau creditBureau")), "Tab accepts type-derived name");
            edt(() -> { frame.editor().undo(); return null; });
            check(edt(() -> frame.editor().getText().equals(declarationBefore)), "name completion undo");
            System.out.println("PASS type-derived variable name after space, prefix, Tab, Undo");
            System.out.println("PASS automatic lambda String members; rapid prefix filtering; Enter/Tab; Undo; Escape; preference defaults/persistence; manual completion while disabled");
        } finally { edt(() -> { frame.shutdown(); frame.dispose(); return null; }); }
    }
    private static String state(TurboFrame f) throws Exception {
        return edt(() -> "source=" + f.editor().getText() + " caret=" + f.editor().caretOffset()
            + " focus=" + f.editor().isFocusOwner() + " result=" + f.intelligence().lastCompletion()
            + " docs=" + f.intelligence().documentationVisible()
            + " metrics=" + f.intelligence().metrics());
    }
    private static void type(TurboFrame f, char c) throws Exception { NativeWindowTestSupport.beforeKey(f); edt(() -> {
        int code = KeyEvent.getExtendedKeyCodeForChar(c);
        f.editor().dispatchEvent(new KeyEvent(f.editor(), KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, code, c));
        f.editor().dispatchEvent(new KeyEvent(f.editor(), KeyEvent.KEY_TYPED, System.currentTimeMillis(), 0, KeyEvent.VK_UNDEFINED, c));
        f.editor().dispatchEvent(new KeyEvent(f.editor(), KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, code, c)); return null; }); }
    private static void key(TurboFrame f, int k) throws Exception { NativeWindowTestSupport.beforeKey(f); edt(() -> {
        f.editor().dispatchEvent(new KeyEvent(f.editor(), KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, k, KeyEvent.CHAR_UNDEFINED));
        f.editor().dispatchEvent(new KeyEvent(f.editor(), KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, k, KeyEvent.CHAR_UNDEFINED)); return null; }); }
    private static void await(Callable<Boolean> condition, String label) throws Exception {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (System.nanoTime() < deadline) { if (edt(() -> { NativeWindowTestSupport.recover(activeFrame); return condition.call(); })) return; Thread.sleep(30); }
        throw new AssertionError(label + " " + state(activeFrame));
    }
    private static <T> T edt(Callable<T> task) throws Exception {
        var future = new java.util.concurrent.FutureTask<T>(task); SwingUtilities.invokeAndWait(future); return future.get();
    }
    private static void check(boolean value, String label) { if (!value) throw new AssertionError(label); }
}
