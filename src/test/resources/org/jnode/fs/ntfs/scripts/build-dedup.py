#!/usr/bin/env python3
"""Builds ntfs-dedup.raw.gz and ntfs-dedup.sha256: a small NTFS volume with a made-up dedup chunk store.

Windows did not write this volume. The layouts follow what Windows Server 2025 writes, as described in the package
org.jnode.fs.ntfs.dedup, and NTFSDedupWindowsImageTest checks that reader against a volume that Windows did write. This
one adds cases that volume does not have: a file for each, named for its case, in readable/ if all of it can be read.

Needs Linux with ntfs-3g and setfattr, and FUSE. From this directory, in a container:

    docker run --rm --privileged -v "$PWD/..:/out" <image with ntfs-3g, attr and python3> python3 /out/scripts/build-dedup.py /out
"""
import gzip
import hashlib
import os
import struct
import subprocess
import sys
import tempfile
import uuid
import zlib

STORE = uuid.UUID('5d3c1a70-8f42-4e0b-9d61-c2a7b85e1f34')
FIRST_RECORD = 0x5000
CHUNK, STREAM_MAP = 1, 2
NONE, XPRESS = 0, 2


def crc64(data):
    """The NVMe CRC-64 with an initial value of 0 and the result inverted."""
    crc = 0
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = crc >> 1 ^ (0x9a6c9329ac4bc9b5 if crc & 1 else 0)
    return crc ^ 0xffffffffffffffff


