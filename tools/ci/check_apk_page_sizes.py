#!/usr/bin/env python3
"""Check 16 KiB ZIP and 64-bit native ELF alignment in an actual BikePart APK."""
import argparse
import struct
import subprocess
import sys
import zipfile

PAGE_SIZE = 16 * 1024
ELF_HEADER = struct.Struct('<16sHHIQQQIHHHHHH')
PROGRAM_HEADER = struct.Struct('<IIQQQQQQ')
MACHINES = {'arm64-v8a': 183, 'x86_64': 62}
LEGACY_ABIS = {'armeabi-v7a', 'x86'}


class PageSizeError(ValueError):
    pass


def require(condition, name, message):
    if not condition:
        raise PageSizeError(f'{name}: {message}')


def check_elf64(data, name, machine):
    """Inspect every loadable segment, not only the first or ELF file alignment."""
    require(len(data) >= ELF_HEADER.size, name, 'Truncated ELF header')
    ident, kind, arch, version, _, phoff, _, _, ehsize, phsize, phcount, *_ = ELF_HEADER.unpack_from(data)
    require(ident[:7] == b'\x7fELF\x02\x01\x01' and kind == 3 and arch == machine and version == 1,
            name, 'Expected a matching little-endian ELF64 shared library')
    require(ehsize == ELF_HEADER.size and phsize == PROGRAM_HEADER.size and phcount > 0
            and phoff >= ehsize and phoff + phcount * phsize <= len(data),
            name, 'Invalid or truncated program-header table')
    loads = 0
    for index in range(phcount):
        kind, _, offset, address, _, file_size, memory_size, alignment = PROGRAM_HEADER.unpack_from(
            data, phoff + index * phsize)
        if kind != 1:  # PT_LOAD
            continue
        loads += 1
        require(alignment >= PAGE_SIZE and alignment & (alignment - 1) == 0,
                name, f'PT_LOAD alignment {alignment} is below 16 KiB or not a power of two')
        require(offset % alignment == address % alignment,
                name, 'PT_LOAD file offset and virtual address are not congruent')
        require(file_size <= memory_size and offset + file_size <= len(data),
                name, 'PT_LOAD file range is invalid')
    require(loads > 0, name, 'No loadable segments')


def check_native_elfs(archive):
    """Read APK entries without extracting or executing any native code."""
    count = 0
    names = set()
    for entry in archive.infolist():
        parts = entry.filename.split('/')
        if len(parts) != 3 or parts[0] != 'lib' or not parts[2].endswith('.so'):
            continue
        name, abi = entry.filename, parts[1]
        require(name not in names, name, 'Duplicate native library entry')
        names.add(name)
        if abi in LEGACY_ABIS:
            continue
        require(abi in MACHINES, name, 'Unknown native ABI; review page-size support')
        check_elf64(archive.read(entry), name, MACHINES[abi])
        count += 1
    require(count > 0, 'APK', 'Expected BikePart 64-bit native libraries')
    return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk')
    parser.add_argument('zipalign', help='Android Build Tools zipalign path')
    args = parser.parse_args()
    try:
        # Official zipalign verifies the position of uncompressed native files.
        subprocess.run([args.zipalign, '-c', '-P', '16', '4', args.apk], check=True)
        with zipfile.ZipFile(args.apk) as archive:
            count = check_native_elfs(archive)
    except (PageSizeError, OSError, subprocess.CalledProcessError, zipfile.BadZipFile) as error:
        print(f'APK page-size check failed: {error}', file=sys.stderr)
        return 1
    print(f'APK ZIP alignment and {count} 64-bit ELF libraries verified for 16 KiB pages')
    return 0


if __name__ == '__main__':
    sys.exit(main())
