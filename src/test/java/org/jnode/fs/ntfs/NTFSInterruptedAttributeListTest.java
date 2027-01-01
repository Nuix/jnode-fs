package org.jnode.fs.ntfs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.jnode.fs.FSFile;
import org.jnode.fs.ntfs.attribute.AttributeListAttribute;
import org.jnode.fs.ntfs.attribute.NTFSAttribute;
import org.jnode.fs.ntfs.attribute.ReparsePointTags;
import org.jnode.fs.util.Interruptions;
import org.jnode.util.LittleEndian;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.Assert.assertThrows;

/**
 * Tests that an interruption while the attribute list of a record is read does not leave the record with a part of its attributes.
 */
public class NTFSInterruptedAttributeListTest extends NTFSInterruptedReadTestCase {
    private static final int FILE_NAME = 0x30;
    private static final String[] FILES = {"readable/recalled.txt", "readable/plain.txt"};
    // Both records are in the part of the table that stays where it is, and are not used
    private static final int[] OTHER_RECORDS = {27, 15};
    private static final int[] FIRST_CLUSTERS = {7, 9};

    @Test
    public void testLengthIsLookedForAgain() throws Exception {
        moveToAnotherRecord(getRecord("readable/recalled.txt"), DATA);
        InterruptedDevice device = new InterruptedDevice(image);
        FileRecord record = ((NTFSFile) openFiles(device, "readable/recalled.txt")[0]).getFileRecord();
        AttributeListAttribute list = record.getAttributeListAttribute();
        device.readsLeft = 0;
        record.getAttributeTotalSize(NTFSAttribute.Types.DATA, null);

        assertThat(device.interrupted, is(true));
        // A subclass can have put its own there
        assertThat(record.getAttributeListAttribute(), is(sameInstance(list)));
        assertThat(record.getAttributeTotalSize(NTFSAttribute.Types.DATA, null), is(200_000L));
        assertThat(record.isAttributeListIncomplete(), is(false));
    }

    @Test
    public void testFileNamesAreLookedForAgain() throws Exception {
        moveToAnotherRecord(getRecord("readable/recalled.txt"), FILE_NAME);
        InterruptedDevice device = new InterruptedDevice(image);
        FileRecord record = ((NTFSFile) openFiles(device, "readable/recalled.txt")[0]).getFileRecord();
        device.readsLeft = 0;

        assertThat(record.getFileName(-1), is(nullValue()));
        assertThat(record.getFileName(-1), is("recalled.txt"));
    }

    @Test
    public void testStreamReadFailsForTheInterruption() throws Exception {
        moveToAnotherRecord(getRecord("readable/plain.txt"), DATA);
        InterruptedDevice device = new InterruptedDevice(image);
        FileRecord record = ((NTFSFile) openFiles(device, "readable/plain.txt")[0]).getFileRecord();
        device.readsLeft = 0;

        IOException e = assertThrows(IOException.class, () -> readStream(record));
        assertThat(e.toString(), Interruptions.isInterruption(e), is(true));
        readStream(record);
    }

    /**
     * The file has no WOF stream, so it has to fail. As a file that is not WOF compressed it would read as zeros.
     */
    @Test
    public void testWofReparsePointIsLookedForAgain() throws Exception {
        int record = getRecord("readable/short-format.txt");
        int value = findAttributeValue(record, REPARSE_POINT);
        ByteBuffer.wrap(image, value, 24).order(ByteOrder.LITTLE_ENDIAN).putInt(ReparsePointTags.IO_REPARSE_TAG_WOF).putInt(16)
            .putInt(1).putInt(2).putInt(1).putInt(0);
        moveToAnotherRecord(record, REPARSE_POINT);
        InterruptedDevice device = new InterruptedDevice(image);
        FSFile file = openFiles(device, "readable/short-format.txt")[0];
        device.readsLeft = 0;

        IOException e = assertThrows(IOException.class, () -> file.read(0, ByteBuffer.allocate(100)));
        assertThat(e.toString(), Interruptions.isInterruption(e), is(true));
        e = assertThrows(IOException.class, () -> file.read(0, ByteBuffer.allocate(100)));
        assertThat(e.getMessage(), containsString("WOF"));
    }

    private static void readStream(FileRecord record) throws IOException {
        record.readData(NTFSAttribute.Types.DATA, null, 0, new byte[100], 0, 100, true);
    }

