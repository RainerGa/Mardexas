#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JAVAFX_PLATFORM="${JAVAFX_PLATFORM:?Set JAVAFX_PLATFORM to linux, win, mac, or mac-aarch64}"
APP_POM_VERSION="$(sed -n 's/^[[:space:]]*<version>\([^<]*\)<\/version>[[:space:]]*$/\1/p' "$PROJECT_DIR/editor/pom.xml" | head -n1)"
APP_VERSION="${APP_VERSION:-$APP_POM_VERSION}"
APP_JAR="RichMarkDownEditor-$APP_POM_VERSION.jar"
INPUT_DIR="$PROJECT_DIR/editor/target/jpackage-input"
OUTPUT_DIR="$PROJECT_DIR/dist/$JAVAFX_PLATFORM"
LICENSE_DIR="$PROJECT_DIR/editor/target/package-licenses"
JPACKAGE=""

case "$JAVAFX_PLATFORM" in
    linux) [[ "$(uname -s)" == Linux && "$(uname -m)" == x86_64 ]] || exit 2 ;;
    win) [[ "${OS:-}" == Windows_NT ]] || exit 2 ;;
    mac) [[ "$(uname -s)" == Darwin && "$(uname -m)" == x86_64 ]] || exit 2 ;;
    mac-aarch64) [[ "$(uname -s)" == Darwin && "$(uname -m)" == arm64 ]] || exit 2 ;;
    *)
        echo "Unsupported JavaFX platform: $JAVAFX_PLATFORM" >&2
        exit 2
        ;;
esac


if [[ -z "$APP_POM_VERSION" || "$APP_VERSION" != "$APP_POM_VERSION" ]]; then
    echo "APP_VERSION ($APP_VERSION) must match editor/pom.xml version ($APP_POM_VERSION)." >&2
    exit 2
fi

JAVA_HOME="${JAVA_HOME:?Set JAVA_HOME to the packaging JDK}"
if command -v cygpath >/dev/null 2>&1; then JAVA_HOME="$(cygpath -u "$JAVA_HOME")"; fi
JPACKAGE="$JAVA_HOME/bin/jpackage"
[[ -f "$JPACKAGE.exe" ]] && JPACKAGE="$JPACKAGE.exe"
[[ -x "$JPACKAGE" ]] || { echo "jpackage missing in JAVA_HOME: $JAVA_HOME" >&2; exit 2; }
# Child tools and Maven must resolve the same JDK as jpackage.
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

cd "$PROJECT_DIR"
mvn --batch-mode --no-transfer-progress \
    -Dmaven.test.skip=true -Djacoco.skip=true \
    -pl editor -am install

rm -rf "$INPUT_DIR"
rm -rf "$LICENSE_DIR"
mkdir -p "$INPUT_DIR" "$OUTPUT_DIR" "$LICENSE_DIR"
cp "$PROJECT_DIR/editor/target/$APP_JAR" "$INPUT_DIR/"
python3 "$PROJECT_DIR/packaging/audit-icons.py" --jar "$INPUT_DIR/$APP_JAR"
cp "$PROJECT_DIR/packaging/licenses/gson-2.14.0/LICENSE" "$LICENSE_DIR/Gson-Apache-2.0.txt"
cp "$PROJECT_DIR/packaging/licenses/error-prone-annotations-2.48.0/LICENSE" "$LICENSE_DIR/ErrorProneAnnotations-Apache-2.0.txt"
cp "$PROJECT_DIR/LICENSE" "$LICENSE_DIR/Mardexas-GPL-3.0.txt"
cp "$PROJECT_DIR/rich-text-area/LICENSE" "$LICENSE_DIR/RichTextArea-GPL-3.0.txt"
cp "$PROJECT_DIR/editor/src/main/resources/de/richmarkdown/ui/icons/tabler/LICENSE" "$LICENSE_DIR/Tabler-Icons-MIT.txt"
cp "$PROJECT_DIR/emoji-noto/src/main/resources/com/gluonhq/emoji/noto/"*.txt "$LICENSE_DIR/"
python3 "$PROJECT_DIR/packaging/copy-runtime-notices.py" "$JAVA_HOME" "$LICENSE_DIR" --javafx-platform "$JAVAFX_PLATFORM"

mvn --batch-mode --no-transfer-progress \
    -f "$PROJECT_DIR/editor/pom.xml" \
    -DincludeScope=runtime \
    -DoutputDirectory="$INPUT_DIR" \
    dependency:copy-dependencies

