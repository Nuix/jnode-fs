package org.jnode.fs.ntfs;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.jnode.driver.Device;
import org.jnode.driver.block.BlockDeviceAPI;
import org.jnode.driver.block.ByteArrayDevice;
import org.jnode.fs.FSFile;
import org.jnode.fs.service.FileSystemService;
import org.jnode.util.LittleEndian;

/**
 * A volume that can be changed so that a file has attributes in several records, and reads of it that are interrupted.
 */
abstract class NTFSInterruptedReadTestCase extends NTFSDedupDamagedImageTestCase {
    static final int ATTRIBUTE_LIST = 0x20;

    /**
     * Moves an attribute of a record to an unused one, and names it in an attribute list in its place.
     */
    void moveToAnotherRecord(int record, int type) {
        int other = MFT_OFFSET + 24 * RECORD_SIZE;
        while (LittleEndian.getUInt16(image, other + 0x16) != 0) {
            other += RECORD_SIZE;
        }
        swapFixUps(record, false);
        int attribute = findAttribute(record, type);
        int length = LittleEndian.getInt32(image, attribute + 4);
        int id = LittleEndian.getUInt16(image, attribute + 0xe);
        int sequence = LittleEndian.getUInt16(image, record + 0x10);
        int number = (other - MFT_OFFSET) / RECORD_SIZE;

        int first = LittleEndian.getUInt16(image, record + 0x14);
        System.arraycopy(image, record, image, other, first);
        System.arraycopy(image, attribute, image, other + first, length);
        LittleEndian.setInt32(image, other + first + length, END);
        LittleEndian.setInt32(image, other + 0x18, first + length + 8);
        // The record that this one belongs to
        LittleEndian.setInt32(image, other + 0x20, (record - MFT_OFFSET) / RECORD_SIZE);
        LittleEndian.setInt16(image, other + 0x26, sequence);
        LittleEndian.setInt32(image, other + 0x2c, number);

        ByteBuffer list = ByteBuffer.allocate(0x38).order(ByteOrder.LITTLE_ENDIAN);
        list.putInt(ATTRIBUTE_LIST).putInt(list.capacity()).putInt(0).putShort((short) 0).putShort((short) 99);
        list.putInt(0x20).putInt(0x18);
        list.putInt(type).putShort((short) 0x20).put((byte) 0).put((byte) 0x1a).putLong(0);
        list.putInt(number).putShort((short) 0).putShort((short) sequence).putShort((short) id);
        int end = record + LittleEndian.getInt32(image, record + 0x18);
        byte[] rest = Arrays.copyOfRange(image, attribute + length, end);
        System.arraycopy(list.array(), 0, image, attribute, list.capacity());
        System.arraycopy(rest, 0, image, attribute + list.capacity(), rest.length);
        LittleEndian.setInt32(image, record + 0x18, end - record - length + list.capacity());
        swapFixUps(record, true);
        swapFixUps(other, true);
    }

    /**
     * Takes the last two bytes of each sector of a record from the header, or puts them there with their number in their place.
     */
    void swapFixUps(int record, boolean put) {
        int fixUps = record + LittleEndian.getUInt16(image, record + 4);
        for (int i = 1; i <= RECORD_SIZE / 512; i++) {
            int sectorEnd = record + 512 * i - 2;
            System.arraycopy(image, put ? sectorEnd : fixUps + 2 * i, image, put ? fixUps + 2 * i : sectorEnd, 2);
            if (put) {
                System.arraycopy(image, fixUps, image, sectorEnd, 2);
            }
        }
    }

    static FSFile[] openFiles(InterruptedDevice blocks, String... paths) throws Exception {
        NTFSFileSystem fs = open(blocks);
        FSFile[] files = new FSFile[paths.length];
        for (int i = 0; i < paths.length; i++) {
            files[i] = NTFSDedupTestFiles.getFile(fs, paths[i]);
            ((NTFSFile) files[i]).getFileRecord();
        }
        return files;
    }

    static NTFSFileSystem open(InterruptedDevice blocks) throws Exception {
        Device device = new Device();
        device.registerAPI(BlockDeviceAPI.class, blocks);
        return new FileSystemService().getFileSystemType(NTFSFileSystemType.ID).create(device, true);
    }

    /**
     * A device with one read that is interrupted, once {@code readsLeft} others are done.
     */
    static final class InterruptedDevice extends ByteArrayDevice {
        int readsLeft = -1;
        boolean interrupted;

        InterruptedDevice(byte[] data) {
            super(data);
        }

        @Override
        public void read(long offset, ByteBuffer dest) throws IOException {
            if (readsLeft >= 0 && readsLeft-- == 0) {
                interrupted = true;
                throw new InterruptedIOException("interrupted");
            }
            super.read(offset, dest);
        }
    }
}
