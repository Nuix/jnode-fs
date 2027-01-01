package org.jnode.fs.ntfs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import org.jnode.driver.Device;
import org.jnode.driver.block.BlockDeviceAPI;
import org.jnode.driver.block.ByteArrayDevice;
import org.jnode.fs.FSEntry;
import org.jnode.fs.FSFile;
import org.jnode.fs.service.FileSystemService;

/**
 * Finds and reads files for the dedup tests.
 */
final class NTFSDedupTestFiles {

    private NTFSDedupTestFiles() {
    }

    /**
     * Opens an image held in memory. Unlike {@code FileDevice}, several threads can read it.
     */
    static NTFSFileSystem open(byte[] image) throws Exception {
        Device device = new Device();
        device.registerAPI(BlockDeviceAPI.class, new ByteArrayDevice(image));
        return new FileSystemService().getFileSystemType(NTFSFileSystemType.ID).create(device, true);
    }

    /**
     * Gets a file by its path from the root, with {@code :name} at the end for an alternate stream.
     */
    static FSFile getFile(NTFSFileSystem fs, String path) throws IOException {
        String[] streamParts = path.split(":");
        FSFile file = getEntry(fs, streamParts[0]).getFile();
        return streamParts.length == 1 ? file : ((NTFSFile) file).getStreams().get(streamParts[1]);
    }

    static FSEntry getEntry(NTFSFileSystem fs, String path) throws IOException {
        FSEntry entry = fs.getRootEntry();
        for (String name : path.split("/")) {
            entry = entry.getDirectory().getEntry(name);
        }
        return entry;
    }

    /**
     * Hashes a file, reading it in pieces whose size matches neither a cluster nor a chunk.
     */
    static String sha256(FSFile file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long length = file.getLength();
        for (long offset = 0; offset < length; ) {
            ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(50_001, length - offset));
            file.read(offset, buffer);
            digest.update(buffer.array());
            offset += buffer.capacity();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}
