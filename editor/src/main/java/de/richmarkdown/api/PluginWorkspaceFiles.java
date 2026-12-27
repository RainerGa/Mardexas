/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.PluginWorkspace;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

/** Descriptor-relative traversal; platforms lacking SecureDirectoryStream fail closed. */
final class PluginWorkspaceFiles {
    private PluginWorkspaceFiles() { }
    record Listing(List<String> paths, boolean complete) { }

    static Listing markdownFiles(Path root, Runnable authorize) throws IOException {
        var scan = new Scan();
        try (var directory = parent(root, "list")) {
            collect(directory, "", scan, 0, authorize);
            scan.paths.sort(String::compareTo);
            return new Listing(List.copyOf(scan.paths), scan.complete);
        }
    }

    private static final class Scan {
        final List<String> paths = new ArrayList<>();
        int remaining = 10000;
        boolean complete = true;
    }

    private static void collect(SecureDirectoryStream<Path> directory, String prefix, Scan scan,
            int depth, Runnable authorize) throws IOException {
        for (Path entry : directory) {
            if (scan.remaining <= 0 || scan.paths.size() >= 256) {
                scan.complete = false;
                return;
            }
            if ((--scan.remaining & 63) == 0) authorize.run();
            Path name = entry.getFileName();
            if (name == null || name.toString().startsWith(".")) continue;
            String relative = prefix + name;
            try { PluginWorkspace.relativePath(relative); }
            catch (IllegalArgumentException invalid) { continue; }
            var view = directory.getFileAttributeView(name, java.nio.file.attribute.BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            try {
                var attributes = view.readAttributes();
                if (attributes.isDirectory()) {
                    if (depth == 15) {
                        scan.complete = false;
                        continue;
                    }
                    try (var child = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                        collect(child, relative + "/", scan, depth + 1, authorize);
                    }
                } else if (attributes.isRegularFile()) {
                    String lower = relative.toLowerCase(Locale.ROOT);
                    if (lower.endsWith(".md") || lower.endsWith(".markdown")) scan.paths.add(relative);
                }
            } catch (NoSuchFileException disappeared) {
                scan.complete = false;
            }
        }
    }

    static byte[] read(Path root, String relative, int offset, int budget) throws IOException {
        PluginWorkspace.relativePath(relative);
        try (var parent = parent(root, relative)) {
            Path name = Path.of(relative).getFileName();
            if (!regularOrAbsent(parent, name)) throw new NoSuchFileException(relative);
            try (var channel = parent.newByteChannel(name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                if (channel.size() > 16777216 || offset > channel.size()) throw new IOException("File size budget");
                channel.position(offset);
                var buffer = ByteBuffer.allocate((int)Math.min(budget, channel.size() - offset));
                while (buffer.hasRemaining() && channel.read(buffer) >= 0) { }
                return Arrays.copyOf(buffer.array(), buffer.position());
            }
        }
    }
    static void write(Path root, String relative, byte[] bytes, Object guard, Runnable authorize) throws IOException {
        PluginWorkspace.relativePath(relative);
        if (bytes.length > 65536) throw new IOException("File size budget");
        try (var parent = parent(root, relative)) {
            Path name = Path.of(relative).getFileName();
            regularOrAbsent(parent, name);
            Path temporary = Path.of(".plugin-" + UUID.randomUUID());
            boolean created = false;
            boolean committed = false;
            try {
                try (var channel = parent.newByteChannel(temporary, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))) {
                    created = true;
                    var buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer);
                }
                synchronized (guard) { authorize.run(); parent.move(temporary, parent, name); committed = true; }
            } finally { if (created && !committed) parent.deleteFile(temporary); }
        }
    }
    private static boolean regularOrAbsent(SecureDirectoryStream<Path> directory, Path file) throws IOException {
        try {
            var attributes = directory.getFileAttributeView(file, java.nio.file.attribute.BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()) throw new IOException("Regular file required");
            return true;
        } catch (NoSuchFileException absent) { return false; }
    }
    private static SecureDirectoryStream<Path> parent(Path root, String relative) throws IOException {
        Path absolute = root.toAbsolutePath().normalize();
        Path filesystemRoot = absolute.getRoot();
        if (filesystemRoot == null) throw new IOException("Absolute workspace root required");
        SecureDirectoryStream<Path> current = openRoot(filesystemRoot);
        try {
            var components = new ArrayList<Path>(); absolute.forEach(components::add);
            Path parent = Path.of(relative).getParent(); if (parent != null) parent.forEach(components::add);
            if (components.size() > 128) throw new IOException("Path depth budget");
            for (Path component : components) {
                var next = current.newDirectoryStream(component, LinkOption.NOFOLLOW_LINKS);
                try { current.close(); }
                catch (IOException failure) { next.close(); throw failure; }
                current = next;
            }
            return current;
        } catch (IOException | RuntimeException failure) { current.close(); throw failure; }
    }
    private static SecureDirectoryStream<Path> openRoot(Path root) throws IOException {
        var stream = Files.newDirectoryStream(root);
        if (stream instanceof SecureDirectoryStream<Path>) return (SecureDirectoryStream<Path>)stream;
        try (stream) { throw new IOException("Secure directory traversal unavailable"); }
    }
}
