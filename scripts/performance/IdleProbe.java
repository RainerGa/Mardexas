/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.ui.WorkspaceWindow;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;

/** Idle process CPU and allocation while a focused caret continues blinking. */
public final class IdleProbe {
    private static final com.sun.management.OperatingSystemMXBean PROCESS =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) throws Exception {
        System.setProperty("prism.order", "sw");
        System.setProperty("glass.platform", "Monocle");
        System.setProperty("monocle.platform", "Headless");
        System.setProperty("headless.geometry", "1600x1000-32");
        Path root = Path.of(System.getProperty("rme.config.dir"));
        Files.createDirectories(root);
        FxTestUtil.startToolkit();
        int paragraphs = Integer.parseInt(args[0]);
        var stage = FxTestUtil.callAndWait(() -> {
            var workspace = new WorkspaceWindow(new WorkspaceSession(root.resolve("session.properties")));
            workspace.setHeight(700);
            var document = workspace.newDocument();
            workspace.show();
            document.setStructureViewVisible(true);
            document.getEditor().setMarkdown("# Benchmark\n\n" + "Sample **bold** *italic* text.\n".repeat(paragraphs));
            document.getEditorControl().requestFocus();
            document.getEditor().goToPosition(1);
            return workspace;
        });
        try {
            Thread.sleep(5000);
            var control = FxTestUtil.callAndWait(() -> stage.activeDocument().getEditorControl());
            var caret = FxTestUtil.callAndWait(() -> control.lookupAll(".caret").stream()
                    .filter(javafx.scene.shape.Path.class::isInstance)
                    .map(javafx.scene.shape.Path.class::cast)
                    .filter(path -> !path.getElements().isEmpty()).findFirst().orElseThrow());
            AtomicInteger transitions = new AtomicInteger();
            FxTestUtil.runAndWait(() -> caret.opacityProperty().addListener((obs, previous, current) -> transitions.incrementAndGet()));
            int samples = Integer.getInteger("perf.samples", 1);
            for (int i = -Integer.getInteger("perf.warmup", 0); i < samples; i++) {
                int before = transitions.get();
                long cpu = PROCESS.getProcessCpuTime();
                long bytes = THREAD.getTotalThreadAllocatedBytes();
                long start = System.nanoTime();
                Thread.sleep(10000);
                long wall = System.nanoTime() - start;
                cpu = PROCESS.getProcessCpuTime() - cpu;
                bytes = THREAD.getTotalThreadAllocatedBytes() - bytes;
                int blinks = transitions.get() - before;
                if (blinks < 14 || blinks > 24) throw new AssertionError("Caret transitions: " + blinks);
                if (i >= 0) System.out.println("focused_idle," + i + "," + wall + "," + cpu + "," + bytes);
            }
            FxTestUtil.runAndWait(() -> stage.activeDocument().getStructureView().getSearchField().requestFocus());
            Thread.sleep(600);
            Probe.require(FxTestUtil.callAndWait(() -> !control.isFocused()));
            int stopped = transitions.get();
            Thread.sleep(1200);
            Probe.require(transitions.get() == stopped);
        } finally {
            FxTestUtil.runAndWait(() -> {
                stage.hide();
                stage.dispose();
            });
            Platform.exit();
        }
    }
}
