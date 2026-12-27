/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Freeze the pre-revision-tracking public SDK surface; additions cannot erase old descriptors. */
class PluginApiSurfaceTest {
    @Test void existingPublicDescriptorsAndInterfaceImplementationRequirementsRemainCompatible() throws Exception {
        Set<String> baseline;
        try (var input = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/compatibility/api-v1-baseline.txt"));
                var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            baseline = reader.lines().collect(java.util.stream.Collectors.toSet());
        }
        assertTrue(baseline.size() > 500, "The complete SDK baseline must be present");
        Set<String> current = new HashSet<>();
        Set<String> types = new TreeSet<>();
        baseline.forEach(line -> types.add(line.substring(0, line.indexOf('|'))));
        for (String name : types) {
            Class<?> type = Class.forName(name);
            String prefix = name + "|";
            current.add(prefix + type.toGenericString());
            if (type.isRecord()) {
                Set<String> components = new HashSet<>();
                var parts = type.getRecordComponents();
                for (int i = 0; i < parts.length; i++) components.add(prefix + "component " + i + " " + parts[i]);
                var expected = baseline.stream().filter(line -> line.startsWith(prefix + "component "))
                        .collect(java.util.stream.Collectors.toSet());
                // Revision 10's Markdown Tasks support already appended this component and retained the old constructor.
                // Keep that published accessor and the original component order; no other extension is permitted.
                if (type == DocumentStructure.Paragraph.class) expected.add(prefix + "component 11 boolean codeBlock");
                assertEquals(expected, components, "Record pattern shape changed: " + name);
                current.addAll(components);
            }
            if (type.getSuperclass() != null) current.add(prefix + "extends " + type.getSuperclass().getName());
            for (Class<?> parent : type.getInterfaces()) current.add(prefix + "implements " + parent.getName());
            for (var constructor : type.getDeclaredConstructors()) {
                if (Modifier.isPublic(constructor.getModifiers())) current.add(prefix + constructor.toGenericString());
            }
            for (var method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic()) continue;
                String signature = prefix + method.toGenericString(); current.add(signature);
                if (type.isInterface() && Modifier.isAbstract(method.getModifiers())) {
                    assertTrue(baseline.contains(signature), "New abstract method breaks old implementors: " + signature);
                }
            }
            for (var field : type.getDeclaredFields()) {
                if (Modifier.isPublic(field.getModifiers()) && !field.isSynthetic()) current.add(prefix + field.toGenericString());
            }
        }
        var removed = new TreeSet<>(baseline); removed.removeAll(current);
        assertTrue(removed.isEmpty(), "Removed or changed public API: " + removed);
    }
}
