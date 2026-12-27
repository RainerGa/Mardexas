/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.ui.dialogs;

import com.gluonhq.richtextarea.model.Paragraph;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.findreplace.FindReplaceEngine;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import de.richmarkdown.ui.EditorWindow;
import java.lang.management.ManagementFactory;
import java.text.MessageFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.scene.control.ScrollToEvent;
import javafx.event.EventHandler;
import javafx.scene.Scene;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.stage.Window;
import perf.Probe;

/** Separate engine, pulse scheduling and the visible Find All command. */
public final class SearchProbe {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    @FunctionalInterface
    public interface Recorder {
        void sample(String name, int index, long value);
    }

    private final Scene workspace;
    private final List<PluginRegistry.Handle> plugins;
    private final Recorder recorder;
    private long lastLayout;
    private int changes;
    private final Runnable changed = () -> changes++;
    private final Runnable pulse = () -> lastLayout = System.nanoTime();

    public SearchProbe(Scene workspace, List<PluginRegistry.Handle> plugins, Recorder recorder) {
        this.workspace = workspace;
        this.plugins = plugins;
        this.recorder = recorder;
    }

    public void start(EditorWindow window) {
        workspace.addPostLayoutPulseListener(pulse);
        window.getEditor().addChangeListener(changed);
    }

    public void stop(EditorWindow window) {
        workspace.removePostLayoutPulseListener(pulse);
        window.getEditor().removeChangeListener(changed);
    }

    private final class Trace {
        long start, entered, dispatch, finished, first, second, pre, post, dialogPost;
        long allocated, cpu, preceding;
        int edits, busy;

        void submit(Runnable action, Scene dialog, CompletableFuture<Void> done) {
            entered = System.nanoTime();
            try {
                preceding = lastLayout;
                edits = changes;
                for (var plugin : plugins) if (plugin.isBusy()) busy++;
                allocated = THREAD.getCurrentThreadAllocatedBytes();
                cpu = THREAD.getCurrentThreadCpuTime();
                dispatch = System.nanoTime();
                action.run();
                finished = System.nanoTime();
                cpu = THREAD.getCurrentThreadCpuTime() - cpu;
                allocated = THREAD.getCurrentThreadAllocatedBytes() - allocated;
                Platform.runLater(() -> {
                    first = System.nanoTime();
                    Platform.runLater(() -> {
                        second = System.nanoTime();
                        workspace.addPreLayoutPulseListener(new Runnable() {
                            @Override public void run() {
                                pre = System.nanoTime();
                                workspace.removePreLayoutPulseListener(this);
                            }
                        });
                        observe(workspace, dialog, done);
                        if (dialog != null) observe(dialog, dialog, done);
                        Platform.requestNextPulse();
                    });
                });
            } catch (Throwable error) {
                done.completeExceptionally(error);
            }
        }

        void observe(Scene scene, Scene dialog, CompletableFuture<Void> done) {
            scene.addPostLayoutPulseListener(new Runnable() {
                @Override public void run() {
                    if (scene == workspace) post = System.nanoTime();
                    else dialogPost = System.nanoTime();
                    scene.removePostLayoutPulseListener(this);
                    if (post != 0 && (dialog == null || dialogPost != 0)) {
                        edits = changes - edits;
                        for (var plugin : plugins) if (plugin.isBusy()) busy++;
                        done.complete(null);
                    }
                }
            });
        }
    }

    public long measure(String name, int i, Runnable action, Scene dialog) throws Exception {
        var trace = new Trace();
        var done = new CompletableFuture<Void>();
        trace.start = System.nanoTime();
        Platform.runLater(() -> trace.submit(action, dialog, done));
        done.get(60, TimeUnit.SECONDS);
        long end = dialog == null ? trace.post : Math.max(trace.post, trace.dialogPost);
        if (i >= 0) {
            recorder.sample(name + "_phase", i, trace.entered - trace.preceding);
            recorder.sample(name + "_queue", i, trace.entered - trace.start);
            recorder.sample(name + "_setup", i, trace.dispatch - trace.entered);
            recorder.sample(name + "_dispatch", i, trace.finished - trace.dispatch);
            recorder.sample(name + "_cpu", i, trace.cpu);
            recorder.sample(name + "_allocated_bytes", i, trace.allocated);
            recorder.sample(name + "_later1", i, trace.first - trace.finished);
            recorder.sample(name + "_later2", i, trace.second - trace.first);
            recorder.sample(name + "_pulse_wait", i, trace.pre - trace.second);
            recorder.sample(name + "_layout", i, trace.post - trace.pre);
            recorder.sample(name + "_busy", i, trace.busy);
            recorder.sample(name + "_changes", i, trace.edits);
            if (dialog != null) recorder.sample(name + "_status_layout", i, trace.dialogPost - trace.start);
        }
        return end - trace.start;
    }

