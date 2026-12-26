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
import javafx.application.Platform;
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
