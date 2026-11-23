package dev.turboj.ui;

import static org.junit.jupiter.api.Assertions.*;
import dev.turboj.compiler.*;
import dev.turboj.ui.themes.Theme;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class DiagnosticHoverTest {
    private static EditorComponent editor(String text) {
        var editor = new EditorComponent();
        editor.setSize(1200, 600);
        editor.setText(text);
        return editor;
    }
    private static MouseEvent hover(EditorComponent editor, int offset) {
        Rectangle bounds = editor.offsetBounds(offset);
        return new MouseEvent(editor, MouseEvent.MOUSE_MOVED, 0, 0,
                bounds.x + 1, bounds.y + bounds.height / 2, 0, false);
    }
    private static CompilerDiagnostic error(int from, int to, String message) {
        return new CompilerDiagnostic("ERROR", message, 1, from + 1, from, to);
    }
    @Test void underlinedRangeIncludesPunctuationButNotAdjacentText() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = editor("Objects::nonNull; other");
            editor.setDiagnostics(List.of(error(0, 16, "Cannot convert Stream<String> to List<String>")));
            for (int offset : new int[]{0, 7, 8, 15})
                assertTrue(editor.getToolTipText(hover(editor, offset)).contains("Stream&lt;String&gt;"));
            assertNull(editor.getToolTipText(hover(editor, 16)));
            assertNull(editor.diagnosticMessageAt(new Point(1190, 500)));
            assertNull(editor.diagnosticMessageAt(new Point(1, 1)));
            editor.setDiagnostics(List.of());
            assertNull(editor.getToolTipText(hover(editor, 0)));
        });
    }
    @Test void overlappingMessagesAreEscapedAndNotDuplicated() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = editor("bad");
            var first = error(0, 3, "<html><img src='file:/never-read'> & error\nsecond line");
            editor.setDiagnostics(List.of(first, first, error(0, 3, "Another diagnostic")));
            String message = editor.getToolTipText(hover(editor, 1));
            assertTrue(message.contains("&lt;img"));
            assertFalse(message.contains("<img"));
            assertTrue(message.contains("&amp; error<br>second line"));
            assertTrue(message.contains("Another diagnostic"));
            assertEquals(2, message.split("ERROR:", -1).length - 1);
        });
    }
    @Test void missingOffsetsUseOneBasedColumnAndDocumentSwitchClearsMessages() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = editor("abc");
            editor.setDiagnostics(List.of(new CompilerDiagnostic("ERROR", "Expected token", 1, 2, -1, -1)));
            assertNotNull(editor.getToolTipText(hover(editor, 1)));
            assertNull(editor.getToolTipText(hover(editor, 0)));
            assertNull(editor.getToolTipText(hover(editor, 2)));
            editor.setText("xyz");
            assertNull(editor.getToolTipText(hover(editor, 1)));
        });
    }
    @Test void tabsUnicodeCrLfAndScrollUseSourceCoordinatesAtEveryZoom() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            String source = "// 😀\r\n\tString café = missing;\r\n";
            int from = source.indexOf("missing");
            var editor = editor(source);
            editor.setDiagnostics(List.of(new CompilerDiagnostic("ERROR", "Unknown variable", 2,
                    from - source.indexOf('\n') , from, from + 7)));
            for (int size : new int[]{10, 16, 48}) {
                editor.setFont(new Font(Font.MONOSPACED, Font.PLAIN, size));
                editor.setSize(260, 100);
                editor.setSelection(from + 4, from + 4);
                assertTrue(editor.getToolTipText(hover(editor, from + 4)).contains("Unknown variable"));
            }
        });
    }
    @Test void ghostTextDoesNotInheritSourceDiagnostics() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = editor("bad");
            editor.setDiagnostics(List.of(error(0, 3, "Bad token")));
            editor.setSelection(0, 0);
            assertTrue(editor.setAIInlineCompletion(new EditorComponent.InlineCompletion(editor.version(), 0, 0, 0, "ghost\n", 6)));
            assertNull(editor.diagnosticMessageAt(new Point(editor.offsetBounds(0).x + 1, 2)));
        });
    }
    @Test void tooltipUsesMonokaiEditorColorsAndFont() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = editor("bad");
            var theme = Theme.bundled("vscode-monokai");
            editor.setTheme(theme);
            var tip = editor.createToolTip();
            assertEquals(theme.foreground(), tip.getForeground());
            assertEquals(theme.background(), tip.getBackground());
            assertEquals(editor.getFont(), tip.getFont());
        });
    }
    @Test void realCompilerMismatchIsAvailableOnHoverAndToListFixCompiles() throws Exception {
        String source = "import java.util.*;\nclass Demo { void demo() {\n"
                + "List<String> technologies = Arrays.asList(\" Java \", \"spring\", \"JAVA\", \"Go\", null, \" Kotlin \", \"spring\", \"\", \"scala\");\n"
                + "List<String> nonNullValues = technologies.stream().filter(Objects::nonNull);\n"
                + "System.out.println(nonNullValues);\n}}";
        try (var compiler = new JavacCompilerBackend()) {
            var result = compiler.compile(new SourceSnapshot("Demo.java", source, 1));
            assertFalse(result.success());
            assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("Stream<java.lang.String>") && d.message().contains("List<java.lang.String>")));
            SwingUtilities.invokeAndWait(() -> {
                var editor = editor(source);
                editor.setDiagnostics(result.diagnostics());
                var diagnostic = result.diagnostics().stream().filter(CompilerDiagnostic::isError).findFirst().orElseThrow();
                int offset = editor.document().lineStart((int) diagnostic.line() - 1) + (int) diagnostic.column() - 1;
                assertTrue(editor.getToolTipText(hover(editor, offset)).contains("cannot be converted"));
            });
            assertTrue(compiler.compile(new SourceSnapshot("Demo.java", source.replace("filter(Objects::nonNull);", "filter(Objects::nonNull).toList();"), 2)).success());
        }
    }
    @Test void rawAndUncheckedWarningsHaveVisibleUnderlinesAndHoverButDiamondDoesNot() throws Exception {
        String source = "import java.util.*; class Demo { Map<String, Integer> stats = new HashMap(); }";
        try (var compiler = new JavacCompilerBackend()) {
            var result = compiler.compile(new SourceSnapshot("Demo.java", source, 1));
            assertTrue(result.success());
            var warnings = result.diagnostics().stream().filter(d -> d.kind().contains("WARNING")).toList();
            assertTrue(warnings.stream().anyMatch(d -> d.message().contains("raw type")), warnings.toString());
            assertTrue(warnings.stream().anyMatch(d -> d.message().contains("unchecked conversion")), warnings.toString());
            SwingUtilities.invokeAndWait(() -> {
                var editor = editor(source); editor.setTheme(Theme.bundled("monokai"));
                var plain = new java.awt.image.BufferedImage(1200, 600, java.awt.image.BufferedImage.TYPE_INT_RGB);
                var g = plain.createGraphics(); editor.paint(g); g.dispose();
                editor.setDiagnostics(warnings);
                var marked = new java.awt.image.BufferedImage(1200, 600, java.awt.image.BufferedImage.TYPE_INT_RGB);
                g = marked.createGraphics(); editor.paint(g); g.dispose();
                for (var diagnostic : warnings) {
                    int at = (int) diagnostic.column() - 1;
                    assertNotNull(editor.getToolTipText(hover(editor, at)));
                    Rectangle r = editor.offsetBounds(at);
                    boolean changed = false;
                    for (int y = r.y; y < r.y + r.height; y++)
                        for (int x = r.x; x < r.x + r.width; x++)
                            changed |= plain.getRGB(x, y) != marked.getRGB(x, y);
                    assertTrue(changed, "warning must visibly mark its source range");
                }
            });
            var fixed = compiler.compile(new SourceSnapshot("Demo.java", source.replace("new HashMap()", "new HashMap<>()"), 2));
            assertTrue(fixed.success());
            assertTrue(fixed.diagnostics().stream().noneMatch(d -> d.kind().contains("WARNING")), fixed.diagnostics().toString());
        }
    }

}
