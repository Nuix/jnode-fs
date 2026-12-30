package org.jnode.fs.ntfs.dedup;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds the dedup structures in memory.
 */
final class DedupTestData {

    private DedupTestData() {
    }

    static byte[] bytes(String hex) {
        String digits = hex.replace(" ", "");
        byte[] data = new byte[digits.length() / 2];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) Integer.parseInt(digits.substring(2 * i, 2 * i + 2), 16);
        }
        return data;
    }

    static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    static byte[] location(int recordId, int containerId, int offset, int generation) {
        return buffer(16).putInt(recordId).putInt(containerId).putInt(offset).putInt(generation).array();
    }

    /**
     * Builds a stream map entry for a chunk that holds the given data.
     */
    static byte[] mapEntry(byte[] location, long end, byte[] chunk) throws Exception {
        byte[] hash = Arrays.copyOf(MessageDigest.getInstance("SHA-512").digest(chunk), 32);
        return buffer(0x40).put(location).putLong(end).put(hash).array();
    }

    static byte[] streamMap(byte[]... entries) {
        ByteBuffer map = buffer(8 + entries.length * 0x40).put("Smap".getBytes(StandardCharsets.US_ASCII)).putInt(1);
        for (byte[] entry : entries) {
            map.put(entry);
        }
        return map.array();
    }

    /**
     * Writes a record with the shortest header into a container.
     */
    static void putRecord(ByteBuffer container, int offset, int id, int type, int compression, int size, byte[] payload) {
        ByteBuffer record = container.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        record.position(offset);
        record.put("Ckhr".getBytes(StandardCharsets.US_ASCII)).putInt(1).putInt(id).putInt(size).putShort((short) type)
            .putShort((short) 0).putInt(0).putInt(0).putInt(0).putInt(compression).position(offset + DedupRecord.FIXED_SIZE);
        record.put(payload);
    }

    /**
     * Builds a property block. A value of no bytes is a property that is not set.
     */
    static byte[] block(String signature, byte[]... values) {
        int size = 0x10 + 8 * values.length;
        ByteBuffer block = buffer(size + Arrays.stream(values).mapToInt(value -> value.length).sum());
        block.put(signature.getBytes(StandardCharsets.US_ASCII)).putInt(0).putInt(block.capacity()).putShort((short) 0)
            .putShort((short) values.length);
        for (byte[] value : values) {
            block.putShort((short) 0).putShort((short) value.length).putInt(value.length == 0 ? 0 : size);
            size += value.length;
        }
        for (byte[] value : values) {
            block.put(value);
        }
        return block.array();
    }

    static byte[] u32(int value) {
        return buffer(4).putInt(value).array();
    }

    static DedupFileSource source(byte[] data) {
        return new DedupFileSource() {
            @Override
            public long getLength() {
                return data.length;
            }

            @Override
            public void read(long offset, byte[] dest, int destOffset, int length) {
                System.arraycopy(data, (int) offset, dest, destOffset, length);
            }
        };
    }

    /**
     * A directory whose files all hold the same data, which counts how often it is used.
     */
    static final class TestDirectory implements DedupContainers.Directory {
        private final byte[] data;
        private final Map<String, Long> files = new TreeMap<>();
        int listed;
        int opened;

        TestDirectory(byte[] data, Collection<String> names) {
            this.data = data;
            for (String name : names) {
                files.put(name, (long) files.size());
            }
        }

        @Override
        public void list(Map<String, Long> found) {
            listed++;
            found.putAll(files);
        }

        @Override
        public DedupFileSource open(long reference) {
            opened++;
            return source(data);
        }
    }
}
