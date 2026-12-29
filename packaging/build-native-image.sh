#!/usr/bin/env bash
set -euo pipefail

if [[ $# -gt 1 || ( $# -eq 1 && "$1" != --preflight ) ]]; then
    echo "Usage: bash packaging/build-native-image.sh [--preflight]" >&2
    exit 2
fi

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JAVAFX_PLATFORM="${JAVAFX_PLATFORM:?Set JAVAFX_PLATFORM to linux or win}"
APP_POM_VERSION="$(sed -n 's/^[[:space:]]*<version>\([^<]*\)<\/version>[[:space:]]*$/\1/p' "$PROJECT_DIR/editor/pom.xml" | head -n1)"
APP_VERSION="${APP_VERSION:-$APP_POM_VERSION}"
APP_JAR="RichMarkDownEditor-$APP_POM_VERSION.jar"
NATIVE_WORK_DIR="${NATIVE_WORK_DIR:-$PROJECT_DIR/editor/target/native-image}"
mkdir -p "$NATIVE_WORK_DIR"
NATIVE_WORK_DIR="$(cd "$NATIVE_WORK_DIR" && pwd)"
BUILD_ROOT="$NATIVE_WORK_DIR/build"
BUILD_DIRECTORY="-Dmardexas.build.directory=$BUILD_ROOT/"'${project.artifactId}'
INPUT_DIR="$NATIVE_WORK_DIR/input"
FINAL_OUTPUT_DIR="$PROJECT_DIR/dist/native/$JAVAFX_PLATFORM"
OUTPUT_DIR="$NATIVE_WORK_DIR/output/$JAVAFX_PLATFORM"
NATIVE_IMAGE_CONFIG_DIR="$PROJECT_DIR/packaging/native-image/$JAVAFX_PLATFORM"
CHECK_DIR="$NATIVE_WORK_DIR/check/$JAVAFX_PLATFORM"
NATIVE_IMAGE_CONFIG_DIRS="$NATIVE_IMAGE_CONFIG_DIR,$PROJECT_DIR/packaging/native-image/common"
NATIVE_IMAGE=""

case "$JAVAFX_PLATFORM" in
    linux)
        if [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
            echo "A Linux Native Image must be built on a Linux host." >&2
            exit 2
        fi
        OUTPUT_NAME="Mardexas"
        NATIVE_IMAGE_CONFIG_DIRS="$NATIVE_IMAGE_CONFIG_DIRS,$PROJECT_DIR/packaging/native-image/linux-sw"
        ;;
    win)
        if [[ "$(uname -s)" != MINGW* && "$(uname -s)" != MSYS* && "${OS:-}" != Windows_NT ]]; then
            echo "A Windows Native Image must be built on a Windows host." >&2
            exit 2
        fi
        OUTPUT_NAME="Mardexas"
        ;;
    *)
        echo "Unsupported GraalVM platform: $JAVAFX_PLATFORM (expected linux or win)." >&2
        exit 2
        ;;
esac

if [[ -z "$APP_POM_VERSION" || "$APP_VERSION" != "$APP_POM_VERSION" ]]; then
    echo "APP_VERSION ($APP_VERSION) must match editor/pom.xml version ($APP_POM_VERSION)." >&2
    exit 2
fi

if [[ ! -f "$NATIVE_IMAGE_CONFIG_DIR/reachability-metadata.json" ]]; then
    echo "Verified Native Image reachability metadata is missing for $JAVAFX_PLATFORM." >&2
    exit 2
fi
if [[ "$JAVAFX_PLATFORM" == linux && ! -f "$PROJECT_DIR/packaging/native-image/linux-sw/reachability-metadata.json" ]]; then
    echo "Verified Linux software-renderer metadata is missing." >&2
    exit 2
fi

