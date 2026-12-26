/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.WorkspaceWindow;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;

/** Repeated focus transitions between five materialized documents. */
public final class TabProbe {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private record Measurement(long wallNanos, long cpuNanos, long allocatedBytes) { }

    public static void main(String[] args) throws Exception {
        System.setProperty("prism.order", "sw");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("headless.geometry", "1600x1000-32");
        Path root = Path.of(System.getProperty("rme.config.dir"));
        Files.createDirectories(root);
        FxTestUtil.startToolkit();
        int paragraphs = Integer.parseInt(args[0]);
        var documents = new ArrayList<EditorWindow>();
        var stage = FxTestUtil.callAndWait(() -> {
            var window = new WorkspaceWindow(new WorkspaceSession(root.resolve("session.properties")));
            window.setHeight(700);
            window.show();
            return window;
        });
        try {
            for (int i = 0; i < 5; i++) {
                int index = i;
                afterLayout(stage, () -> {
                    EditorWindow document = stage.newDocument();
                    documents.add(document);
                    document.getEditor().setMarkdown("# Tab " + index + "\n\n"
                            + "Sample **bold** *italic* text.\n".repeat(paragraphs));
                });
            }
            int selected = 4;
            int samples = Integer.getInteger("perf.samples", 100);
            int warmup = Integer.getInteger("perf.warmup", 30);
            Probe.require(THREAD.isThreadAllocatedMemoryEnabled() && THREAD.isThreadCpuTimeEnabled());
            var measurements = new ArrayList<String>(samples);
            for (int i = -warmup; i < samples; i++) {
                selected = (selected + 1) % documents.size();
                Measurement measurement = afterLayout(stage, () -> stage.selectRelative(1));
                Probe.require(FxTestUtil.callAndWait(stage::activeDocument) == documents.get(selected));
                if (i >= 0) measurements.add("tab_switch," + i + "," + measurement.wallNanos() + ","
                        + measurement.cpuNanos() + "," + measurement.allocatedBytes());
            }
            measurements.forEach(System.out::println);
        } finally {
            FxTestUtil.runAndWait(() -> {
                stage.hide();
                stage.dispose();
            });
            Platform.exit();
        }
    }

    private static Measurement afterLayout(WorkspaceWindow stage, Runnable action) {
        var complete = new CompletableFuture<Measurement>();
        long start = System.nanoTime();
        Platform.runLater(() -> {
            try {
                long cpu = THREAD.getCurrentThreadCpuTime();
                long bytes = THREAD.getCurrentThreadAllocatedBytes();
                action.run();
                Platform.runLater(() -> Platform.runLater(() -> {
                    var scene = stage.getScene();
                    Runnable[] listener = new Runnable[1];
                    listener[0] = () -> {
                        scene.removePostLayoutPulseListener(listener[0]);
                        complete.complete(new Measurement(System.nanoTime() - start,
                                THREAD.getCurrentThreadCpuTime() - cpu,
                                THREAD.getCurrentThreadAllocatedBytes() - bytes));
                    };
                    scene.addPostLayoutPulseListener(listener[0]);
                    Platform.requestNextPulse();
                }));
            } catch (Throwable failure) {
                complete.completeExceptionally(failure);
            }
        });
        try {
            return complete.get(60, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("Tab layout did not complete", failure);
        }
    }
}
