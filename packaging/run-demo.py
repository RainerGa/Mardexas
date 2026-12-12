#!/usr/bin/env python3
"""Launch a real external JPMS consumer on Linux, Windows or macOS after build-library.sh."""
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET


def command(project, arguments, java_home=None):
    project = Path(project)
    arguments = list(arguments)
    entry = 'IntegrationDemo'
    if '--plugin-hosts' in arguments:
        arguments.remove('--plugin-hosts')
        entry = 'PluginHostDemo'
    inputs = project / 'editor/target/library-input'
    modules = sorted(inputs.glob('*.jar'))
    for directory in ('editor', 'integration-demos'):
        pom = ET.parse(project / directory / 'pom.xml').getroot()
        artifact, version = (pom.findtext('{*}' + name) for name in ('artifactId', 'version'))
        jar = project / directory / 'target' / f'{artifact}-{version}.jar'
        if not jar.is_file():
            raise ValueError(f'Build the current thin JAR first: {jar}')
        modules.append(jar)
    if not any(path.name.startswith('javafx-controls-') for path in modules):
        raise ValueError('Missing JavaFX runtime: run packaging/build-library.sh first')
    java = str(Path(java_home) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if java_home else 'java'
    return [java, '--enable-native-access=javafx.graphics', '--module-path', os.pathsep.join(map(str, modules)),
            '--module', 'mardexas.integration.demos/de.richmarkdown.demo.' + entry, *arguments]


if __name__ == '__main__':
    try:
        result = subprocess.run(command(Path(__file__).resolve().parent.parent, sys.argv[1:], os.environ.get('JAVA_HOME')), check=False)
        sys.exit(result.returncode)
    except (OSError, ValueError) as error:
        sys.exit(str(error))
