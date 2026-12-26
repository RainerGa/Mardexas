/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Revision-bound access to live, already open documents across a host instance. */
public final class WorkspaceAutomation {
    public static final String READ = "workspace.automation";
    public static final String EDIT = "workspace.automation.edit";

    private WorkspaceAutomation() { }

    public enum Operation { LIST, READ_RANGE, STRUCTURE, SEARCH, FOCUS, REVEAL, VERIFY, COMMANDS, COMMAND, INSPECT, APPLY, UNDO, PREVIEW }

    public record Reference(String id, long revision) {
        public Reference {
            V2Checks.id(id);
            if (revision < 0) throw new IllegalArgumentException("Invalid document revision");
        }
    }

    /** Selection and offsets are exported UTF-16 coordinates; -1 denotes no selection. */
    public record OpenDocument(Reference reference, String title, int length, boolean readOnly,
            boolean dirty, boolean active, int selectionStart, int selectionEnd) {
        public OpenDocument {
            Objects.requireNonNull(reference);
            V2Checks.text(title, 1024);
            if (length < 0 || selectionStart < -1 || selectionEnd < selectionStart
                    || selectionEnd > length || (selectionStart == -1) != (selectionEnd == -1)) {
                throw new IllegalArgumentException("Invalid document metadata");
            }
        }
    }

    /** A local heading conversion, optionally restricted to complete paragraphs in the range. */
    public record HeadingChange(int from, int to, int start, int end) {
        public HeadingChange {
            if (from < 1 || from > 6 || to < 0 || to > 6 || from == to || start < 0 || end < start)
                throw new IllegalArgumentException("Invalid heading conversion");
        }
    }

    /** Replace exact occurrences inside a range without transferring the document text. */
    public record LiteralChange(String find, String replacement, int start, int end) {
        public LiteralChange {
            V2Checks.text(find, 512);
            V2Checks.text(replacement, 8192);
            if (find.isEmpty() || start < 0 || end < start) throw new IllegalArgumentException("Invalid literal replacement");
        }
    }

    /** One edit kind per target; all targets and additional sources are guarded together. */
    public record Change(Reference target, List<TextEdit> text,
            List<DocumentParagraphFormatting.Span> paragraphs, HeadingChange heading, LiteralChange literal, WorkspaceNative.Edit nativeEdit) {
        public Change(Reference target, List<TextEdit> text, List<DocumentParagraphFormatting.Span> paragraphs, HeadingChange heading, LiteralChange literal) {
            this(target, text, paragraphs, heading, literal, null);
        }
        public Change(Reference target, List<TextEdit> text, List<DocumentParagraphFormatting.Span> paragraphs, HeadingChange heading) {
            this(target, text, paragraphs, heading, null);
        }
        public Change(Reference target, List<TextEdit> text, List<DocumentParagraphFormatting.Span> paragraphs) {
            this(target, text, paragraphs, null, null);
        }
        public Change {
            Objects.requireNonNull(target);
            text = List.copyOf(text);
            paragraphs = List.copyOf(paragraphs);
            int kinds = (text.isEmpty() ? 0 : 1) + (paragraphs.isEmpty() ? 0 : 1) + (heading == null ? 0 : 1) + (literal == null ? 0 : 1) + (nativeEdit == null ? 0 : 1);
            if (kinds != 1) throw new IllegalArgumentException("One edit kind required");
            if (!text.isEmpty()) new DocumentEdit(target.id(), target.revision(), text);
            if (!paragraphs.isEmpty()) new DocumentParagraphFormatting(target.id(), target.revision(), paragraphs);
            if (nativeEdit != null) nativeEdit.decode(target);
        }
    }