    /** Passive observers are installed before dispatch. A quiet action may never cause a pulse. */
    private final class Natural {
        final CompletableFuture<Void> complete = new CompletableFuture<>();
        long start, entered, dispatch, finished, pre, post, cpu, allocated;
        final BooleanSupplier ready;
        int pulses;
        Scene dialogScene;
        long dialogPost;
        int dialogPulses;
        BooleanSupplier dialogReady;
        final Runnable dialogObserver = () -> {
            if (dialogPost != 0 || finished == 0 || complete.isDone()) return;
            dialogPulses++;
            if (dialogReady.getAsBoolean()) {
                dialogPost = System.nanoTime();
                if (post != 0) complete.complete(null);
            }
        };

        Natural(BooleanSupplier ready) {
            this.ready = ready;
        }

        final Runnable before = () -> {
            // A second pulse may arrive before the test thread detaches the listeners.
            if (post == 0 && !complete.isDone()) pre = System.nanoTime();
        };
        final Runnable after = this::observe;

        void observe() {
            // Only count a complete pulse following dispatch, even if the listener
            // was installed during a nested event loop.
            if (post != 0 || complete.isDone() || finished == 0 || pre < finished) return;
            long time = System.nanoTime();
            pulses++;
            try {
                if (ready == null || ready.getAsBoolean()) {
                    post = time;
                    if (dialogScene == null || dialogPost != 0) complete.complete(null);
                }
            } catch (Throwable failure) {
                complete.completeExceptionally(failure);
            }
        }

        void submit(Runnable action) {
            entered = System.nanoTime();
            if (dialogScene != null) dialogScene.addPostLayoutPulseListener(dialogObserver);
            workspace.addPreLayoutPulseListener(before);
            workspace.addPostLayoutPulseListener(after);
            try {
                allocated = THREAD.getCurrentThreadAllocatedBytes();
                cpu = THREAD.getCurrentThreadCpuTime();
                dispatch = System.nanoTime();
                action.run();
                finished = System.nanoTime();
                cpu = THREAD.getCurrentThreadCpuTime() - cpu;
                allocated = THREAD.getCurrentThreadAllocatedBytes() - allocated;
            } catch (Throwable failure) {
                complete.completeExceptionally(failure);
            }
        }

        void detach() {
            if (dialogScene != null) dialogScene.removePostLayoutPulseListener(dialogObserver);
            workspace.removePreLayoutPulseListener(before);
            workspace.removePostLayoutPulseListener(after);
        }
    }

    private void natural(String name, int index, Runnable action, BooleanSupplier ready) throws Exception {
        observeNatural(name, index, action, new Natural(ready));
    }

