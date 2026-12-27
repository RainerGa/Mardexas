/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.findreplace.FindReplaceEngine;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPackager;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import de.richmarkdown.plugins.runtime.PluginStore;
import de.richmarkdown.plugins.runtime.SandboxLaunchers;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.WorkspaceWindow;
import de.richmarkdown.ui.dialogs.SearchProbe;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.TextDecoration;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.Event;
import javafx.scene.input.KeyEvent;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.text.FontWeight;

/** Full workspace lifecycle. All files and plugin trust are private to the benchmark profile. */
public final class DesktopProbe {
    private static final AtomicReference<Throwable> FAILURE = new AtomicReference<>();
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static WorkspaceWindow stage;
    private static EditorWindow window;
    private static EditorPlugins plugins;
    private static PluginRegistry registry;
    private static final List<PluginRegistry.Handle> HANDLES = new ArrayList<>();
    private static final Path ROOT = Path.of(System.getProperty("rme.config.dir"));
    private static int cycle;

    private DesktopProbe() {}

    public static void main(String[] args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            FAILURE.compareAndSet(null, error);
            error.printStackTrace();
        });
        int paragraphs = Integer.parseInt(args[0]);
        int tabs = Integer.getInteger("perf.tabs", 5);
        long duration = TimeUnit.SECONDS.toNanos(Long.getLong("perf.seconds", 0));
        long start = System.nanoTime();
        Files.createDirectories(ROOT);
        System.out.println("cycle,metric,sample,value,heap_used_bytes");
        try {
            FxTestUtil.startToolkit();
            do {
                long opened = System.nanoTime();
                FxTestUtil.runAndWait(() -> {
                    stage = new WorkspaceWindow(new WorkspaceSession(ROOT.resolve("session.properties")));
                    stage.setHeight(700);
                    window = stage.newDocument();
                    stage.show();
                    window.setStructureViewVisible(true);
                });
                layout(() -> { });
                sample("window", 0, System.nanoTime() - (cycle == 0 ? start : opened));
                if ((extended() || Boolean.getBoolean("perf.startupOnly")) && cycle == 0) {
                    sample("process_start", 0, TimeUnit.MILLISECONDS.toNanos(
                            System.currentTimeMillis() - Long.getLong("perf.launchEpochMillis")));
                }
                try {
                    if (!Boolean.getBoolean("perf.startupOnly")) exercise(paragraphs, tabs, args);
                } finally {
                    FxTestUtil.runAndWait(() -> {
                        if (plugins != null) plugins.close();
                        stage.hide();
                        stage.dispose();
                    });
                    if (registry != null) registry.close();
                    plugins = null;
                    registry = null;
                    HANDLES.clear();
                    stage = null;
                    window = null;
                    FxTestUtil.hideAllWindows();
                }
                checkErrors();
                if (duration > 0) {
                    System.gc(); // Only at equivalent closed-workspace checkpoints.
                    Path marker = ROOT.resolve("phase.flag");
                    Files.writeString(marker, "closed:" + cycle);
                    try {
                        Thread.sleep(500);
                        sample("closed", 0, System.nanoTime() - start);
                    } finally {
                        Files.delete(marker);
                    }
                }
                cycle++;
            } while (System.nanoTime() - start < duration);
        } finally {
            Platform.exit();
        }
        checkErrors();
    }

    private static void exercise(int n, int tabs, String[] args) throws Exception {
        String source = "# Benchmark\n\n- [ ] Task\n\n" + "Sample **bold** *italic* text.\n".repeat(n);
        var editor = window.getEditor();
        sample("import", 0, layout(() -> editor.setMarkdown(source)));
        String original = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText());
        Probe.require(original.contains("Benchmark") && original.split("Sample bold italic text[.]", -1).length == n + 1);
        for (int i = 1; i < tabs; i++) {
            int tab = i;
            layout(() -> stage.newDocument().getEditor().setMarkdown("# Tab " + tab));
        }
        layout(() -> stage.focusDocument(window));
        if (args.length > 1) activate(args);
        if (Boolean.getBoolean("perf.navigationStudy")) {
            var study = FxTestUtil.callAndWait(() -> new SearchProbe(stage.getScene(), HANDLES, DesktopProbe::sample));
            var list = FxTestUtil.callAndWait(() -> (ListView<?>) editor.getControl().lookup(".paragraph-list-view"));
            study.navigation(window, list, n, original);
            for (var handle : HANDLES) waitFor(handle);
            return;
        }
        if (Boolean.getBoolean("perf.searchStudy") && !extended()) {
            exerciseStudy(n, original);
            return;
        }
        if (extended()) {
            // The monitor samples the whole process tree during this quiescent interval.
            Path marker = ROOT.resolve("phase.flag");
            Files.writeString(marker, "idle:" + cycle);
            try {
                Thread.sleep(10_000);
            } finally {
                Files.delete(marker);
            }
        }
        if (Boolean.getBoolean("perf.idleOnly")) {
            // Measure again after transient activation and background work have settled.
            Thread.sleep(20_000);
            Path marker = ROOT.resolve("phase.flag");
            Files.writeString(marker, "steady:" + cycle);
            try {
                Thread.sleep(10_000);
            } finally {
                Files.delete(marker);
            }
            Probe.require(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()).equals(original));
            return;
        }
        for (int i = 0; i < tabs * 2; i++) {
            sample("tab", i, layout(() -> stage.selectRelative(1)));
        }
        Probe.require(FxTestUtil.callAndWait(stage::activeDocument) == window);
        layout(() -> editor.goToPosition(original.length()));
        int samples = Integer.getInteger("perf.samples", 100);
        for (int i = -30; i < samples; i++) {
            long[] counters = new long[2];
            long elapsed = layout(() -> {
                long bytes = THREAD.getCurrentThreadAllocatedBytes();
                long start = System.nanoTime();
                Event.fireEvent(editor.getControl(), new KeyEvent(KeyEvent.KEY_TYPED,
                        "a", "", javafx.scene.input.KeyCode.UNDEFINED, false, false, false, false));
                counters[0] = System.nanoTime() - start;
                counters[1] = THREAD.getCurrentThreadAllocatedBytes() - bytes;
            });
            if (i >= 0) {
                sample("input_to_layout", i, elapsed);
                sample("input_dispatch", i, counters[0]);
                sample("dispatch_allocated_bytes", i, counters[1]);
            }
        }
        String edited = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText());
        Probe.require(edited.equals(original + "a".repeat(samples + 30)));
        sample("undo", 0, layout(() -> editor.getControl().getActionFactory().undo().execute(new ActionEvent())));
        Probe.require(!edited.equals(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText())));
        sample("redo", 0, layout(() -> editor.getControl().getActionFactory().redo().execute(new ActionEvent())));
        Probe.require(edited.equals(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText())));
        layout(() -> window.getZoomController().zoomIn());
        layout(() -> window.getZoomController().resetZoom());
        long pageStart = System.nanoTime();
        sample("page_view", 0, layout(() -> window.getViewModeController().showPageView()));
        if (Boolean.getBoolean("perf.completePages")) {
            long end = pageStart + TimeUnit.SECONDS.toNanos(120);
            while (FxTestUtil.callAndWait(DesktopProbe::paginating)) {
                if (System.nanoTime() > end) throw new IllegalStateException("Pagination did not complete");
                Thread.sleep(5);
            }
            layout(() -> { });
            int pages = FxTestUtil.callAndWait(() -> window.getViewModeController().getPageView().getPageCount());
            Probe.require(pages > 0);
            sample("pagination", 0, System.nanoTime() - pageStart);
            sample("pages", 0, pages);
        }
        layout(() -> window.getViewModeController().showFlowView());
        Path file = ROOT.resolve("document.md");
        long start = System.nanoTime();
        FxTestUtil.callAndWait(() -> editor.saveAsync(file.toFile())).get(60, TimeUnit.SECONDS);
        sample("save", 0, System.nanoTime() - start);
        Probe.require(Files.readString(file).equals(FxTestUtil.callAndWait(editor::getMarkdownSource)));
        for (var handle : HANDLES) waitFor(handle);
        if (extended()) exerciseAdditionalOperations(n, editor, file, edited);
        checkErrors();
    }

    private static boolean extended() {
        return Boolean.getBoolean("perf.extended") || Boolean.getBoolean("perf.idleOnly");
    }

    private static void exerciseAdditionalOperations(int paragraphs,
            de.richmarkdown.editor.MarkdownEditor editor, Path saved, String expected) throws Exception {
        // Reopen from disk through the normal asynchronous loader and await layout.
        long start = System.nanoTime();
        FxTestUtil.callAndWait(() -> editor.openAsync(saved.toFile())).get(60, TimeUnit.SECONDS);
        layout(() -> { });
        sample("file_open", 0, System.nanoTime() - start);
        Probe.require(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()).equals(expected));
        Probe.require(Files.readString(saved).equals(FxTestUtil.callAndWait(editor::getMarkdownSource)));
        if (Boolean.getBoolean("perf.searchStudy")) exerciseStudy(paragraphs, expected);
        else exerciseSearch(paragraphs, editor, expected, null);
    }

    private static void exerciseStudy(int paragraphs, String expected) throws Exception {
        var study = FxTestUtil.callAndWait(() -> new SearchProbe(stage.getScene(), HANDLES, DesktopProbe::sample));
        FxTestUtil.runAndWait(() -> study.start(window));
        try {
            exerciseSearch(paragraphs, window.getEditor(), expected, study);
            for (var handle : HANDLES) waitFor(handle);
        } finally {
            FxTestUtil.runAndWait(() -> study.stop(window));
        }
    }

    private static void exerciseSearch(int paragraphs, de.richmarkdown.editor.MarkdownEditor editor,
                                       String expected, SearchProbe study) throws Exception {
        ListView<?> list = FxTestUtil.callAndWait(() ->
                (ListView<?>) editor.getControl().lookup(".paragraph-list-view"));
        int last = FxTestUtil.callAndWait(() -> list.getItems().size() - 1);
        int first = expected.indexOf("Sample");
        Probe.require(first >= 0 && last >= paragraphs);
        FindReplaceEngine engine = FxTestUtil.callAndWait(() -> new FindReplaceEngine(editor.getControl()));
        var options = new FindReplaceEngine.FindOptions();
        boolean diagnostics = Boolean.getBoolean("perf.searchDiagnostics");
        int samples = Integer.getInteger("perf.samples", 100);
        for (int i = -30; i < samples; i++) {
            int target = Math.floorMod(i * 19, last + 1);
            long scroll = layout(() -> list.scrollTo(target));
            Probe.require(FxTestUtil.callAndWait(() -> {
                var viewport = list.localToScreen(list.getBoundsInLocal());
                return list.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                        .map(node -> (ListCell<?>) node).anyMatch(cell -> {
                            var bounds = cell.localToScreen(cell.getBoundsInLocal());
                            return cell.getIndex() == target && bounds != null && viewport != null
                                    && bounds.getMaxY() >= viewport.getMinY()
                                    && bounds.getMinY() <= viewport.getMaxY();
                        });
            }));
            layout(() -> editor.goToPosition(first));
            FontWeight weight = i % 2 == 0 ? FontWeight.BOLD : FontWeight.NORMAL;
            long format = layout(() -> editor.getControl().getActionFactory().selectAndDecorate(
                    new Selection(first, first + 6), TextDecoration.builder().fontWeight(weight).build())
                    .execute(new ActionEvent()));
            Probe.require(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getDecorations().stream()
                    .anyMatch(run -> run.getStart() <= first && run.getStart() + run.getLength() >= first + 6
                            && run.getDecoration() instanceof TextDecoration style && style.getFontWeight() == weight)));
            var matches = new AtomicReference<List<FindReplaceEngine.Match>>();
            long[] times = new long[3];
            Runnable find = () -> {
                if (!diagnostics) {
                    matches.set(engine.findAll("Sample", options));
                    return;
                }
                long bytes = THREAD.getCurrentThreadAllocatedBytes();
                long cpu = THREAD.getCurrentThreadCpuTime();
                long searchStart = System.nanoTime();
                matches.set(engine.findAll("Sample", options));
                times[0] = System.nanoTime() - searchStart;
                times[1] = THREAD.getCurrentThreadCpuTime() - cpu;
                times[2] = THREAD.getCurrentThreadAllocatedBytes() - bytes;
            };
            long search = study == null ? layout(find) : study.measure("search", i, find, null);
            int position = 0;
            for (var match : matches.get()) {
                position = expected.indexOf("Sample", position);
                Probe.require(position >= 0 && match.getStart() == position && match.getEnd() == position + 6);
                position += 6;
            }
            Probe.require(matches.get().size() == paragraphs);
            if (i >= 0) {
                sample("scroll", i, scroll);
                sample("format", i, format);
                sample("search", i, search);
                if (diagnostics) {
                    sample("search_dispatch", i, times[0]);
                    sample("search_cpu", i, times[1]);
                    sample("search_allocated_bytes", i, times[2]);
                }
            }
        }
        if (study != null) study.isolatedAndDialog(window, list, paragraphs, expected, samples);
        Probe.require(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()).equals(expected));
    }

    private static boolean paginating() {
        try {
            return window.getViewModeController().getPageView().isPaginating();
        } catch (NoSuchMethodError legacy) {
            // Earlier controls finish pagination synchronously on the FX thread.
            return false;
        }
    }

    private static void activate(String[] args) throws Exception {
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var publishers = new HashMap<String, java.security.PublicKey>();
        var permissions = new HashSet<String>();
        var ids = new ArrayList<String>();
        var archives = new ArrayList<Path>();
        Path directory = Files.createTempDirectory(ROOT, "plugins-");
        var commands = new HashMap<String, String>();
        for (int i = 1; i < args.length; i += 3) {
            byte[] manifest = Files.readAllBytes(Path.of(args[i]));
            var info = PluginPackages.readManifest(manifest);
            publishers.put(info.publisher(), key.getPublic());
            ids.add(info.id());
            commands.put(info.id(), args[i + 2]);
            permissions.addAll(info.permissions());
            Path archive = directory.resolve(i + ".mpx");
            Files.write(archive, PluginPackager.sign(manifest, Files.readAllBytes(Path.of(args[i + 1])), key.getPrivate()));
            archives.add(archive);
        }
        var policy = new PluginPolicy(publishers, new HashSet<>(ids), java.util.Set.of(), permissions);
        var store = new PluginStore(directory.resolve("store"));
        for (Path archive : archives) store.install(archive, policy);
        registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(directory.resolve("runtime")),
                event -> { }, Duration.ofSeconds(10));
        plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, permissions));
        FxTestUtil.runAndWait(() -> plugins.setErrorHandler(error -> FAILURE.compareAndSet(null, error)));
        for (String id : ids) {
            var handle = FxTestUtil.callAndWait(() -> plugins.enable(id)).toCompletableFuture().get(30, TimeUnit.SECONDS);
            HANDLES.add(handle);
            waitFor(handle);
            if (!commands.get(id).isEmpty()) {
                FxTestUtil.callAndWait(() -> plugins.execute(id, commands.get(id)))
                        .toCompletableFuture().get(30, TimeUnit.SECONDS);
                waitFor(handle);
            }
            Probe.require(FxTestUtil.callAndWait(() -> plugins.isEnabled(id)));
        }
    }

    private static void waitFor(PluginRegistry.Handle handle) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (handle.isBusy()) {
            if (System.nanoTime() > end) throw new IllegalStateException("Plugin did not settle");
            Thread.sleep(20);
        }
        checkErrors();
    }

    private static void sample(String metric, int index, long value) {
        System.out.println(cycle + "," + metric + "," + index + "," + value + ","
                + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
    }

    private static void checkErrors() {
        if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
    }

    private static long layout(Runnable action) throws Exception {
        var result = new CompletableFuture<Long>();
        long start = System.nanoTime();
        Platform.runLater(() -> {
            try {
                action.run();
                Platform.runLater(() -> Platform.runLater(() -> {
                    var scene = stage.getScene();
                    Runnable[] listener = new Runnable[1];
                    listener[0] = () -> {
                        scene.removePostLayoutPulseListener(listener[0]);
                        result.complete(System.nanoTime() - start);
                    };
                    scene.addPostLayoutPulseListener(listener[0]);
                    Platform.requestNextPulse();
                }));
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        long elapsed = result.get(60, TimeUnit.SECONDS);
        checkErrors();
        return elapsed;
    }
}