find_native_image_in_home() {
    local home="$1"
    local candidate

    [[ -n "$home" ]] || return 1
    if command -v cygpath >/dev/null 2>&1; then
        home="$(cygpath -u "$home")"
    fi

    for candidate in \
        "$home/bin/native-image" \
        "$home/bin/native-image.cmd" \
        "$home/bin/native-image.exe"; do
        if [[ -f "$candidate" ]]; then
            NATIVE_IMAGE="$candidate"
            return 0
        fi
    done
    return 1
}

if ! find_native_image_in_home "${GRAALVM_HOME:-}" \
        && ! find_native_image_in_home "${JAVA_HOME:-}" \
        && command -v native-image >/dev/null 2>&1; then
    NATIVE_IMAGE="$(command -v native-image)"
elif [[ -z "$NATIVE_IMAGE" ]] && command -v native-image.cmd >/dev/null 2>&1; then
    NATIVE_IMAGE="$(command -v native-image.cmd)"
fi

if [[ -z "$NATIVE_IMAGE" ]]; then
    echo "native-image was not found. Install GraalVM 25 with Native Image support." >&2
    exit 1
fi

if ! NATIVE_VERSION=$("$NATIVE_IMAGE" --version 2>&1) || [[ "$NATIVE_VERSION" != *native-image* ]]; then
    echo "The selected native-image command is not a GraalVM Native Image installation." >&2
    exit 1
fi

JAVA_HOME="$(cd "$(dirname "$NATIVE_IMAGE")/.." && pwd)"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

# Fail before the expensive GUI trace/compiler if the native linker lacks zlib.
NATIVE_LIBRARY_OPTIONS=()
LINK_LIBRARY_OPTIONS=()
PROBE_LIBRARY_OPTIONS=()
if [[ -n "${NATIVE_LIBRARY_DIR:-}" ]]; then
    NATIVE_LIBRARY_DIR="$(cd "$NATIVE_LIBRARY_DIR" && pwd)"
    if [[ "$NATIVE_LIBRARY_DIR" == *,* ]]; then
        echo "NATIVE_LIBRARY_DIR must not contain a comma." >&2
        exit 1
    fi
    NATIVE_LIBRARY_OPTIONS+=("-H:CLibraryPath=$NATIVE_LIBRARY_DIR")
    LINK_LIBRARY_OPTIONS+=("-L$NATIVE_LIBRARY_DIR")
    PROBE_LIBRARY_OPTIONS+=(--c-library-path "$NATIVE_LIBRARY_DIR")
fi
if [[ "$JAVAFX_PLATFORM" == linux ]]; then
    LINK_CHECK="$(mktemp -d)"
    if ! env -u LIBRARY_PATH cc "${LINK_LIBRARY_OPTIONS[@]}" -x c - -lz -o "$LINK_CHECK/check" <<< 'int main(void) { return 0; }'; then
        rm -rf "$LINK_CHECK"
        echo "Linux Native Image requires a C compiler and zlib development files (libz-dev)." >&2
        exit 1
    fi
    rm -rf "$LINK_CHECK"
fi

if [[ ! "$NATIVE_VERSION" =~ native-image[[:space:]]25([.[:space:]]|$) ]]; then
    echo "Expected GraalVM Native Image 25, found: $NATIVE_VERSION" >&2
    exit 1
fi
for tool in mvn python3 java javac jlink; do
    command -v "$tool" >/dev/null || { echo "Missing required tool: $tool" >&2; exit 1; }
done
if [[ "$NATIVE_WORK_DIR" == *,* || "$PROJECT_DIR" == *,* ]]; then
    echo "Native Image configuration directory paths must not contain commas." >&2
    exit 1
fi
if [[ ! -f "$PROJECT_DIR/rich-text-area/rta/pom.xml" ]]; then
    echo "Initialize the rich-text-area submodule before building." >&2
    exit 1
fi
if [[ "$JAVAFX_PLATFORM" == linux ]]; then
    for tool in xvfb-run Xvfb xauth; do
        command -v "$tool" >/dev/null || { echo "Missing Linux GUI tool: $tool" >&2; exit 1; }
    done
    export GDK_BACKEND=x11
    bash "$PROJECT_DIR/packaging/check-linux-sandbox.sh"
