/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.model.Paragraph;
import de.richmarkdown.plugins.PluginView;
import javafx.beans.InvalidationListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Host-only, virtualized diagnostic margin. Scroll/layout work never exports document text. */
final class EditorPluginDiagnosticGutter extends Region implements AutoCloseable {
    private record Marker(String plugin, int index, int position, PluginView.Diagnostic diagnostic, Runnable navigate) { }
    private final RichTextArea control;
    private final Map<String, List<Marker>> contributions = new TreeMap<>();
    private List<Marker> markers = List.of();
    private final List<Button> buttons = new ArrayList<>();
    private final List<Runnable> removers = new ArrayList<>();
    private final Rectangle clip = new Rectangle();
    private javafx.scene.Scene pulseScene;
    private ScrollBar scrollBar;
    private final InvalidationListener scrollListener = ignored -> refresh();
    private final javafx.event.EventHandler<ScrollEvent> scrolled = ignored -> refresh();
    private boolean dirty;
    private boolean closed;
    private boolean observing;
    private final Runnable postLayout = () -> { if (dirty && !closed) { dirty = false; sync(); } };

    EditorPluginDiagnosticGutter(RichTextArea control) {
        this.control = control;
        getStyleClass().add("plugin-diagnostic-gutter");
        setPrefWidth(32); setMinWidth(32); setMaxWidth(32);
        setVisible(false); setManaged(false); setClip(clip);
    }

    void replace(String plugin, PluginView view, List<PluginDiagnosticRanges.Range> ranges,
            java.util.function.IntConsumer navigate) {
        EditorPane.checkThread();
        if (closed) throw new IllegalStateException("Diagnostic margin closed");
        int other = contributions.entrySet().stream().filter(entry -> !entry.getKey().equals(plugin))
                .mapToInt(entry -> entry.getValue().size()).sum();
        if (other + view.diagnostics().size() > 1024) throw new IllegalArgumentException("Diagnostic margin budget exceeded");
        var entries = new ArrayList<Marker>();
        for (int i = 0; i < ranges.size(); i++) {
            int index = i;
            entries.add(new Marker(plugin, i, ranges.get(i).start(), view.diagnostics().get(i), () -> navigate.accept(index)));
        }
        contributions.put(plugin, List.copyOf(entries)); rebuild();
    }

    void remove(String plugin) { if (contributions.remove(plugin) != null) rebuild(); }
    void clear() { if (!contributions.isEmpty()) { contributions.clear(); rebuild(); } }

    private void rebuild() {
        markers = contributions.values().stream().flatMap(List::stream)
                .sorted(Comparator.comparingInt(Marker::position).thenComparing(Marker::plugin).thenComparingInt(Marker::index)).toList();
        // Drop handlers immediately, including when a saved button reference is fired after revocation.
        resetButtons();
        setVisible(!markers.isEmpty()); setManaged(!markers.isEmpty());
        updateObservation();
        refresh();
    }

    private void updateObservation() {
        boolean needed = !closed && !markers.isEmpty();
        if (observing == needed) return;
        observing = needed;
        if (needed) {
            observe(sceneProperty()); observe(widthProperty()); observe(heightProperty());
            observe(control.sceneProperty()); observe(control.skinProperty());
            observe(control.localToSceneTransformProperty()); observe(control.caretPositionProperty());
            control.addEventHandler(ScrollEvent.SCROLL, scrolled);
        } else {
            if (pulseScene != null) pulseScene.removePostLayoutPulseListener(postLayout);
            if (scrollBar != null) scrollBar.valueProperty().removeListener(scrollListener);
            pulseScene = null; scrollBar = null; dirty = false;
            control.removeEventHandler(ScrollEvent.SCROLL, scrolled);
            removers.forEach(Runnable::run); removers.clear();
        }
    }

    private void observe(javafx.beans.Observable observable) {
        InvalidationListener listener = ignored -> {
            if (observable instanceof javafx.beans.value.ObservableValue<?> value) value.getValue();
            refresh();
        };
        observable.addListener(listener); removers.add(() -> observable.removeListener(listener));
    }

