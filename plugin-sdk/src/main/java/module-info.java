/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
/** Java contracts and bounded data exchanged with isolated Mardexas extensions. */
module de.richmarkdown.plugins {
    requires transitive com.google.gson;
    exports de.richmarkdown.plugins;
    opens de.richmarkdown.plugins to com.google.gson;
}
