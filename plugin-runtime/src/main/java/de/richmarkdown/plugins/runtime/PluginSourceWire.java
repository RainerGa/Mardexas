/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import de.richmarkdown.plugins.PluginSourceExport;
import java.io.IOException;

/** Exact revision 10 wire objects, validated before admission. */
final class PluginSourceWire {
    private PluginSourceWire() { }
    static PluginSourceExport.Export export(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        PluginWire.fields(object, "documentId", "revision", "formatId", "exportId", "length", "sha256", "resources");
        return new PluginSourceExport.Export(PluginWire.string(object.get("documentId")), PluginWire.revision(object.get("revision")),
                PluginWire.string(object.get("formatId")), PluginWire.string(object.get("exportId")),
                PluginWire.index(object.get("length")), PluginWire.string(object.get("sha256")), PluginResourceWire.resources(object.get("resources")));
    }
    static PluginSourceExport.Read read(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        PluginWire.fields(object, "documentId", "revision", "exportId", "offset", "length");
        return new PluginSourceExport.Read(PluginWire.string(object.get("documentId")), PluginWire.revision(object.get("revision")),
                PluginWire.string(object.get("exportId")), PluginWire.index(object.get("offset")), PluginWire.index(object.get("length")));
    }
    static PluginSourceExport.Chunk chunk(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "request", "totalLength", "data");
        return new PluginSourceExport.Chunk(read(object.get("request")), PluginWire.index(object.get("totalLength")), PluginWire.string(object.get("data")));
    }
}