    /**
     * The master file table of a large volume is itself in several records, and every other file is found through it.
     */
    @Test(timeout = 60_000)
    public void testFilesCanBeReadAfterTheListOfTheMftWasInterrupted() throws Exception {
        String[] expected = new String[FILES.length];
        for (int i = 0; i < FILES.length; i++) {
            expected[i] = NTFSDedupTestFiles.sha256(NTFSDedupTestFiles.getFile(open(), FILES[i]));
        }
        splitMft();

        int position = 0;
        InterruptedDevice device;
        do {
            device = new InterruptedDevice(image);
            NTFSFileSystem fs = open(device);
            device.readsLeft = position++;
            try {
                fs.getRootEntry();
            } catch (IOException | RuntimeException e) {
                assertThat(e.toString(), Interruptions.isInterruption(e), is(true));
            }
            device.readsLeft = -1;

            for (int i = 0; i < FILES.length; i++) {
                FSFile file = NTFSDedupTestFiles.getFile(fs, FILES[i]);
                assertThat(FILES[i] + " after read " + position, NTFSDedupTestFiles.sha256(file), is(expected[i]));
            }
        } while (device.interrupted);
        assertThat(position, is(greaterThan(1)));
    }

    /**
     * Leaves the first clusters of the master file table in its own record, and names the rest in two others. The parts that were
     * found before the interruption must not be added twice.
     */
    private void splitMft() {
        int record = MFT_OFFSET;
        swapFixUps(record, false);
        int data = findAttribute(record, DATA);
        int sequence = LittleEndian.getUInt16(image, record + 0x10);
        int end = LittleEndian.getInt32(image, data + 0x18) + 1;

        ByteBuffer list = ByteBuffer.allocate(0x78).order(ByteOrder.LITTLE_ENDIAN);
        list.putInt(ATTRIBUTE_LIST).putInt(list.capacity()).putInt(0).putShort((short) 0).putShort((short) 99);
        list.putInt(0x60).putInt(0x18);
        putListEntry(list, 0, 0, sequence, LittleEndian.getUInt16(image, data + 0xe));
        for (int i = 0; i < OTHER_RECORDS.length; i++) {
            putPart(OTHER_RECORDS[i], FIRST_CLUSTERS[i], i == 0 ? FIRST_CLUSTERS[1] : end, sequence);
            putListEntry(list, FIRST_CLUSTERS[i], OTHER_RECORDS[i], sequence, 77);
        }

        LittleEndian.setInt32(image, data + 0x18, FIRST_CLUSTERS[0] - 1);
        image[data + LittleEndian.getUInt16(image, data + 0x20) + 1] = (byte) FIRST_CLUSTERS[0];
        int used = LittleEndian.getInt32(image, record + 0x18);
        byte[] after = Arrays.copyOfRange(image, data, record + used);
        System.arraycopy(list.array(), 0, image, data, list.capacity());
        System.arraycopy(after, 0, image, data + list.capacity(), after.length);
        LittleEndian.setInt32(image, record + 0x18, used + list.capacity());
        swapFixUps(record, true);
    }

    private void putPart(int number, int firstCluster, int end, int sequence) {
        ByteBuffer part = ByteBuffer.allocate(0x48).order(ByteOrder.LITTLE_ENDIAN);
        part.putInt(DATA).putInt(part.capacity()).put((byte) 1).put((byte) 0).putShort((short) 0x40).putShort((short) 0);
        part.putShort((short) 77).putLong(firstCluster).putLong(end - 1).putShort((short) 0x40).position(0x40);
        part.put((byte) 0x21).put((byte) (end - firstCluster)).putShort((short) (MFT_OFFSET / 4096 + firstCluster));

        int record = MFT_OFFSET + number * RECORD_SIZE;
        int first = LittleEndian.getUInt16(image, MFT_OFFSET + 0x14);
        System.arraycopy(image, MFT_OFFSET, image, record, first);
        System.arraycopy(part.array(), 0, image, record + first, part.capacity());
        LittleEndian.setInt32(image, record + first + part.capacity(), END);
        LittleEndian.setInt32(image, record + 0x18, first + part.capacity() + 8);
        // The record that this one belongs to
        LittleEndian.setInt32(image, record + 0x20, 0);
        LittleEndian.setInt16(image, record + 0x26, sequence);
        LittleEndian.setInt32(image, record + 0x2c, number);
        swapFixUps(record, true);
    }

    private static void putListEntry(ByteBuffer list, int firstCluster, int record, int sequence, int id) {
        int start = list.position();
        list.putInt(DATA).putShort((short) 0x20).put((byte) 0).put((byte) 0x1a).putLong(firstCluster);
        list.putInt(record).putShort((short) 0).putShort((short) sequence).putShort((short) id).position(start + 0x20);
    }
}