    private void observeNatural(String name, int index, Runnable action, Natural trace) throws Exception {
        boolean visual = trace.ready != null;
        trace.start = System.nanoTime();
        Platform.runLater(() -> trace.submit(action));
        try {
            trace.complete.get(visual ? 5000 : 40, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException timeout) {
            if (visual) throw timeout;
        } finally {
            FxTestUtil.runAndWait(trace::detach);
        }
        if (trace.complete.isCompletedExceptionally()) trace.complete.get();
        Probe.require(trace.finished >= trace.dispatch && trace.dispatch >= trace.entered && trace.entered >= trace.start);
        if (trace.post != 0) Probe.require(trace.post >= trace.pre && trace.pre >= trace.finished);
        if (index < 0) return;
        recorder.sample(name + "_queue", index, trace.entered - trace.start);
        recorder.sample(name + "_setup", index, trace.dispatch - trace.entered);
        recorder.sample(name + "_dispatch", index, trace.finished - trace.dispatch);
        recorder.sample(name + "_cpu", index, trace.cpu);
        recorder.sample(name + "_allocated_bytes", index, trace.allocated);
        recorder.sample(name + "_observed", index, trace.post == 0 ? 0 : 1);
        recorder.sample(name + "_wait", index, trace.post == 0 ? 0 : trace.pre - trace.finished);
        recorder.sample(name + "_layout", index, trace.post == 0 ? 0 : trace.post - trace.pre);
        if (visual) {
            recorder.sample(name, index, trace.post - trace.start);
            recorder.sample(name + "_pulses", index, trace.pulses);
        }
    }

    public void navigation(EditorWindow window, ListView<?> list, int count, String text) throws Exception {
        var editor = window.getEditor();
        boolean afterFormat = Boolean.getBoolean("perf.afterFormat");
        if (!afterFormat) directSearch(window, count, text);
        FxTestUtil.runAndWait(window::showFindReplaceDialog);
        var dialog = FxTestUtil.callAndWait(() -> Window.getWindows().stream()
                .filter(FindReplaceDialog.class::isInstance).map(FindReplaceDialog.class::cast)
                .findFirst().orElseThrow());
        var scrolls = new java.util.concurrent.atomic.AtomicInteger();
        EventHandler<ScrollToEvent<Integer>> handler = event -> scrolls.incrementAndGet();
        var scrollType = ScrollToEvent.scrollToTopIndex();
        FxTestUtil.runAndWait(() -> list.addEventHandler(scrollType, handler));
        try {
            if (afterFormat) {
                afterFormat(window, list, count, text, dialog, scrolls);
                return;
            }
            var expected = MessageFormat.format(I18n.text("dialog.findReplace.foundCount"), count);
            var previousX = new AtomicReference<Double>();
            for (int i = -30; i < 100; i++) {
                String query = i % 2 == 0 ? "Sample" : "italic";
                int start = text.indexOf(query);
                FxTestUtil.runAndWait(() -> dialog.findBox.getEditor().setText(query));
                int delay = Math.floorMod(i, 5) * 3;
                if (delay > 0) Thread.sleep(delay);
                scrolls.set(0);
                natural("navigation", i, () -> dialog.findAllButton.fire(),
                        () -> visibleMatch(dialog, list, expected, start, query.length(), previousX));
                if (i >= 0) recorder.sample("navigation_scrolls", i, scrolls.get());
            }
        } finally {
            FxTestUtil.runAndWait(() -> {
                list.removeEventHandler(scrollType, handler);
                dialog.close();
            });
        }
        Probe.require(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()).equals(text));
    }

    private void directSearch(EditorWindow window, int count, String text) throws Exception {
        var editor = window.getEditor();
        var engine = FxTestUtil.callAndWait(() -> new FindReplaceEngine(editor.getControl()));
        var options = new FindReplaceEngine.FindOptions();
        int first = text.indexOf("Sample");
        var found = new AtomicReference<List<FindReplaceEngine.Match>>();
        Runnable search = () -> found.set(engine.findAll("Sample", options));
        for (int i = -30; i < 100; i++) {
            var weight = i % 2 == 0 ? javafx.scene.text.FontWeight.BOLD : javafx.scene.text.FontWeight.NORMAL;
            measure("format", -1, () -> editor.getControl().getActionFactory().selectAndDecorate(
                    new com.gluonhq.richtextarea.Selection(first, first + 6),
                    com.gluonhq.richtextarea.model.TextDecoration.builder().fontWeight(weight).build())
                    .execute(new javafx.event.ActionEvent()), null);
            natural("direct", i, search, null);
            checkMatches(found.get(), count, text);
            long forced = measure("forced", -1, search, null);
            checkMatches(found.get(), count, text);
            natural("control", i, () -> { }, null);
            if (i >= 0) recorder.sample("forced", i, forced);
        }
    }

