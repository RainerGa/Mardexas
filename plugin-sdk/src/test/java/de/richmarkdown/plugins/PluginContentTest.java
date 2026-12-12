/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginContentTest {
    @Test void validatesWebMailAndRemovalWithoutLoadingResources() {
        for (String target : List.of("https://example.org/a?q=1#part", "HTTP://example.org:8080/", "mailto:user@example.org", "")) {
            new DocumentLinks("doc", 3, List.of(new DocumentLinks.Span(0, 1, target)))
                    .validateAgainst(new DocumentSnapshot("doc", 3, "a", false));
        }
    }
    @Test void rejectsExecutableLocalAmbiguousAndControlBearingUris() {
        for (String target : List.of("file:/secret", "javascript:alert(1)", "data:text/html,test", "../local", "//example.org",
                "https://user:password@example.org", "https:example.org", "https://example.org:99999", "https://example.org/\n",
                " https://example.org", "mailto:user@example.org?subject=x%0D%0aBcc:spy", "https://example.org/\u202e")) {
            assertThrows(IllegalArgumentException.class, () -> DocumentLinks.requireTarget(target), target);
        }
    }
    @Test void linkTransactionsRejectOverlapStaleForeignAndReadOnlyScopes() {
        assertThrows(Exception.class, () -> new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(0, 2, ""), new DocumentLinks.Span(1, 3, ""))));
        var edit = new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(0, 1, "https://example.org")));
        for (var snapshot : List.of(new DocumentSnapshot("other", 1, "a", false), new DocumentSnapshot("doc", 2, "a", false),
                new DocumentSnapshot("doc", 1, "a", true))) assertThrows(Exception.class, () -> edit.validateAgainst(snapshot));
        assertThrows(Exception.class, () -> new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(0, 1, "x".repeat(2049)))));
    }
    @Test void pixelsRequireCanonicalExactRgbaAndBoundDimensionsBeforeAllocation() {
        String red = Base64.getEncoder().encodeToString(new byte[]{(byte) 255, 0, 0, (byte) 255});
        assertEquals(red, new DocumentImageEdit.Pixels(1, 1, red).rgba());
        for (String invalid : List.of("AAAA", red + "=", red.substring(0, 6), "!!!!!!!!", "/////x==")) {
            assertThrows(Exception.class, () -> new DocumentImageEdit.Pixels(1, 1, invalid));
        }
        assertThrows(Exception.class, () -> new DocumentImageEdit.Pixels(0, 1, ""));
        assertThrows(Exception.class, () -> new DocumentImageEdit.Pixels(Integer.MAX_VALUE, Integer.MAX_VALUE, ""));
        assertThrows(Exception.class, () -> new DocumentImageEdit.Pixels(257, 256, ""));
        var maximum = new DocumentImageEdit.Pixels(256, 256, Base64.getEncoder().encodeToString(new byte[256 * 256 * 4]));
        assertEquals(349528, maximum.rgba().length());
    }
    @Test void objectRemovalRequiresAnExistingRangeAndFreshWritableScope() {
        assertThrows(Exception.class, () -> new DocumentImageEdit("doc", 1, 0, 0, null));
        assertThrows(Exception.class, () -> new DocumentBlockEdit("doc", 1, 0, 0, null));
        var image = new DocumentImageEdit("doc", 1, 0, 1, null);
        var block = new DocumentBlockEdit("doc", 1, 0, 1, null);
        for (var snapshot : List.of(new DocumentSnapshot("other", 1, "a", false), new DocumentSnapshot("doc", 2, "a", false),
                new DocumentSnapshot("doc", 1, "a", true))) {
            assertThrows(Exception.class, () -> image.validateAgainst(snapshot)); assertThrows(Exception.class, () -> block.validateAgainst(snapshot));
        }
    }
    @Test void blocksAreLiteralBoundedNativeMentionsOrTags() {
        for (String content : List.of("@Mardexas", "#Thema", "@José Müller", "#Issue-12")) new DocumentBlockEdit("doc", 1, 0, 0, content);
        for (String content : List.of("@", "plain", "@name\nnext", "@name\ufeff", "@a\u200b", "@a ", "@ Name", "@" + "x".repeat(256), "@😀")) {
            assertThrows(Exception.class, () -> new DocumentBlockEdit("doc", 1, 0, 0, content), content);
        }
        assertThrows(IllegalArgumentException.class, () -> new InputRule("test.plugin", ":block:", "\ufeff@Name\ufeff"));
        assertThrows(IllegalArgumentException.class, () -> new InputRule("test.plugin", "\ufeff@Name\ufeff", "text"));
    }
}