fi
IFS=, read -ra CONFIG_DIRS <<< "$NATIVE_IMAGE_CONFIG_DIRS"
python3 - "$NATIVE_WORK_DIR" "${CONFIG_DIRS[@]}" <<'PY'
import json, pathlib, sys, tempfile
for directory in sys.argv[2:]:
    path = pathlib.Path(directory) / 'reachability-metadata.json'
    if not json.loads(path.read_text(encoding="utf-8")):
        raise SystemExit(f"Empty Native Image metadata: {path}")
with tempfile.TemporaryDirectory(dir=sys.argv[1]) as work:
    directory = pathlib.Path(work)
    try:
        (directory / 'link').symlink_to(directory, target_is_directory=True)
    except OSError as error:
        raise SystemExit(f"Native plugin check requires directory symlinks. Set NATIVE_WORK_DIR to a local filesystem: {error}")
PY
echo "Native preflight OK: $JAVAFX_PLATFORM, $JAVA_HOME, $NATIVE_WORK_DIR"
if [[ "${1:-}" == --preflight ]]; then exit 0; fi

cd "$PROJECT_DIR"
mvn --batch-mode --no-transfer-progress \
    "$BUILD_DIRECTORY" -Dmaven.test.skip=true -Djacoco.skip=true \
    -pl editor -am install

rm -rf "$INPUT_DIR"
mkdir -p "$INPUT_DIR" "$OUTPUT_DIR"
cp "$BUILD_ROOT/RichMarkDownEditor/$APP_JAR" "$INPUT_DIR/"
python3 "$PROJECT_DIR/packaging/audit-icons.py" --jar "$INPUT_DIR/$APP_JAR"

mvn --batch-mode --no-transfer-progress \
    -f "$PROJECT_DIR/editor/pom.xml" "$BUILD_DIRECTORY" \
    -DincludeScope=runtime \
    -DoutputDirectory="$INPUT_DIR" \
    dependency:copy-dependencies

python3 "$PROJECT_DIR/packaging/audit-emoji.py" --input-dir "$INPUT_DIR"

# A successful target-host trace is mandatory, including a real rendered GUI.
JAVA_COMMAND="$(dirname "$NATIVE_IMAGE")/java"
[[ -f "$JAVA_COMMAND.exe" ]] && JAVA_COMMAND="$JAVA_COMMAND.exe"
python3 "$PROJECT_DIR/packaging/verify-package.py" trace \
    --java "$JAVA_COMMAND" --input-dir "$INPUT_DIR" \
    --output-dir "$CHECK_DIR" --platform "$JAVAFX_PLATFORM"
python3 "$PROJECT_DIR/packaging/native-metadata.py" "$JAVAFX_PLATFORM" \
    "$INPUT_DIR" "$CHECK_DIR/backend/reachability-metadata.json"
NATIVE_IMAGE_CONFIG_DIRS="$NATIVE_IMAGE_CONFIG_DIRS,$CHECK_DIR/backend,$CHECK_DIR/trace-default,$CHECK_DIR/trace-sw,$CHECK_DIR/trace-startup-default,$CHECK_DIR/trace-startup-sw"
# MSYS shell paths must be native Windows paths inside Java option values.
if command -v cygpath >/dev/null 2>&1; then
    INPUT_DIR="$(cygpath -m "$INPUT_DIR")"
    NATIVE_IMAGE_CONFIG_DIRS="$(python3 -c 'import sys; print(",".join(__import__("subprocess").check_output(["cygpath", "-m", p], text=True).strip() for p in sys.argv[1].split(",")))' "$NATIVE_IMAGE_CONFIG_DIRS")"
fi

rm -rf "$OUTPUT_DIR"
mkdir -p "$OUTPUT_DIR"
# Resolve and link the companion before committing time to the desktop compiler.
python3 "$PROJECT_DIR/packaging/build-native-plugin-runner.py" \
    --java-home "$JAVA_HOME" --input "$INPUT_DIR" --output "$OUTPUT_DIR/plugin-runner"