    private void afterFormat(EditorWindow window, ListView<?> list, int count, String text,
                             FindReplaceDialog dialog, java.util.concurrent.atomic.AtomicInteger scrolls) throws Exception {
        var control = window.getEditor().getControl();
        var model = FxTestUtil.callAndWait(() -> ((com.gluonhq.richtextarea.RichTextAreaSkin) control.getSkin()).getViewModel());
        var commands = new com.gluonhq.richtextarea.viewmodel.ActionCmdFactory();
        var previousX = new AtomicReference<Double>();
        int first = text.indexOf("Sample");
        FxTestUtil.runAndWait(() -> dialog.regexBox.setSelected(true));
        for (int i = -30; i < 100; i++) {
            boolean alternate = i % 2 == 0;
            String query = alternate ? "italic|text" : "Sample";
            String token = alternate ? "italic" : "Sample";
            String expected = MessageFormat.format(I18n.text("dialog.findReplace.foundCount"), alternate ? 2 * count : count);
            FxTestUtil.runAndWait(() -> dialog.findBox.getEditor().setText(query));
            int delay = Math.floorMod(i, 5) * 3;
            if (delay > 0) Thread.sleep(delay);
            var weight = alternate ? javafx.scene.text.FontWeight.BOLD : javafx.scene.text.FontWeight.NORMAL;
            var trace = new Natural(() -> visibleMatch(dialog, list, expected, text.indexOf(token), token.length(), previousX));
            trace.dialogScene = dialog.getScene();
            trace.dialogReady = () -> expected.equals(dialog.statusLabel.getText());
            long[] times = new long[2];
            boolean[] dirty = new boolean[1];
            scrolls.set(0);
            observeNatural("navigation", i, () -> {
                commands.selectAndDecorate(new com.gluonhq.richtextarea.Selection(first, first + 6),
                        com.gluonhq.richtextarea.model.TextDecoration.builder().fontWeight(weight).build()).apply(model);
                times[0] = System.nanoTime();
                dialog.findAllButton.fire();
                times[1] = System.nanoTime();
                if (dialog.engine.getSelection() == null) throw new AssertionError("Missing selection at dispatch");
                Probe.require(trace.dialogReady.getAsBoolean());
                dirty[0] = dirtyText(list, first);
            }, trace);
            Probe.require(FxTestUtil.callAndWait(() -> {
                var snapshot = window.getEditor().getDocumentSnapshot();
                return snapshot.getText().equals(text) && snapshot.getDecorations().stream()
                        .anyMatch(run -> run.getStart() <= first && run.getStart() + run.getLength() >= first + 6
                                && run.getDecoration() instanceof com.gluonhq.richtextarea.model.TextDecoration style
                                && style.getFontWeight() == weight);
            }));
            if (i >= 0) {
                recorder.sample("navigation_scrolls", i, scrolls.get());
                recorder.sample("navigation_dirty", i, dirty[0] ? 1 : 0);
                recorder.sample("navigation_format", i, times[0] - trace.dispatch);
                recorder.sample("navigation_search", i, times[1] - times[0]);
                recorder.sample("navigation_dialog", i, trace.dialogPost - trace.start);
                recorder.sample("navigation_dialog_pulses", i, trace.dialogPulses);
                recorder.sample("navigation_complete", i, Math.max(trace.post, trace.dialogPost) - times[0]);
            }
        }
        Probe.require(FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText()).equals(text));
    }

    private static boolean dirtyText(ListView<?> list, int offset) {
        for (var node : list.lookupAll(".list-cell")) {
            if (node instanceof ListCell<?> cell && cell.getItem() instanceof Paragraph p
                    && p.getStart() <= offset && p.getEnd() > offset && cell.isVisible()) {
                return cell.lookupAll(".text-flow").stream()
                        .anyMatch(nodeInCell -> nodeInCell instanceof javafx.scene.text.TextFlow flow && flow.isNeedsLayout());
            }
        }
        return false;
    }

    private static boolean visibleMatch(FindReplaceDialog dialog, ListView<?> list, String expected,
                                        int start, int length, AtomicReference<Double> previousX) {
        var selection = dialog.engine.getSelection();
        if (selection == null || selection.getStart() != start || selection.getEnd() != start + length) {
            throw new AssertionError("Expected " + start + ".." + (start + length) + ", got " + selection);
        }
        Probe.require(expected.equals(dialog.statusLabel.getText()));
        var clip = list.lookup(".clipped-container");
        var viewport = clip.localToScene(clip.getLayoutBounds());
        for (var node : list.lookupAll(".list-cell")) {
            if (!(node instanceof ListCell<?> cell) || !(cell.getItem() instanceof Paragraph p)
                    || p.getStart() > start || p.getEnd() <= start || !cell.isVisible()) continue;
            for (var shape : cell.lookupAll(".selection")) {
                var bounds = shape.localToScene(shape.getBoundsInLocal());
                // The two queries alternate on the same line. A stale selection can still
                // be visible, so require the newly painted mark to move horizontally.
                if (!bounds.isEmpty() && viewport.contains(bounds)
                        && (previousX.get() == null || Math.abs(previousX.get() - bounds.getMinX()) > 1)) {
                    previousX.set(bounds.getMinX());
                    return true;
                }
            }
        }
        return false;
    }

    private static void checkMatches(List<FindReplaceEngine.Match> matches, int count, String text) {
        Probe.require(matches.size() == count);
        int position = 0;
        for (var match : matches) {
            position = text.indexOf("Sample", position);
            Probe.require(position >= 0 && match.getStart() == position && match.getEnd() == position + 6);
            position += 6;
        }
    }

    public void isolatedAndDialog(EditorWindow window, ListView<?> list, int count,
                                  String text, int samples) throws Exception {
        var editor = window.getEditor();
        var engine = FxTestUtil.callAndWait(() -> new FindReplaceEngine(editor.getControl()));
        var options = new FindReplaceEngine.FindOptions();
        for (int i = -30; i < samples; i++) {
            // Fixed offsets distribute requests over the pulse instead of aligning them with formatting.
            int delay = Math.floorMod(i, 5) * 3;
            if (delay > 0) Thread.sleep(delay);
            var found = new AtomicReference<List<FindReplaceEngine.Match>>();
            long elapsed = measure("isolated", i, () -> found.set(engine.findAll("Sample", options)), null);
            var matches = found.get();
            Probe.require(matches.size() == count && matches.getFirst().getStart() == text.indexOf("Sample")
                    && matches.getLast().getStart() == text.lastIndexOf("Sample"));
            if (i >= 0) recorder.sample("isolated", i, elapsed);
        }
        FxTestUtil.runAndWait(window::showFindReplaceDialog);
        var dialog = FxTestUtil.callAndWait(() -> Window.getWindows().stream()
                .filter(FindReplaceDialog.class::isInstance).map(FindReplaceDialog.class::cast)
                .findFirst().orElseThrow());
        try {
            var scene = FxTestUtil.callAndWait(dialog::getScene);
            var expected = MessageFormat.format(I18n.text("dialog.findReplace.foundCount"), count);
            for (int i = -30; i < samples; i++) {
                String query = i % 2 == 0 ? "Sample" : "italic";
                int start = text.indexOf(query);
                FxTestUtil.runAndWait(() -> dialog.findBox.getEditor().setText(query));
                int delay = Math.floorMod(i, 5) * 3;
                if (delay > 0) Thread.sleep(delay);
                long elapsed = measure("dialog", i, () -> dialog.findAllButton.fire(), scene);
                if (i >= 0) recorder.sample("dialog", i, elapsed);
                FxTestUtil.runAndWait(() -> {
                    var selection = dialog.engine.getSelection();
                    Probe.require(selection != null && selection.getStart() == start
                            && selection.getEnd() == start + query.length());
                    Probe.require(expected.equals(dialog.statusLabel.getText()));
                    var viewport = list.localToScreen(list.getBoundsInLocal());
                    Probe.require(list.lookupAll(".list-cell").stream().anyMatch(node -> {
                        if (!(node instanceof ListCell<?> cell) || !(cell.getItem() instanceof Paragraph p)
                                || p.getStart() > start || p.getEnd() <= start || !cell.isVisible()) return false;
                        var bounds = cell.localToScreen(cell.getBoundsInLocal());
                        return bounds != null && viewport != null && bounds.intersects(viewport);
                    }));
                });
            }
        } finally {
            FxTestUtil.runAndWait(dialog::close);
        }
    }
}
