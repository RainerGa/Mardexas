/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Isolated benchmark fixture: bounded declarative rules and a deliberately overloaded callback. */
public final class PluginPerformanceFixture implements Plugin {
    @Override public CompletionStage<Void> activate(PluginContext context) { return CompletableFuture.completedFuture(null); }
    @Override public PluginContributions contributions() {
        var rules = new java.util.ArrayList<InputRule>();
        for (int index = 0; index < 1000; index++) rules.add(new InputRule("benchmark.fixture", "@fixture" + index + "@", "!"));
        return new PluginContributions(List.of(new PluginContributions.Command("overload", "Overload",
                Set.of(PluginContributions.Location.MENU))), rules);
    }
    @Override public CompletionStage<Void> execute(PluginCommand command) { while (true) Thread.onSpinWait(); }
    @Override public void close() { }
}