    public record Request(String documentId, Operation operation, Reference target, int start, int end,
            List<Reference> sources, List<Change> changes, String transactionId, String query, String argument) {
        public Request(String documentId, Operation operation, Reference target, int start, int end,
                List<Reference> sources, List<Change> changes, String transactionId, String query) {
            this(documentId, operation, target, start, end, sources, changes, transactionId, query, "");
        }
        public Request(String documentId, Operation operation, Reference target, int start, int end,
                List<Reference> sources, List<Change> changes, String transactionId) {
            this(documentId, operation, target, start, end, sources, changes, transactionId, "");
        }
        public Request {
            V2Checks.id(documentId);
            Objects.requireNonNull(operation);
            sources = List.copyOf(sources);
            changes = List.copyOf(changes);
            V2Checks.text(transactionId, 128);
            V2Checks.text(query, 512);
            argument = argument == null ? "" : V2Checks.text(argument, 512);
            if (operation != Operation.COMMAND && !argument.isEmpty()) throw new IllegalArgumentException("Unexpected command argument");
            if (sources.size() > 256 || changes.size() > 32 || start < 0 || end < 0)
                throw new IllegalArgumentException("Workspace request budget");
            if (operation != Operation.APPLY && operation != Operation.PREVIEW && !changes.isEmpty()
                    || operation != Operation.APPLY && operation != Operation.PREVIEW && operation != Operation.VERIFY && operation != Operation.COMMAND && !sources.isEmpty())
                throw new IllegalArgumentException("Unexpected workspace transaction");
            if ((operation == Operation.READ_RANGE || operation == Operation.STRUCTURE || operation == Operation.SEARCH || operation == Operation.FOCUS || operation == Operation.REVEAL
                    || operation == Operation.COMMANDS || operation == Operation.COMMAND || operation == Operation.INSPECT)
                    != (target != null)) throw new IllegalArgumentException("Unexpected document target");
            if (operation != Operation.READ_RANGE && operation != Operation.STRUCTURE && operation != Operation.SEARCH
                    && operation != Operation.REVEAL && operation != Operation.COMMAND && operation != Operation.INSPECT && (start != 0 || end != 0))
                throw new IllegalArgumentException("Unexpected range");
            if (operation == Operation.READ_RANGE && (end < start || end - start > DocumentSlice.MAX_TEXT_LENGTH)
                    || operation == Operation.STRUCTURE && (end < 1 || end > DocumentStructure.MAX_PARAGRAPHS))
                throw new IllegalArgumentException("Read budget");
            if ((operation == Operation.SEARCH || operation == Operation.COMMAND || operation == Operation.INSPECT) != !query.isEmpty()
                    || operation == Operation.SEARCH && (end < 1 || end > 128)
                    || operation == Operation.REVEAL && end != 0 || operation == Operation.COMMAND && end < start)
                throw new IllegalArgumentException("Invalid search or navigation arguments");
            if (operation == Operation.INSPECT) {
                WorkspaceNative.Inspection.valueOf(query);
                if (end < start) throw new IllegalArgumentException("Invalid inspection range");
            }
            if ((operation == Operation.APPLY || operation == Operation.PREVIEW) && changes.isEmpty()
                    || operation == Operation.VERIFY && sources.isEmpty()
                    || (operation == Operation.UNDO) != !transactionId.isEmpty())
                throw new IllegalArgumentException("Invalid transaction");
            var ids = new HashSet<String>();
            for (var change : changes) if (!ids.add(change.target().id()))
                throw new IllegalArgumentException("Duplicate target");
            long textLength = 0;
            for (var change : changes) for (var edit : change.text()) textLength += edit.text().length();
            if (textLength > 262144) throw new IllegalArgumentException("Edit payload budget");
        }

        public Set<String> requiredPermissions() {
            var result = new HashSet<String>();
            result.add(READ);
            if (operation == Operation.READ_RANGE || operation == Operation.SEARCH) result.add("document.read");
            if (operation == Operation.STRUCTURE) result.add("document.structure");
            if (operation == Operation.INSPECT) {
                result.add("document.read");
                result.add(WorkspaceNative.Inspection.valueOf(query).grant());
            }
            if (operation == Operation.FOCUS || operation == Operation.REVEAL) result.add("workspace.tabs");
            if (operation == Operation.COMMANDS || operation == Operation.COMMAND) result.add("host.commands.automation");
            if (operation == Operation.APPLY || operation == Operation.PREVIEW || operation == Operation.UNDO) {
                result.add(EDIT);
                result.add("document.edit");
                if (changes.stream().anyMatch(change -> !change.paragraphs().isEmpty() || change.heading() != null))
                    result.add("document.paragraphs");
                for (var change : changes) if (change.nativeEdit() != null)
                    result.addAll(change.nativeEdit().requiredPermissions(change.target()));
            }
            return Set.copyOf(result);
        }
    }

    public record Match(int start, int end) {
        public Match {
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid match");
        }
    }

    public record Command(String id, String label, boolean enabled) {
        public Command {
            V2Checks.text(id, 512); V2Checks.text(label, 1024);
        }
    }

    public record Result(List<OpenDocument> documents, DocumentSlice slice, DocumentStructure structure,
            String transactionId, List<Match> matches, List<Command> commands, com.google.gson.JsonElement detail) {
        public Result(List<OpenDocument> documents, DocumentSlice slice, DocumentStructure structure, String transactionId,
                List<Match> matches, List<Command> commands) {
            this(documents, slice, structure, transactionId, matches, commands, null);
        }
        public Result(List<OpenDocument> documents, DocumentSlice slice, DocumentStructure structure, String transactionId) {
            this(documents, slice, structure, transactionId, List.of(), List.of());
        }
        public Result(List<OpenDocument> documents, DocumentSlice slice, DocumentStructure structure,
                String transactionId, List<Match> matches) {
            this(documents, slice, structure, transactionId, matches, List.of());
        }
        @Override public com.google.gson.JsonElement detail() { return detail == null ? null : detail.deepCopy(); }
        public Result {
            commands = List.copyOf(commands);
            if (detail != null && detail.isJsonNull()) detail = null;
            if (detail != null) {
                detail = detail.deepCopy();
                if (detail.toString().length() > 262144) throw new IllegalArgumentException("Inspection budget");
            }
            if (commands.size() > 256) throw new IllegalArgumentException("Command budget");
            documents = List.copyOf(documents);
            matches = List.copyOf(matches);
            if (matches.size() > 128) throw new IllegalArgumentException("Match budget");
            if (documents.size() > 256) throw new IllegalArgumentException("Document budget");
            V2Checks.text(transactionId, 128);
        }
    }
}