def text(name, size):
    """Text that compresses, and that differs from one file and one offset to the next."""
    lines = ''.join('%s line %06d, as it was before deduplication\r\n' % (name, i) for i in range(size // 40 + 1))
    return lines.encode()[:size]


def random_bytes(seed, size):
    return b''.join(hashlib.sha256(b'%s %d' % (seed.encode(), i)).digest() for i in range(size // 32 + 1))[:size]


def xpress(data):
    """Compresses to plain LZ77 of [MS-XCA] 2.4, with the nearest earlier match of the last three bytes seen."""
    out = bytearray()
    seen = {}
    flags = flag_count = 0
    flags_at = nibble_at = -1
    position = 0

    def flag(bit):
        nonlocal flags, flag_count, flags_at
        if flag_count == 0:
            flags_at = len(out)
            out.extend(b'\0\0\0\0')
        flags |= bit << 31 - flag_count
        struct.pack_into('<I', out, flags_at, flags)
        flag_count = (flag_count + 1) % 32
        flags = flags if flag_count else 0

    while position < len(data):
        key = data[position:position + 3]
        match = seen.get(key, -1) if len(key) == 3 else -1
        distance = position - match
        if match < 0 or distance > 8192:
            flag(0)
            out.append(data[position])
            seen[key] = position
            position += 1
            continue
        length = 3
        while position + length < len(data) and data[position + length] == data[position + length - distance]:
            length += 1
        flag(1)
        rest = length - 3
        out += struct.pack('<H', distance - 1 << 3 | min(rest, 7))
        if rest >= 7:
            nibble = min(rest - 7, 15)
            if nibble_at < 0:
                nibble_at = len(out)
                out.append(nibble)
            else:
                out[nibble_at] |= nibble << 4
                nibble_at = -1
            if rest - 7 >= 15:
                if rest - 22 < 255:
                    out.append(rest - 22)
                elif rest < 0x10000:
                    out += b'\xff' + struct.pack('<H', rest)
                else:
                    out += b'\xff\0\0' + struct.pack('<I', rest)
        for i in range(position, position + length):
            seen[data[i:i + 3]] = i
        position += length
    return bytes(out)


class Container:
    def __init__(self, directory, container_id, generation=1, file_generation=None):
        self.directory, self.id, self.generation = directory, container_id, generation
        self.file_generation = file_generation or generation
        self.records = bytearray()
        self.redirections = {}
        self.next_id = 1

    def add(self, record_type, extra, payload, moved=False):
        """Adds a record, and returns the 16 bytes that locate it. If it moved, they have its old offset."""
        record_id = self.next_id
        self.next_id += 1
        offset = FIRST_RECORD + len(self.records)
        header = bytearray(struct.pack('<4sIIIHHIII', b'Ckhr', 0x01030301, record_id, len(payload), record_type, 0,
                                       8, 8, 8) + extra)
        struct.pack_into('<H', header, 0x12, len(header) + 16 - 0x30)
        header += struct.pack('<Q', crc64(payload))
        header += struct.pack('<Q', crc64(header))
        self.records += header + payload
        self.records += b'\xff' * (-len(self.records) % 512)
        if moved:
            self.redirections[record_id] = offset
            offset = FIRST_RECORD + 0x40
        return struct.pack('<4I', record_id, self.id, offset, self.generation)

    def write(self, store):
        head = struct.pack('<4sIIIII', b'Cthr', 0x01040401, 1, 0, self.id, self.file_generation)
        table = struct.pack('<4sIIIII', b'Rrtl', 0x01030301, len(self.redirections), 8, 0xffffffff, 0xffffffff)
        table += struct.pack('<Q', crc64(table))
        table += b''.join(struct.pack('<II', *item) for item in sorted(self.redirections.items()))
        pages = [head, head, head, table, table]
        path = os.path.join(store, self.directory, '%08x.%08x.ccc' % (self.id, self.file_generation))
        with open(path, 'wb') as file:
            file.write(b''.join(page.ljust(0x1000, b'\0') for page in pages) + self.records)


def chunk(container, data, compression=XPRESS, moved=False, damage=False):
    """Adds a chunk, and returns what a stream map says of it."""
    digest = hashlib.sha512(data).digest()[:32]
    payload = xpress(data) if compression == XPRESS else data
    if damage:
        payload = payload[:100] + bytes([payload[100] ^ 0xff]) + payload[101:]
    extra = struct.pack('<II', compression, 0) + digest
    return container.add(CHUNK, extra, payload, moved), len(data), digest, len(payload)


def file_range(container, chunks, start=0, moved=False):
    """Adds the stream map of a range, and returns the range's entry in the reparse point."""
    entries = b''
    end = start
    for location, size, digest, stored in chunks:
        end += size
        entries += location + struct.pack('<Q', end) + digest + struct.pack('<II', stored, 0)
    payload = b'Smap' + struct.pack('<I', 0x01040401) + entries
    # A placeholder: what Windows has here is not known, and nothing reads it
    digest = hashlib.sha512(payload).digest()[:16]
    location = container.add(STREAM_MAP, bytes(0x38 - 0x20) + digest + bytes(16), payload, moved)
    return location + struct.pack('<IIII', 0, 0, len(payload), 0) + digest + struct.pack('<QQ', end, start), end


def block(signature, properties):
    """A property block. Each property is a type and its bytes, or None."""
    offset = 0x10 + 8 * len(properties)
    table = values = b''
    for kind, value in properties:
        table += struct.pack('<HHI', kind, len(value), offset if value else 0)
        values += value
        offset += len(value)
    rest = struct.pack('<IHH', offset, 0, len(properties)) + table + values
    return signature + struct.pack('<I', zlib.crc32(rest)) + rest


def recall_bitmap(blocks, depth=0):
    u32 = struct.Struct('<I').pack
    pages = b''
    if blocks:
        bits = bytearray(4092)
        for index in blocks:
            bits[index // 8] |= 1 << index % 8
        pages = bytes(bits) + u32(zlib.crc32(bits))
    return block(b'RbRp', [(10, u32(1)), (9, u32(12)), (9, u32(depth)), (6, bytes(8)), (6, struct.pack('<Q', 1)),
                           (12, STORE.bytes_le), (13, pages), (0, b'')])


def reparse_point(ranges, size, bitmap=None, data_format=0x0103):
    ranges = [entry for entry, _ in ranges]
    if data_format == 0x0201:
        data = struct.pack('<HHIQQ', data_format, 0x7c, 0, size, 0) + STORE.bytes_le + bytes(16) + ranges[0][:0x30]
        data = data.ljust(0x78, b'\0')
        data += struct.pack('<I', zlib.crc32(data))
    else:
        u32 = struct.Struct('<I').pack
        listed = block(b'DdRp', [(10, u32(1)), (14, struct.pack('<II', 1, 0x10000)), (13, b''.join(ranges))])
        properties = [(10, u32(1)), (10, u32(0)), (12, STORE.bytes_le), (11, struct.pack('<Q', 134403816300000000)),
                      (6, struct.pack('<Q', size)), (5, u32(0)), (9, u32(0 if bitmap else 2)), (13, bitmap or b''),
                      (13, listed)]
        body = block(b'FeRp', properties)
        data = struct.pack('<HH', data_format, len(body) + 8) + body
        data += struct.pack('<I', zlib.crc32(data))
    return struct.pack('<IHH', 0x80000013, len(data), 0) + data


class Volume:
    def __init__(self, root):
        self.root = root
        self.hashes = {}
        self.store = os.path.join(root, 'System Volume Information/Dedup/ChunkStore/{%s}.ddp' % str(STORE).upper())
        for directory in ('Data', 'Hotspot', 'Stream'):
            os.makedirs(os.path.join(self.store, directory))
        for directory in ('readable', 'unreadable'):
            os.mkdir(os.path.join(root, directory))

    def add(self, name, content, reparse=None, stored=(), readable=True):
        """Adds a file. Only the stored (offset, bytes) parts are written if it is deduplicated."""
        name = ('readable/' if readable else 'unreadable/') + name
        path = os.path.join(self.root, name)
        with open(path, 'wb') as file:
            if reparse is None:
                file.write(content)
            else:
                file.truncate(len(content))
                for offset, data in stored:
                    file.seek(offset)
                    file.write(data)
        if reparse is not None:
            subprocess.run(['setfattr', '-h', '-n', 'system.ntfs_reparse_data', '-v', '0x' + reparse.hex(), path],
                           check=True)
        if readable:
            self.hashes[name] = hashlib.sha256(content).hexdigest()


def fill(volume):
    data = Container('Data', 1)
    hotspot = Container('Hotspot', 0x20)
    collected = Container('Data', 2, generation=1, file_generation=3)
    stream = Container('Stream', 0x10000)

    def cut(content, sizes, container=data, **options):
        chunks, start = [], 0
        for size in sizes:
            chunks.append(chunk(container, content[start:start + size], **options))
            start += size
        assert start == len(content)
        return chunks

    volume.add('plain.txt', text('plain', 5000))

    content = text('short-format', 150000)
    ranges = [file_range(stream, cut(content, [40000, 70000, 40000]))]
    volume.add('short-format.txt', content, reparse_point(ranges, len(content), data_format=0x0201))

    content = text('older-format', 90000)
    ranges = [file_range(stream, cut(content, [90000]))]
    volume.add('older-format.txt', content, reparse_point(ranges, len(content), data_format=0x0102))

    first, common, last = text('mixed-chunks', 40000), random_bytes('common', 70001), b'\0' * 100000
    shared = [chunk(data, first), chunk(hotspot, common, NONE), chunk(data, last)]
    ranges = [file_range(stream, shared)]
    content = first + common + last
    volume.add('mixed-chunks.bin', content, reparse_point(ranges, len(content), recall_bitmap([])))
    ranges = [file_range(stream, [shared[1], shared[0], shared[1]])]
    content = common + first + common
    volume.add('same-chunks.bin', content, reparse_point(ranges, len(content), recall_bitmap([])))

    # Windows allocates 16 clusters at a time to a sparse file, ntfs-3g one, so the rest are written here as zeros. The
    # bitmap has only the block that was new.
    content = text('recalled', 200000)
    ranges = [file_range(stream, cut(content, [100000, 100000]))]
    new = b'written since '.ljust(4096, b'*')
    now = content[:81920] + new + content[86016:]
    unit = [(65536, b'\0' * 16384 + new + b'\0' * 45056)]
    volume.add('recalled.txt', now, reparse_point(ranges, len(content), recall_bitmap([20])), unit)
    volume.add('unsupported-bitmap.txt', now, reparse_point(ranges, len(content), recall_bitmap([20], depth=1)),
               unit, readable=False)

    new = b'written since '.ljust(65536, b'*')
    now = content[:65536] + new + content[131072:]
    volume.add('recalled-no-bitmap.txt', now, reparse_point(ranges, len(content)), [(65536, new)])

    # Nothing is sparse. The zeros are in the chunk store too, so they can be trusted.
    content = text('all-allocated', 8192) + b'\0' * 8192 + text('end', 4096)
    ranges = [file_range(stream, cut(content, [len(content)]))]
    volume.add('all-allocated.bin', content, reparse_point(ranges, len(content), data_format=0x0201), [(0, content)])

    content = text('appended', 100000)
    ranges = [file_range(stream, cut(content, [100000]))]
    added = text('added', 60000)
    start = 131072
    now = content + b'\0' * (start - len(content)) + added
    volume.add('appended.txt', now, reparse_point(ranges, len(content), recall_bitmap([])), [(start, added)])

    content = text('two-ranges', 180000)
    ranges = [file_range(stream, cut(content[100000:], [80000]), start=100000),
              file_range(stream, cut(content[:100000], [30000, 70000]))]
    volume.add('two-ranges.txt', content, reparse_point(ranges, len(content), recall_bitmap([])))

    content = text('moved-records', 120000)
    ranges = [file_range(stream, cut(content, [60000, 60000], moved=True), moved=True)]
    volume.add('moved-records.txt', content, reparse_point(ranges, len(content), recall_bitmap([])))

    content = text('later-generation', 70000)
    ranges = [file_range(stream, cut(content, [70000], collected))]
    volume.add('later-generation.txt', content, reparse_point(ranges, len(content), recall_bitmap([])))

    content = random_bytes('damaged-chunk', 70000)
    ranges = [file_range(stream, cut(content, [70000], compression=NONE, damage=True))]
    now = content[:100] + bytes([content[100] ^ 0xff]) + content[101:]
    volume.add('damaged-chunk.bin', now, reparse_point(ranges, len(content), recall_bitmap([])))

    # The allocation is larger than what was written, and there is no bitmap to tell
    new = b'written since '.ljust(4096, b'*')
    content = text('recalled-short-format', 200000)
    ranges = [file_range(stream, cut(content, [100000, 100000]))]
    now = content[:81920] + new + content[86016:]
    volume.add('recalled-short-format.txt', now, reparse_point(ranges, len(content), data_format=0x0201), unit,
               readable=False)

    # Its range ends before the size it had when it was optimised
    content = text('missing-range', 140000)
    ranges = [file_range(stream, cut(content[:70000], [70000]))]
    volume.add('missing-range.txt', content, reparse_point(ranges, len(content), recall_bitmap([])), readable=False)

    # The first chunk can be read, and the second is in a container that is not there
    content = text('missing-container', 140000)
    chunks = cut(content[:70000], [70000]) + cut(content[70000:], [70000], Container('Data', 0x99))
    ranges = [file_range(stream, chunks)]
    volume.add('missing-container.txt', content, reparse_point(ranges, len(content), recall_bitmap([])), readable=False)

    content = text('unknown-format', 70000)
    ranges = [file_range(stream, cut(content, [70000]))]
    volume.add('unknown-format.txt', content, reparse_point(ranges, len(content), data_format=0x0999), readable=False)

    for container in (data, hotspot, collected, stream):
        container.write(volume.store)


def main(directory):
    with tempfile.TemporaryDirectory() as work:
        image, root = os.path.join(work, 'image'), os.path.join(work, 'root')
        os.mkdir(root)
        with open(image, 'wb') as file:
            file.truncate(8 << 20)
        subprocess.run(['mkfs.ntfs', '-q', '-F', '-c', '4096', '-L', 'dedup', '-s', '512', '-p', '0', '-H', '255',
                        '-S', '63', image], check=True)
        subprocess.run(['ntfs-3g', image, root], check=True)
        try:
            volume = Volume(root)
            fill(volume)
        finally:
            subprocess.run(['umount', root], check=True)
        with open(image, 'rb') as file, open(os.path.join(directory, 'ntfs-dedup.raw.gz'), 'wb') as out:
            out.write(gzip.compress(file.read(), mtime=0))
    with open(os.path.join(directory, 'ntfs-dedup.sha256'), 'w') as file:
        file.writelines('%s  %s\n' % (value, name) for name, value in sorted(volume.hashes.items()))


if __name__ == '__main__':
    main(sys.argv[1])
