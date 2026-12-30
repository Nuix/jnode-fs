package org.jnode.fs.ntfs;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSFile;
import org.jnode.fs.ntfs.dedup.DedupStream;
import org.jnode.fs.service.FileSystemService;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.Assume.assumeTrue;

/**
 * Reads a volume that Windows Server 2025 deduplicated, and checks each file against the hash Windows itself gave for it.
 *
 * <p>The image is not in the repository, as it has no stated licence. It is {@code dataset/ntfs/w2025-dedup.vhdx} from
 * <a href="https://github.com/LTRData/Test-Fixtures/tree/52dc653e3c985b43495be41fd823ea47fec600c3">LTRData/Test-Fixtures</a>.
 * To run the test, convert it to raw, cut out the NTFS partition (from sector 32768), and give its path in the system
 * property {@value #IMAGE_PROPERTY}. The hashes are from the image's manifest.</p>
 *
 * <p>{@code d/b.bin} was written to after it was optimised. {@code d/small.bin} was too small to be.</p>
 */
public class NTFSDedupWindowsImageTest {

    private static final String IMAGE_PROPERTY = "jnode.test.dedup.image";

    @Test
    public void testEveryFileMatchesTheHashFromWindows() throws Exception {
        String image = System.getProperty(IMAGE_PROPERTY);
        assumeTrue("Set " + IMAGE_PROPERTY + " to run this", image != null);

        Map<String, String> expected = new TreeMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
            getClass().getResourceAsStream("dedup-w2025.sha256"), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                expected.put(line.substring(66), line.substring(0, 64));
            }
        }

        Map<String, String> actual = new TreeMap<>();
        int deduplicated = 0;
        try (FileDevice device = new FileDevice(new File(image), "r")) {
            NTFSFileSystem fs = new FileSystemService().getFileSystemType(NTFSFileSystemType.ID).create(device, true);
            for (String path : expected.keySet()) {
                FSFile file = NTFSDedupTestFiles.getFile(fs, path);
                actual.put(path, NTFSDedupTestFiles.sha256(file));
                DedupStream stream = file instanceof NTFSFile ? ((NTFSFile) file).getFileRecord().getDedupStream() : null;
                if (stream != null) {
                    // So the hashes in the stream maps are understood too
                    assertThat(path, stream.getDamagedRanges().keySet(), is(empty()));
                    deduplicated++;
                }
            }
        }
        assertThat(deduplicated, is(10));
        assertThat(actual, is(expected));
    }
}
