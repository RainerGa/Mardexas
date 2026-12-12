/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.EditorPresentation;
import javafx.scene.paint.Color;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.input.*;
import javafx.stage.Stage;

/** Serial, counterbalanced FX input probe; run separately from builds and functional tests. */
public final class PluginV2InputPerformanceMain {
    private PluginV2InputPerformanceMain() { }
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected output CSV");
        FxTestUtil.startToolkit();
        var calls = new AtomicInteger(); var samples = new ArrayList<String>(); samples.add("pair,mode,sample,milliseconds");
        var editor = FxTestUtil.callAndWait(MarkdownEditor::new);
        var stage = FxTestUtil.callAndWait(() -> { var window = new Stage(); window.setScene(new Scene(editor.getControl(), 900, 600)); window.show(); return window; });
        int code = 0;
        try {
            FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document(("A large ordinary paragraph " + "x".repeat(400) + "\n").repeat(500))));
            GuiTestSupport.pulses();
            var rules = new ArrayList<EditorHooks.InputRule>();
            for (int i = 0; i < 32; i++) rules.add(new EditorHooks.InputRule("rule" + i, new EditorHooks.Pattern("never" + i + " ", false, true), new EditorHooks.Action("", null, null, null)));
            var registration = new EditorHooks.Registration("benchmark", rules, List.of(new EditorHooks.Pattern("never", false, true)), Set.of(EditorHooks.Key.ENTER), false, Set.of(), 100, EditorHooks.TimeoutPolicy.ALLOW);
            var differences = new ArrayList<Double>();
            for (int pair = 0; pair < 5; pair++) {
                var p95 = new HashMap<Boolean,Double>();
                for (boolean active : pair % 2 == 0 ? List.of(false, true) : List.of(true, false)) {
                    int pairNumber = pair;
                    double[] values = FxTestUtil.callAndWait(() -> {
                        EditorInputHooks hooks = active ? new EditorInputHooks(editor, registration, key -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }, widget -> { }) : null;
                        var presentation = editor.getControl().getPresentation();
                        if (active) {
                            var ranges = new ArrayList<EditorPresentation.OverlayRange>();
                            for (int i = 0; i < 1024; i++) ranges.add(new EditorPresentation.OverlayRange(i * 100, i * 100 + 10, 0,
                                    null, Color.LIGHTYELLOW, EditorPresentation.UnderlineStyle.WAVE, false, 1, "Overlay"));
                            presentation.replaceLayer("benchmark", true, ranges);
                        }
                        try {
                            var model = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel();
                            var measured = new double[200];
                            for (int sample = -100; sample < measured.length; sample++) {
                                model.setCaretPosition(model.getTextLength());
                                long start = System.nanoTime();
                                editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, "q", "", KeyCode.UNDEFINED, false, false, false, false));
                                double elapsed = (System.nanoTime() - start) / 1e6;
                                if (sample >= 0) { measured[sample] = elapsed; samples.add(pairNumber + "," + (active ? "active" : "baseline") + "," + sample + "," + elapsed); }
                                if (!model.undoImmediately()) throw new AssertionError("Input did not create an undo step");
                            }
                            return measured;
                        } finally { if (hooks != null) hooks.close(); presentation.clearLayer("benchmark"); }
                    });
                    Arrays.sort(values); p95.put(active, values[(int)Math.ceil(values.length * .95) - 1]);
                    GuiTestSupport.pulses();
                }
                double delta = p95.get(true) - p95.get(false); differences.add(delta);
                System.out.println("pair=" + pair + " baseline_p95_ms=" + p95.get(false) + " active_p95_ms=" + p95.get(true) + " overhead_ms=" + delta);
            }
            Files.write(Path.of(args[0]), samples);
            differences.sort(Double::compareTo); double median = differences.get(2);
            System.out.println("median_paired_p95_overhead_ms=" + median + " callbacks=" + calls.get());
            if (calls.get() != 0 || median > .5) throw new AssertionError("Unmatched input budget exceeded");
        } catch (Throwable failure) { failure.printStackTrace(); code = 1; }
        finally { FxTestUtil.runAndWait(stage::hide); Platform.exit(); }
        System.exit(code);
    }
}
