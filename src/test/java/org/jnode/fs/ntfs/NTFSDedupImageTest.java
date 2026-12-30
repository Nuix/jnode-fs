package org.jnode.fs.ntfs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.ntfs.attribute.NTFSAttribute;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.assertThrows;

/**
 * Reads the deduplicated files of {@code ntfs-dedup.raw}, a volume made by {@code scripts/build-dedup.py}. Each file is
 * named for its case. {@link NTFSDedupWindowsImageTest} reads a volume that Windows made.
 */
public class NTFSDedupImageTest {

    private NTFSFileSystem fs;

    @Before
    public void setUp() throws Exception {
        fs = NTFSDedupTestFiles.open(FileSystemTestUtils.readImage("org/jnode/fs/ntfs/ntfs-dedup.raw"));
    }

    @Test
    public void testReadableFilesMatchTheirHashes() throws Exception {
        Map<String, String> expected = new TreeMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            getClass().getResourceAsStream("ntfs-dedup.sha256"), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                expected.put(line.substring(66), line.substring(0, 64));
            }
        }

        Map<String, String> actual = new TreeMap<>();
        for (String path : expected.keySet()) {
            actual.put(path, NTFSDedupTestFiles.sha256(getFile(path)));
        }
        assertThat(actual, is(expected));
    }

    @Test
    public void testOnlyDeduplicatedFilesHaveADedupStream() throws Exception {
        assertThat(getRecord("readable/plain.txt").getDedupStream(), is(nullValue()));
        assertThat(getRecord("readable/short-format.txt").getDedupStream(), is(notNullValue()));
        assertThat(getRecord("readable/short-format.txt").getDedupStream().getLength(), is(150000L));
    }

    @Test
    public void testReadsZerosPastTheEndAsForAnyFile() throws Exception {
        for (String name : new String[] {"plain.txt", "short-format.txt"}) {
            FileRecord record = getRecord("readable/" + name);
            long length = record.getAttributeTotalSize(NTFSAttribute.Types.DATA, null);
            byte[] read = new byte[10];
            Arrays.fill(read, (byte) 1);
            record.readData(length + 1, read, 0, read.length);
            assertThat(name, read, is(new byte[10]));
        }
    }

    @Test
    public void testTellsWhichPartsAreDamaged() throws Exception {
        FileRecord damaged = getRecord("readable/damaged-chunk.bin");
        FileRecord whole = getRecord("readable/short-format.txt");
        assertThat(damaged.getDedupStream().getDamagedRanges(), is(Collections.emptyMap()));

        damaged.readData(100, new byte[1], 0, 1);
        whole.readData(0, new byte[150000], 0, 150000);

        assertThat(damaged.getDedupStream().getDamagedRanges(), is(Collections.singletonMap(0L, 70000L)));
        assertThat(whole.getDedupStream().getDamagedRanges(), is(Collections.emptyMap()));
    }

    @Test
    public void testMissingContainerFailsOnlyWhereItIsNeeded() throws Exception {
        assertReads("unreadable/missing-container.txt", 0, "missing-container line 000000");
        assertFails("unreadable/missing-container.txt", 69_990, "is missing");
    }

    @Test
    public void testMissingRangeFailsInsteadOfReadingZeros() throws Exception {
        assertReads("unreadable/missing-range.txt", 0, "missing-range line 000000");
        assertFails("unreadable/missing-range.txt", 70_000, "has no range for offset 70000");
    }

    @Test
    public void testUnknownFormatFailsInsteadOfReadingZeros() {
        assertFails("unreadable/unknown-format.txt", 0, "unsupported dedup reparse format 0x0999");
    }

    @Test
    public void testZerosThatMayNotHaveBeenWrittenFail() throws Exception {
        for (String name : new String[] {"unsupported-bitmap", "recalled-short-format"}) {
            String path = "unreadable/" + name + ".txt";
            assertReads(path, 0, "recalled");
            assertReads(path, 81_920, "written since ***");
            assertFails(path, 65_536, "cannot tell");
            assertFails(path, 86_016, "cannot tell");
        }
    }

    @Test
    public void testManyThreadsReadTheSameFiles() throws Exception {
        String expected = NTFSDedupTestFiles.sha256(getFile("readable/same-chunks.bin"));
        // Nothing is cached yet for these threads
        setUp();
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            FSFile file = getFile("readable/same-chunks.bin");
            Callable<String> task = () -> NTFSDedupTestFiles.sha256(file);
            for (Future<String> actual : executor.invokeAll(Collections.nCopies(40, task))) {
                assertThat(actual.get(), is(expected));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testThreadsCannotBlockEachOtherOnTheReparsePoint() throws Exception {
        FileRecord record = getRecord("readable/recalled.txt");
        NTFSAttribute reparsePoint = record.findAttributeByType(NTFSAttribute.Types.REPARSE_POINT);
        assertThat(reparsePoint.isResident(), is(false));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // A thread that reads the reparse point first must not hold what one that reads the file waits for
            synchronized (reparsePoint) {
                assertThat(executor.submit(record::getDedupStream).get(10, TimeUnit.SECONDS), is(notNullValue()));
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private void assertReads(String path, long offset, String text) throws IOException {
        assertThat(readText(getFile(path), offset, text.length()), is(text));
    }

    private void assertFails(String path, long offset, String message) {
        IOException e = assertThrows(IOException.class, () -> readText(getFile(path), offset, 20));
        assertThat(e.getMessage(), containsString(message));
    }

    private FSFile getFile(String path) throws IOException {
        return NTFSDedupTestFiles.getFile(fs, path);
    }

    private FileRecord getRecord(String path) throws IOException {
        return ((NTFSFile) getFile(path)).getFileRecord();
    }

    private static String readText(FSFile file, long offset, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.read(offset, buffer);
        return new String(buffer.array(), StandardCharsets.UTF_8);
    }
}
