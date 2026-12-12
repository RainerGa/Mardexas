/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import de.richmarkdown.plugins.PluginResources;
import java.io.IOException;
import java.util.ArrayList;

/** Exact revision 7 objects, decoded through validating SDK constructors. */
final class PluginResourceWire {
    private PluginResourceWire() { }
    static de.richmarkdown.plugins.PluginStreamExport.Write write(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "documentId", "revision", "exportId", "offset", "data");
        return new de.richmarkdown.plugins.PluginStreamExport.Write(PluginWire.string(object.get("documentId")),
                PluginWire.revision(object.get("revision")), PluginWire.string(object.get("exportId")),
                PluginWire.index(object.get("offset")), PluginWire.string(object.get("data")));
    }
    static de.richmarkdown.plugins.PluginStreamExport.Result result(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "length", "sha256");
        return new de.richmarkdown.plugins.PluginStreamExport.Result(PluginWire.index(object.get("length")), PluginWire.string(object.get("sha256")));
    }
    static PluginResources.Export export(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "source", "exportId", "resources");
        return new PluginResources.Export(PluginModelWire.fieldRequest(object.get("source")), PluginWire.string(object.get("exportId")), resources(object.get("resources")));
    }
    static java.util.List<PluginResources.Resource> resources(JsonElement value) throws IOException {
        var array = value.getAsJsonArray();
        if (array.size() > 512) throw new IOException("Resource count exceeded");
        var resources = new ArrayList<PluginResources.Resource>();
        for (var item : array) {
            var resource = item.getAsJsonObject(); PluginWire.fields(resource, "id", "runIndex", "mediaType", "length", "reference");
            resources.add(new PluginResources.Resource(PluginWire.string(resource.get("id")), PluginWire.index(resource.get("runIndex")),
                    PluginWire.string(resource.get("mediaType")), PluginWire.index(resource.get("length")),
                    resource.get("reference").isJsonNull() ? null : PluginWire.string(resource.get("reference"))));
        }
        return java.util.List.copyOf(resources);
    }
    static PluginResources.Read read(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "documentId", "revision", "exportId", "resourceId", "offset", "length");
        return new PluginResources.Read(PluginWire.string(object.get("documentId")), PluginWire.revision(object.get("revision")),
                PluginWire.string(object.get("exportId")), PluginWire.string(object.get("resourceId")),
                PluginWire.index(object.get("offset")), PluginWire.index(object.get("length")));
    }
    static PluginResources.Chunk chunk(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); PluginWire.fields(object, "request", "totalLength", "mediaType", "data");
        return new PluginResources.Chunk(read(object.get("request")), PluginWire.index(object.get("totalLength")),
                PluginWire.string(object.get("mediaType")), PluginWire.string(object.get("data")));
    }
}
