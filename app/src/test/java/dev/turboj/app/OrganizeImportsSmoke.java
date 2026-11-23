package dev.turboj.app;

import static dev.turboj.app.KeyboardActionEffectsSmoke.*;
import static dev.turboj.app.KeyboardBranchEffectsSmoke.find;
import dev.turboj.config.Settings;
import dev.turboj.commandj.swing.OverlayHost;
import java.awt.Desktop;
import java.awt.event.KeyEvent;
import java.nio.file.*;
import java.util.Map;
import javax.swing.*;

/** Actual CommandJ → JDT → choice → preview → transaction in an isolated native window. */
public final class OrganizeImportsSmoke {
    public static void main(String[] args) throws Exception {
        work = Files.createTempDirectory("turboj-import-choices-").toRealPath();
        System.setProperty("turboj.config", work.resolve("settings").toString());
        Path source = Files.writeString(work.resolve("Main.java"), "class Main { Date date; }\n");
        settings = new Settings(); settings.theme = "monokai";
        frame = edt(() -> { var f = new TurboFrame(settings, Map.of()); f.setVisible(true);
            f.toFront(); Desktop.getDesktop().requestForeground(true); f.openPath(source); return f; });
        try {
            await(() -> source.equals(frame.currentFile()) && frame.editor().isFocusOwner(), "source open");
            String before = edt(() -> frame.editor().getText());
            action("organizeImports");
            await(() -> find(frame, JComboBox.class, "organize-import-Date") != null, "Date import chooser");
            JComboBox<?> choices = edt(() -> find(frame, JComboBox.class, "organize-import-Date"));
            check(edt(() -> { boolean sql=false, util=false; for(int i=0;i<choices.getItemCount();i++) {
                sql |= choices.getItemAt(i).equals("java.sql.Date"); util |= choices.getItemAt(i).equals("java.util.Date"); }
                return sql && util; }), "both fully qualified Date types offered");
            key(KeyEvent.VK_ESCAPE, 0);
            await(() -> !OverlayHost.active(frame), "cancel chooser");
            check(edt(() -> frame.editor().getText()).equals(before), "cancel preserves document");
            action("organizeImports");
            await(() -> find(frame, JComboBox.class, "organize-import-Date") != null, "reopen choices");
            button("Preview imports"); dialog();
            button("Apply changes");
            await(() -> !OverlayHost.active(frame) && frame.editor().getText().contains("import java."), "apply selected import");
            check(edt(() -> frame.editor().getText()).contains("import java.sql.Date;"), "deterministic first candidate imported");
            action("undo"); await(() -> frame.editor().getText().equals(before), "transaction undo");
            String unique = "class Main { ArrayList<String> names; }\n";
            fixture(unique, unique.indexOf("ArrayList"), unique.indexOf("ArrayList"));
            action("organizeImports"); dialog();
            check(edt(() -> find(frame,JComboBox.class,"organize-import-ArrayList")) == null, "unique import needs no choice");
            button("Apply changes");
            await(() -> frame.editor().getText().contains("import java.util.ArrayList;"), "unique candidate imported");
            System.out.println("PASS real Organize Imports: ambiguity list, Escape cancellation, keyboard preview/apply, transaction Undo, unique import without chooser");
        } finally { edt(() -> { for(var dialog : java.util.List.copyOf(OverlayHost.dialogs(frame))) dialog.dispose(); frame.shutdown(); frame.dispose(); return null; }); }
    }
}
