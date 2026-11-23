package dev.turboj.app;

import static dev.turboj.app.KeyboardActionEffectsSmoke.*;
import dev.turboj.config.Settings;
import dev.turboj.commandj.swing.OverlayHost;
import java.awt.Desktop;
import java.nio.file.*;
import java.util.Map;

/** Actual CommandJ semantic movement with caret inside enum/method bodies; isolated owned window. */
public final class CodeBlockMovementSmoke {
    private static final String SOURCE = """
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.Executors;
            public class C {
                static class CreditBureau {
                    float getScore(int applicationId) { return 0.8f; }
                }
                static class FraudService {
                    float getRisk(int applicationId) { return 0.1f; }
                }
                // Decision policy
                private static enum Decision {
                    OK
                }
                /** Evaluates both inputs. */
                public static Decision evaluate(float score, float risk) {
                    return Decision.OK;
                }
                public static void main(String[] args) {
                    int applicationId = 1234;
                    CreditBureau creditBureau = new CreditBureau();
                    FraudService fraudService = new FraudService();
                    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                        var credit = CompletableFuture.supplyAsync(() -> creditBureau.getScore(applicationId), executor);
                        var fraud = CompletableFuture.supplyAsync(() -> fraudService.getRisk(applicationId), executor);
                        Decision decision = credit.thenCombine(fraud, (score, risk) -> evaluate(score, risk)).join();
                        System.out.println(decision);
                    }
                }
            }
            """;
    public static void main(String[] args) throws Exception {
        work = Files.createTempDirectory("turboj-block-move-").toRealPath();
        System.setProperty("turboj.config",work.resolve("settings").toString());
        Path file = Files.writeString(work.resolve("C.java"),SOURCE);
        settings = new Settings(); settings.theme = "monokai";
        frame = edt(() -> { var f=new TurboFrame(settings,Map.of()); f.setVisible(true); f.toFront();
            Desktop.getDesktop().requestForeground(true); f.openPath(file); return f; });
        try {
            await(() -> file.equals(frame.currentFile()) && frame.editor().isFocusOwner(),"source focus");
            for (boolean method : new boolean[]{false,true}) {
                String marker = method ? "return Decision.OK" : "OK\n";
                int offset = SOURCE.indexOf(marker) + (method ? "return Decision.".length() : 2);
                fixture(SOURCE,offset,offset);
                action("editor.moveCodeBlockUp");
                await(() -> !frame.editor().getText().equals(SOURCE),"move enclosing " + (method ? "method" : "enum"));
                String changed = edt(() -> frame.editor().getText());
                check(!edt(() -> OverlayHost.active(frame)),"safe declaration move applies directly");
                if (method) check(changed.indexOf("/** Evaluates") < changed.indexOf("// Decision policy"),"method and Javadoc moved above enum");
                else check(changed.indexOf("enum Decision") < changed.indexOf("class FraudService"),"enum moved above nested class");
                check(edt(() -> frame.editor().caretOffset()) == changed.indexOf(marker) + (method ? "return Decision.".length() : 2),"caret follows same code");
                compile(changed);
                action("undo"); await(() -> frame.editor().getText().equals(SOURCE),"one Undo restores source");
                action("redo"); await(() -> frame.editor().getText().equals(changed),"Redo restores move");
                action("editor.moveCodeBlockDown"); await(() -> frame.editor().getText().equals(SOURCE),"move down restores declaration order");
            }
            System.out.println("PASS enum and evaluate method moved from inside body; CommandJ shortcuts; comments, caret, compile, Undo/Redo and reverse movement");
        } finally { edt(() -> { frame.shutdown(); frame.dispose(); return null; }); }
    }
}
