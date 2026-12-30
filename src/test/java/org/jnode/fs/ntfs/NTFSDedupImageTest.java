package org.jnode.fs.ntfs;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Reads the deduplicated files of {@code ntfs-dedup.raw}, a volume made by {@code scripts/build-dedup.py}. Each file is
 * named for its case.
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

    private static String readText(FSFile file, long offset, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        file.read(offset, buffer);
        return new String(buffer.array(), StandardCharsets.UTF_8);
    }
}
