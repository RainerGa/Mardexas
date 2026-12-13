#!/usr/bin/env python3
"""Check the application entry point, resources and native libraries of executable JARs."""
import argparse
from pathlib import Path
import struct
import zipfile


REQUIRED_ENTRIES = {
    'META-INF/MANIFEST.MF',
    'de/richmarkdown/Launcher.class',
    'de/richmarkdown/RichMarkDownEditorApp.class',
    'de/richmarkdown/i18n/messages_en.properties',
    'de/richmarkdown/ui/app.css',
    'com/gluonhq/richtextarea/RichTextArea.class',
}


def verify_application(path):
    with zipfile.ZipFile(path) as archive:
        missing = REQUIRED_ENTRIES.difference(archive.namelist())
        if missing:
            raise ValueError(f'Missing application entries: {sorted(missing)}')
        manifest = archive.read('META-INF/MANIFEST.MF').decode('utf-8').splitlines()
        launchers = [line for line in manifest if line.startswith('Main-Class:')]
        if launchers != ['Main-Class: de.richmarkdown.Launcher']:
            raise ValueError('Unexpected Main-Class in executable JAR')


def machine(data, extension):
    if len(data) < 64:
        raise ValueError('Truncated native library header')
    if extension == '.so' and data[:5] == b'\x7fELF\x02' and data[5] in (1, 2):
        endian = '<' if data[5] == 1 else '>'
        return struct.unpack_from(endian + 'H', data, 18)[0]
    if extension == '.dll' and data[:2] == b'MZ':
        offset = struct.unpack_from('<I', data, 60)[0]
        if offset + 6 <= len(data) and data[offset:offset + 4] == b'PE\0\0':
            return struct.unpack_from('<H', data, offset + 4)[0]
    if extension == '.dylib' and data[:4] == b'\xcf\xfa\xed\xfe':
        return struct.unpack_from('<I', data, 4)[0]
    raise ValueError(f'Invalid or unsupported native library header: {extension}')


def verify(platform, path):
    extension, expected = {'linux': ('.so', 62), 'win': ('.dll', 0x8664),
                           'mac': ('.dylib', 0x1000007),
                           'mac-aarch64': ('.dylib', 0x100000c)}[platform]
    count = 0
    with zipfile.ZipFile(path) as archive:
        if any(Path(name).name == 'module-info.class' for name in archive.namelist()):
            raise ValueError('Executable classpath JAR must not contain module descriptors')
        for name in archive.namelist():
            suffix = Path(name).suffix
            if suffix in ('.so', '.dll', '.dylib'):
                count += 1
                if suffix != extension or machine(archive.read(name), suffix) != expected:
                    raise ValueError(f'Wrong native library for {platform}: {name}')
    if count == 0:
        raise ValueError('No native JavaFX libraries found')
    return count


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('platform', choices=('linux', 'win', 'mac', 'mac-aarch64'))
    parser.add_argument('jar', type=Path)
    args = parser.parse_args()
    verify_application(args.jar)
    print(f'Checked {verify(args.platform, args.jar)} native libraries for {args.platform}')
