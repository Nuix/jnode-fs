package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Tests {@link XpressDecompressor}. The first two inputs are the examples in [MS-XCA] section 3.
 */
public class XpressDecompressorTest {

    @Test
    public void testLiterals() throws Exception {
        assertThat(decompress("3f000000 6162636465666768696a6b6c6d6e6f707172737475767778797a", 26),
            is("abcdefghijklmnopqrstuvwxyz"));
    }

    @Test
    public void testLongMatchThatOverlapsItsOutput() throws Exception {
        assertThat(decompress("ffffff1f 616263 1700 0f ff 2601", 300), is(repeat("abc", 100)));
    }

    @Test
    public void testLengthInFourBytes() throws Exception {
        // 70,000 is 3 more than the 0x1116d that is stored
        assertThat(decompress("00000040 61 0700 0f ff 0000 6d110100", 70_001), is(repeat("a", 70_001)));
    }

    @Test
    public void testTwoMatchesShareANibbleByte() throws Exception {
        // A literal, a match of 3 + 7 + 2, a literal, and a match of 3 + 7 + 4
        assertThat(decompress("00000050 61 0700 42 62 0700", 28), is(repeat("a", 13) + repeat("b", 15)));
    }

    @Test
    public void testLengthInOneByte() throws Exception {
        // A match of 3 + 7 + 15 + 5
        assertThat(decompress("00000040 61 0700 0f 05", 31), is(repeat("a", 31)));
    }

    @Test
    public void testDamagedInputFails() {
        assertFails("00000000 61", 2, "ends early");
        assertFails("0000", 2, "ends early");
        assertFails("00000080 0000", 3, "outside");
        assertFails("00000040 61 0800", 4, "outside");
        assertFails("00000040 61 0700 0f ff 2601", 100, "outside");
        assertFails("00000040 61 0700 0f ff 0000 ffffffff", 100, "outside");
        assertFails("00000040 61 0700 0f ff 0500", 100, "too small");
    }

    private static void assertFails(String hex, int size, String message) {
        IOException e = assertThrows(IOException.class, () -> decompress(hex, size));
        assertThat(e.getMessage(), containsString(message));
    }

    private static String decompress(String hex, int size) throws IOException {
        byte[] out = new byte[size];
        XpressDecompressor.decompress(DedupTestData.bytes(hex), out);
        return new String(out, StandardCharsets.US_ASCII);
    }

    private static String repeat(String text, int count) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < count; i++) {
            result.append(text);
        }
        return result.toString();
    }
}
