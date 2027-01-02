import io
import struct
import unittest
import zipfile

from check_apk_page_sizes import PageSizeError, check_native_elfs, check_elf64


def elf64(alignment=16384, offset=0, address=0, machine=183):
    # ELF64 header and one PT_LOAD program header. No executable code needed.
    ident = b'\x7fELF\x02\x01\x01' + b'\0' * 9
    header = struct.pack('<16sHHIQQQIHHHHHH', ident, 3, machine, 1,
                         0, 64, 0, 0, 64, 56, 1, 0, 0, 0)
    program = struct.pack('<IIQQQQQQ', 1, 5, offset, address, address,
                          0, 0, alignment)
    return header + program


def apk(entries):
    data = io.BytesIO()
    with zipfile.ZipFile(data, 'w') as archive:
        for name, content in entries:
            archive.writestr(name, content)
    data.seek(0)
    return zipfile.ZipFile(data)


class ApkPageSizesTest(unittest.TestCase):
    def test_aligned_native_libraries_pass(self):
        with apk([('lib/arm64-v8a/a.so', elf64()),
                  ('lib/x86_64/a.so', elf64(machine=62)),
                  ('lib/armeabi-v7a/a.so', b'32-bit fixture')]) as archive:
            self.assertEqual(check_native_elfs(archive), 2)

    def test_four_kib_load_segment_fails(self):
        with self.assertRaisesRegex(PageSizeError, '16 KiB'):
            check_elf64(elf64(alignment=4096), 'lib/arm64-v8a/b.so', 183)

    def test_misaligned_load_segment_fails(self):
        with self.assertRaisesRegex(PageSizeError, 'congruent'):
            check_elf64(elf64(offset=4096), 'lib/arm64-v8a/b.so', 183)

    def test_malformed_or_wrong_architecture_fails(self):
        for content in (b'not ELF', elf64()[:-1], elf64(machine=62)):
            with self.subTest(content=content):
                with self.assertRaises(PageSizeError):
                    check_elf64(content, 'lib/arm64-v8a/b.so', 183)

    def test_no_64_bit_native_libraries_fails_for_bikepart(self):
        with apk([('lib/armeabi-v7a/a.so', b'32-bit fixture')]) as archive:
            with self.assertRaisesRegex(PageSizeError, '64-bit'):
                check_native_elfs(archive)
