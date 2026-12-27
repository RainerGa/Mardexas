/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
import java.util.concurrent.*;

/** Window-scoped, explicitly consented workspace services. All paths are relative to host-owned roots. */
public interface PluginWorkspace {
    enum Operation { LIST, READ_DOCUMENT, FOCUS, NEW_TAB, OPEN_FILE, READ_FILE, WRITE_FILE, LIST_MARKDOWN, OPEN_PROJECT_MARKDOWN }
    /** Origin identifies the consented registration, target a returned document or a configured root alias. */
    record Request(String documentId, Operation operation, String target, String path, String content, int offset) {
        public Request {
            V2Checks.id(documentId); Objects.requireNonNull(operation); V2Checks.text(target, 128);
            V2Checks.text(path, 1024); V2Checks.text(content, 262144);
            if (offset < 0 || offset > 16777216) throw new IllegalArgumentException("File offset budget");
            switch (operation) {
                case LIST -> { if (!target.isEmpty() || !path.isEmpty() || !content.isEmpty() || offset != 0) throw new IllegalArgumentException("List arguments"); }
                case READ_DOCUMENT, FOCUS -> { V2Checks.id(target); if (!path.isEmpty() || !content.isEmpty() || operation == Operation.FOCUS && offset != 0) throw new IllegalArgumentException("Document arguments"); }
                case NEW_TAB -> { if (!target.isEmpty() || !path.isEmpty() || offset != 0) throw new IllegalArgumentException("New tab arguments"); }
                case LIST_MARKDOWN -> {
                    V2Checks.id(target);
                    if (!path.isEmpty() || !content.isEmpty() || offset != 0) throw new IllegalArgumentException("List arguments");
                }
                case OPEN_PROJECT_MARKDOWN -> {
                    V2Checks.id(target); relativePath(path);
                    String lower = path.toLowerCase(Locale.ROOT);
                    if (offset < 1 || !content.isEmpty() || !(lower.endsWith(".md") || lower.endsWith(".markdown"))) {
                        throw new IllegalArgumentException("Markdown file and line required");
                    }
                }
                case OPEN_FILE, READ_FILE, WRITE_FILE -> {
                    V2Checks.id(target); relativePath(path);
                    if (operation != Operation.WRITE_FILE && !content.isEmpty() || operation != Operation.READ_FILE && offset != 0) throw new IllegalArgumentException("File arguments");
                    if (operation == Operation.WRITE_FILE) {
                        byte[] bytes = Base64.getDecoder().decode(content);
                        if (bytes.length > 65536 || !Base64.getEncoder().encodeToString(bytes).equals(content)) throw new IllegalArgumentException("File payload budget");
                    }
                }
            }
        }
        public String requiredPermission() {
            return switch (operation) {
                case LIST, READ_DOCUMENT -> "workspace.documents";
                case FOCUS, NEW_TAB, OPEN_FILE, OPEN_PROJECT_MARKDOWN -> "workspace.tabs";
                case READ_FILE, LIST_MARKDOWN -> "workspace.files.read";
                case WRITE_FILE -> "workspace.files.write";
            };
        }
    }
    record OpenDocument(String id, String title, boolean readOnly, boolean dirty, String relativePath) {
        public OpenDocument { V2Checks.id(id); V2Checks.text(title, 1024); V2Checks.text(relativePath, 1153); }
    }
    /** content is source text for documents, canonical Base64 for file chunks. nextOffset counts UTF-16 units for documents and bytes for files. */
    record Result(List<OpenDocument> documents, String target, String content, int nextOffset, boolean eof) {
        public Result {
            documents = List.copyOf(documents); if (documents.size() > 256) throw new IllegalArgumentException("Document budget");
            V2Checks.text(target, 128); V2Checks.text(content, 524288);
            if (nextOffset < 0 || nextOffset > 16777216) throw new IllegalArgumentException("Offset budget");
        }
    }
    static String relativePath(String path) {
        V2Checks.text(path, 1024);
        if (path.isEmpty() || path.startsWith("/") || path.contains("\\") || path.contains(":")
                || path.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) throw new IllegalArgumentException("Relative path required");
        for (String part : path.split("/", -1)) if (part.isEmpty() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException("Path traversal denied");
        return path;
    }
    default CompletionStage<Result> workspace(Request request) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Workspace unavailable"));
    }
    default CompletionStage<WorkspaceAutomation.Result> automateWorkspace(WorkspaceAutomation.Request request) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Workspace automation unavailable"));
    }
    default CompletionStage<Boolean> executeHostCommand(HostCommand request) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Host commands unavailable"));
    }
}