# Enumerate JARs so the Native Image driver discovers their embedded metadata.
MODULE_PATH="$(python3 -c 'import os,pathlib,sys; print(os.pathsep.join(map(str,sorted(pathlib.Path(sys.argv[1]).glob("*.jar")))))' "$INPUT_DIR")"
"$NATIVE_IMAGE" -J-Xmx4g --parallelism=2 \
    "${NATIVE_LIBRARY_OPTIONS[@]}" \
    --module-path "$MODULE_PATH" \
    --module RichMarkDownEditor/de.richmarkdown.Launcher \
    --add-exports=com.gluonhq.richtextarea/com.gluonhq.richtextarea.viewmodel=RichMarkDownEditor \
    --enable-url-protocols=http,https \
    -H:IncludeLocales=de,de-DE,de-AT,de-CH,de-LI,de-LU,de-IT,en,en-US,en-GB,fr,fr-FR,fr-CA,es,es-ES,es-MX,pt-BR,ja,ja-JP,zh-CN,it,it-IT,ko,ko-KR,nl,nl-NL \
    -march=compatibility \
    --exact-reachability-metadata \
    --enable-native-access=javafx.graphics \
    -H:ConfigurationFileDirectories="$NATIVE_IMAGE_CONFIG_DIRS" \
    --no-fallback \
    -o "$OUTPUT_DIR/$OUTPUT_NAME"

cp "$PROJECT_DIR/LICENSE" "$OUTPUT_DIR/Mardexas-GPL-3.0.txt"
cp "$PROJECT_DIR/rich-text-area/LICENSE" "$OUTPUT_DIR/RichTextArea-GPL-3.0.txt"
cp "$PROJECT_DIR/editor/src/main/resources/de/richmarkdown/ui/icons/tabler/LICENSE" "$OUTPUT_DIR/Tabler-Icons-MIT.txt"
cp "$PROJECT_DIR/emoji-noto/src/main/resources/com/gluonhq/emoji/noto/"*.txt "$OUTPUT_DIR/"
cp "$PROJECT_DIR/packaging/licenses/gson-2.14.0/LICENSE" "$OUTPUT_DIR/Gson-Apache-2.0.txt"
cp "$PROJECT_DIR/packaging/licenses/error-prone-annotations-2.48.0/LICENSE" "$OUTPUT_DIR/ErrorProneAnnotations-Apache-2.0.txt"
cp "$PROJECT_DIR/THIRD-PARTY-NOTICES.md" "$OUTPUT_DIR/"
python3 "$PROJECT_DIR/packaging/copy-runtime-notices.py" "$JAVA_HOME" "$OUTPUT_DIR" --javafx-platform "$JAVAFX_PLATFORM"

EXECUTABLE="$OUTPUT_DIR/$OUTPUT_NAME"
[[ "$JAVAFX_PLATFORM" == win ]] && EXECUTABLE="$EXECUTABLE.exe"
python3 "$PROJECT_DIR/packaging/verify-package.py" native \
    --input-dir "$INPUT_DIR" --output-dir "$CHECK_DIR" \
    --platform "$JAVAFX_PLATFORM" --executable "$EXECUTABLE"

if [[ "$JAVAFX_PLATFORM" == linux || "$JAVAFX_PLATFORM" == win ]]; then
    python3 "$PROJECT_DIR/packaging/verify-native-plugin-runner.py" \
        --java-home "$JAVA_HOME" --executable "$EXECUTABLE" "${PROBE_LIBRARY_OPTIONS[@]}"
fi

# Publish only a complete verified build, with no libraries from an older JDK.
rm -rf "$FINAL_OUTPUT_DIR"
mkdir -p "$FINAL_OUTPUT_DIR"
cp -R "$OUTPUT_DIR/." "$FINAL_OUTPUT_DIR/"
echo "Native build verified: $FINAL_OUTPUT_DIR (reports: $CHECK_DIR)"
