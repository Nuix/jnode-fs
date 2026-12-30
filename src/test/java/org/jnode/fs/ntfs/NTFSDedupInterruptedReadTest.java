package org.jnode.fs.ntfs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.fs.FSFile;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests that an interrupted read of a deduplicated file does not make later reads fail, wherever it is interrupted.
 */
public class NTFSDedupInterruptedReadTest extends NTFSInterruptedReadTestCase {

    private static final String[] FILES = {"readable/recalled.txt", "readable/moved-records.txt", "readable/short-format.txt"};

    @Test(timeout = 60_000)
    public void testFilesCanBeReadAfterAnInterruption() throws Exception {
        assertFilesCanBeReadAfterAnInterruption(FILES);
    }

    /**
     * A container that grew in many parts has some of its attributes in other records, and so can a directory.
     */
    @Test(timeout = 60_000)
    public void testFilesCanBeReadAfterAnInterruptedAttributeList() throws Exception {
        String stores = "System Volume Information/Dedup/ChunkStore/";
        String store = stores + NTFSDedupTestFiles.getEntry(open(), stores).getDirectory().iterator().next().getName();
        moveToAnotherRecord(getRecord(store + "/Data/00000001.00000001.ccc"), DATA);
        moveToAnotherRecord(getRecord(store + "/Stream/00010000.00000001.ccc"), DATA);
        moveToAnotherRecord(getRecord("System Volume Information/Dedup"), INDEX_ROOT);

        assertFilesCanBeReadAfterAnInterruption(FILES);
    }

    /**
     * The file itself can have attributes in another record too, whether it is deduplicated or not.
     */
    @Test(timeout = 60_000)
    public void testFileCanBeReadAfterItsAttributeListWasInterrupted() throws Exception {
        byte[] whole = image.clone();
        for (String path : new String[] {"readable/recalled.txt", "readable/short-format.txt"}) {
            moveToAnotherRecord(getRecord(path), REPARSE_POINT);
            assertFilesCanBeReadAfterAnInterruption(path);
            System.arraycopy(whole, 0, image, 0, image.length);
        }
        for (String path : new String[] {"readable/recalled.txt", "readable/plain.txt"}) {
            moveToAnotherRecord(getRecord(path), DATA);
            assertFilesCanBeReadAfterAnInterruption(path);
            System.arraycopy(whole, 0, image, 0, image.length);
        }
    }

    @Test(timeout = 60_000)
    public void testDedupStreamIsLookedForAgain() throws Exception {
        moveToAnotherRecord(getRecord("readable/short-format.txt"), REPARSE_POINT);
        InterruptedDevice device = new InterruptedDevice(image);
        FileRecord file = ((NTFSFile) openFiles(device, "readable/short-format.txt")[0]).getFileRecord();
        device.readsLeft = 0;

        assertThrows(IOException.class, file::getDedupStream);
        assertThat(file.getDedupStream().getLength(), is(150_000L));
        file.getDedupStream().read(0, new byte[100], 0, 100);
    }

    private void assertFilesCanBeReadAfterAnInterruption(String... paths) throws Exception {
        String[] expected = new String[paths.length];
        for (int i = 0; i < paths.length; i++) {
            expected[i] = NTFSDedupTestFiles.sha256(NTFSDedupTestFiles.getFile(open(), paths[i]));
        }

        int position = 0;
        InterruptedDevice device;
        do {
            device = new InterruptedDevice(image);
            FSFile[] files = openFiles(device, paths);
            device.readsLeft = position++;
            try {
                assertThat(NTFSDedupTestFiles.sha256(files[0]), is(expected[0]));
            } catch (IOException e) {
                assertThat(device.interrupted, is(true));
            }
            device.readsLeft = -1;

            for (int i = 0; i < files.length; i++) {
                assertThat(paths[i] + " after read " + position, NTFSDedupTestFiles.sha256(files[i]), is(expected[i]));
            }
        } while (device.interrupted);
        assertThat(position, is(greaterThan(1)));
    }

    @Test(timeout = 60_000)
    public void testInterruptedSearchForTheChunkStoreDoesNotGiveZeros() throws Exception {
        int value = findAttributeValue(getRecord("readable/short-format.txt"), REPARSE_POINT);
        Arrays.fill(image, value, value + 16, (byte) 0);

        int position = 0;
        InterruptedDevice device;
        do {
            device = new InterruptedDevice(image);
            FSFile[] files = openFiles(device, "readable/short-format.txt", "readable/recalled.txt");
            FSFile file = files[0];
            device.readsLeft = position++;
            assertThrows(IOException.class, () -> file.read(0, ByteBuffer.allocate(100)));
            device.readsLeft = -1;

            IOException e = assertThrows(IOException.class, () -> file.read(0, ByteBuffer.allocate(100)));
            assertThat(e.getMessage(), containsString("the reparse point holds other data"));
            // The search is for the whole volume, so its failure must not be kept for the other files
            files[1].read(0, ByteBuffer.allocate(100));
        } while (device.interrupted);
        assertThat(position, is(greaterThan(3)));
    }
}