python3 "$PROJECT_DIR/packaging/audit-emoji.py" --input-dir "$INPUT_DIR"

rm -rf "$OUTPUT_DIR/Mardexas" "$OUTPUT_DIR/Mardexas.app"
JPACKAGE_ARGS=(
    --type app-image
    --name Mardexas
    --app-version "$APP_VERSION"
    --vendor RainerGa
    --description "Visual Markdown editor"
    # Keep bin/java: each isolated Java plugin uses this packaged runtime.
    --jlink-options "--strip-debug --no-man-pages --no-header-files"
    --module-path "$INPUT_DIR"
    --dest "$OUTPUT_DIR"
    --module RichMarkDownEditor/de.richmarkdown.Launcher
    --java-options "--enable-native-access=javafx.graphics"
    --java-options "--add-exports=com.gluonhq.richtextarea/com.gluonhq.richtextarea.viewmodel=RichMarkDownEditor"
)

case "$JAVAFX_PLATFORM" in
    mac|mac-aarch64)
        # Keep extra files outside the app bundle so jpackage can sign it.
        ;;
    *)
        JPACKAGE_ARGS+=(--app-content "$LICENSE_DIR")
        JPACKAGE_ARGS+=(--app-content "$PROJECT_DIR/THIRD-PARTY-NOTICES.md")
        ;;
esac

"$JPACKAGE" \
    "${JPACKAGE_ARGS[@]}"

RUNNER_DIR="$OUTPUT_DIR/Mardexas/lib/plugin-runner"
case "$JAVAFX_PLATFORM" in
    win) RUNNER_DIR="$OUTPUT_DIR/Mardexas/plugin-runner" ;;
    mac|mac-aarch64) RUNNER_DIR="$OUTPUT_DIR/Mardexas.app/Contents/app/plugin-runner" ;;
esac
python3 "$PROJECT_DIR/packaging/copy-plugin-runner.py" --input "$INPUT_DIR" --output "$RUNNER_DIR"

if [[ "$JAVAFX_PLATFORM" == linux || "$JAVAFX_PLATFORM" == win ]]; then
    RUNNER_JAVA="$OUTPUT_DIR/Mardexas/lib/runtime/bin/java"
    RUNNER_JAVAC="$JAVA_HOME/bin/javac"
    if [[ "$JAVAFX_PLATFORM" == win ]]; then
        RUNNER_JAVA="$OUTPUT_DIR/Mardexas/runtime/bin/java.exe"
        RUNNER_JAVAC="$JAVA_HOME/bin/javac.exe"
    fi
    python3 "$PROJECT_DIR/packaging/verify-plugin-runner.py" \
        --java "$RUNNER_JAVA" --javac "$RUNNER_JAVAC" --runner-dir "$RUNNER_DIR"
fi

case "$JAVAFX_PLATFORM" in
    mac|mac-aarch64)
        mkdir -p "$OUTPUT_DIR/Mardexas.app/Contents/Resources/licenses"
        cp -R "$LICENSE_DIR/." "$OUTPUT_DIR/Mardexas.app/Contents/Resources/licenses/"
        cp "$PROJECT_DIR/THIRD-PARTY-NOTICES.md" "$OUTPUT_DIR/Mardexas.app/Contents/Resources/licenses/"
        cp -R "$LICENSE_DIR/." "$OUTPUT_DIR/"
        cp "$PROJECT_DIR/THIRD-PARTY-NOTICES.md" "$OUTPUT_DIR/"
        ;;
esac

CHECK_DIR="$PROJECT_DIR/editor/target/portable-check/$JAVAFX_PLATFORM"
EXECUTABLE="$OUTPUT_DIR/Mardexas/bin/Mardexas"
case "$JAVAFX_PLATFORM" in
    win) EXECUTABLE="$OUTPUT_DIR/Mardexas/Mardexas.exe" ;;
    mac|mac-aarch64) EXECUTABLE="$OUTPUT_DIR/Mardexas.app/Contents/MacOS/Mardexas" ;;
esac
python3 "$PROJECT_DIR/packaging/verify-package.py" jvm --java "$JAVA_HOME/bin/java" \
    --input-dir "$INPUT_DIR" --output-dir "$CHECK_DIR" --platform "$JAVAFX_PLATFORM"
python3 "$PROJECT_DIR/packaging/verify-package.py" portable \
    --input-dir "$INPUT_DIR" --output-dir "$CHECK_DIR" --platform "$JAVAFX_PLATFORM" --executable "$EXECUTABLE"
