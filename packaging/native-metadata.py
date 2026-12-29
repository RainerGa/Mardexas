#!/usr/bin/env python3
"""Supplement target-host traces with JavaFX's platform backends and JavaFX platform resources.

Font factories, native callbacks and optional GPU pipelines are loaded by name.
Traces on virtual CI displays alone cannot cover every hardware backend.
"""
import argparse
import json
from pathlib import Path
import zipfile


BACKENDS = {
    "linux": ("com/sun/glass/ui/gtk/", "com/sun/javafx/font/freetype/", "com/sun/prism/es2/"),
    "win": ("com/sun/glass/ui/win/", "com/sun/javafx/font/directwrite/", "com/sun/prism/d3d/"),
}

# JavaFX's Marlin renderer uses memory-segment VarHandles. Native Image's
# method-handle substitutions query these accessors even when the JVM agent
# records only the intrinsic access, so include their reflective members.
SEGMENT_TYPES = ('Booleans', 'Bytes', 'Chars', 'CharsAligned', 'Doubles',
                 'DoublesAligned', 'Floats', 'FloatsAligned', 'Ints',
                 'IntsAligned', 'Longs', 'LongsAligned', 'Shorts', 'ShortsAligned')


def plugin_metadata(input_dir):
    """Only trusted SDK DTOs use Gson reflection; never register plugin implementations."""
    reflection = []
    for jar in sorted(Path(input_dir).glob('plugin-sdk*.jar')):
        with zipfile.ZipFile(jar) as archive:
            for name in sorted(archive.namelist()):
                if name.startswith('de/richmarkdown/plugins/') and name.endswith('.class'):
                    reflection.append({'type': name[:-6].replace('/', '.'),
                                       'allDeclaredConstructors': True, 'allDeclaredMethods': True,
                                       'allDeclaredFields': True})
    if reflection:
        # Gson traverses the superclass of each DTO record, even though
        # java.lang.Record declares no serializable instance fields.
        reflection.append({'type': 'java.lang.Record', 'allDeclaredFields': True})
    return {'reflection': reflection, 'resources': ([{'glob': 'de/richmarkdown/plugins/runtime/native/' + name}
                       for name in ('libmardexas-sandbox.so', 'mardexas-sandbox.dll', 'mardexas-sandbox.exe')]
                      if any(Path(input_dir).glob('plugin-runtime*.jar')) else [])}


def metadata(input_dir, platform):
    if platform not in BACKENDS:
        raise ValueError(f"Unsupported GraalVM platform: {platform} (expected linux or win)")
    reflection, resources = {}, {}
    for jar in sorted(Path(input_dir).glob("*.jar")):
        if jar.name.startswith("javafx-graphics-"):
            module = "javafx.graphics"
        elif jar.name.startswith("javafx-controls-"):
            module = "javafx.controls"
        elif jar.name.startswith("javafx-base-"):
            module = "javafx.base"
        elif jar.name.startswith("RichMarkDownEditor-"):
            module = "RichMarkDownEditor"
        elif jar.name.startswith("rich-text-area-"):
            module = "com.gluonhq.richtextarea"
        elif jar.name.startswith(("plugin-sdk-", "plugin-runtime-", "gson-", "error_prone_annotations-")):
            # SDK DTO/guard metadata is registered below. Gson code is reached
            # normally; error-prone annotations have no runtime lookup.
            continue
        elif jar.name.startswith("emoji-noto-"):
            module = "com.gluonhq.emoji"
        else:
            raise ValueError(f"Unknown runtime module: {jar.name}")
        # The library JAR owns editor, RichTextArea and emoji registrations.
        if module in ("RichMarkDownEditor", "com.gluonhq.richtextarea", "com.gluonhq.emoji"):
            continue
        with zipfile.ZipFile(jar) as archive:
            for name in sorted(archive.namelist()):
                if name.endswith(".class"):
                    if module == "javafx.graphics" and name.startswith(BACKENDS[platform] + ("com/sun/prism/shader/",)):
                        kind = name[:-6].replace("/", ".")
                        reflection[kind] = {"type": kind, "jniAccessible": True,
                                            "allDeclaredConstructors": True, "allDeclaredMethods": True,
                                            "allDeclaredFields": True}
                    continue
                if not name.endswith("/") and not name.startswith("META-INF/"):
                    resources[(module, name)] = {"module": module, "glob": name}
                    if name.endswith(".css"):
                        # JavaFX probes a synthesized .bss URL before falling back
                        # to CSS. Exact metadata must also register this negative lookup.
                        binary = name[:-4] + ".bss"
                        resources[(module, binary)] = {"module": module, "glob": binary}
    if not reflection or not any("font" in name for name in reflection):
        raise ValueError(f"No {platform} JavaFX font backend in runtime input")
    for suffix in SEGMENT_TYPES:
        kind = 'java.lang.invoke.VarHandleSegmentAs' + suffix
        reflection[kind] = {'type': kind, 'allDeclaredMethods': True}
    # JUL probes localized bundles during JavaFX initialization, including
    # absent locale-specific variants before using the root bundle.
    resources[('java.logging', 'sun/util/logging/resources/**')] = {
        'module': 'java.logging', 'glob': 'sun/util/logging/resources/**'}
    # Preferences writes XML in a JVM shutdown hook. ServiceLoader's optional
    # provider lookup can happen after the agent has already written its trace.
    resources[('', 'META-INF/services/**')] = {'glob': 'META-INF/services/**'}
    plugins = plugin_metadata(input_dir)
    # The desktop image runs on the module path. The companion probe uses
    # the class path and keeps the unqualified entries from plugin_metadata.
    guards = [{'module': 'de.richmarkdown.plugins.runtime', **entry}
              for entry in plugins['resources']]
    return {"reflection": [*reflection.values(), *plugins['reflection']],
            "resources": [*resources.values(), *guards]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=BACKENDS)
    parser.add_argument("input_dir", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    data = metadata(args.input_dir, args.platform)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
    print(f"Target backend metadata: {len(data['reflection'])} types, {len(data['resources'])} resources")


if __name__ == "__main__":
    main()