    private void refresh() {
        if (closed || !observing) return;
        var scene = getScene();
        if (pulseScene != scene) {
            if (pulseScene != null) pulseScene.removePostLayoutPulseListener(postLayout);
            pulseScene = scene;
            if (scene != null) scene.addPostLayoutPulseListener(postLayout);
        }
        dirty = true;
        if (isVisible() && scene != null) javafx.application.Platform.requestNextPulse();
    }

    @Override protected void layoutChildren() {
        clip.setWidth(getWidth()); clip.setHeight(getHeight()); dirty = true;
    }

    private void resetButtons() {
        for (var button : buttons) {
            button.setVisible(false); button.setOnAction(null); button.setTooltip(null); button.setAccessibleText(null);
        }
    }

    private void sync() {
        resetButtons();
        if (!isVisible() || getScene() == null || control.getScene() != getScene()) return;
        if (!(control.lookup(".paragraph-list-view") instanceof ListView<?> list)) return;
        ScrollBar found = list.lookupAll(".scroll-bar").stream().filter(ScrollBar.class::isInstance)
                .map(ScrollBar.class::cast).filter(bar -> bar.getOrientation() == javafx.geometry.Orientation.VERTICAL)
                .findFirst().orElse(null);
        if (found != scrollBar) {
            if (scrollBar != null) scrollBar.valueProperty().removeListener(scrollListener);
            scrollBar = found;
            if (found != null) found.valueProperty().addListener(scrollListener);
        }
        double top = localToScene(0, 0).getY(), bottom = top + getHeight();
        int used = 0;
        var shown = new java.util.HashSet<Integer>();
        for (Node node : list.lookupAll(".list-cell")) {
            if (!(node instanceof ListCell<?> cell) || cell.getListView() != list || !cell.isVisible() || cell.isEmpty()
                    || cell.getIndex() < 0 || cell.getIndex() >= list.getItems().size()
                    || !(cell.getItem() instanceof Paragraph paragraph)) continue;
            double y = cell.localToScene(0, 0).getY(), endY = cell.localToScene(0, cell.getHeight()).getY();
            if (y >= bottom || endY <= top || !shown.add(cell.getIndex())) continue;
            // Native paragraph ends can equal the next paragraph's start. That position belongs to the next row.
            int limit = cell.getIndex() + 1 < list.getItems().size()
                    && list.getItems().get(cell.getIndex() + 1) instanceof Paragraph next ? next.getStart() - 1 : paragraph.getEnd();
            int first = lowerBound(paragraph.getStart()), count = 0;
            Marker primary = null;
            for (int i = first; i < markers.size() && markers.get(i).position() <= limit; i++) {
                Marker marker = markers.get(i); count++;
                if (primary == null || marker.diagnostic().severity().ordinal() > primary.diagnostic().severity().ordinal()) primary = marker;
            }
            if (primary == null) continue;
            if (used == buttons.size()) {
                var button = new Button(); button.getStyleClass().add("plugin-diagnostic-marker");
                button.setManaged(false); buttons.add(button); getChildren().add(button);
            }
            Button button = buttons.get(used++);
            var diagnostic = primary.diagnostic();
            String label = primary.plugin() + " — " + diagnostic.severity() + " [" + diagnostic.start() + ":"
                    + diagnostic.end() + "] " + diagnostic.message();
            button.setText(switch (diagnostic.severity()) { case ERROR -> "!"; case WARNING -> "△"; case INFORMATION -> "i"; }
                    + (count > 1 ? " " + count : ""));
            button.setAccessibleText(label); button.setTooltip(new Tooltip(label));
            Runnable navigate = primary.navigate(); button.setOnAction(event -> navigate.run());
            button.resizeRelocate(0, y - top, getWidth(), Math.min(26, endY - y)); button.setVisible(true);
        }
    }

    private int lowerBound(int position) {
        int low = 0, high = markers.size();
        while (low < high) { int middle = (low + high) >>> 1;
            if (markers.get(middle).position() < position) low = middle + 1; else high = middle;
        }
        return low;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        updateObservation();
        clear(); getChildren().clear(); buttons.clear();
    }
}
