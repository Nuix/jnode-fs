package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import org.jnode.util.LittleEndian;

/**
 * Decompresses the plain LZ77 form of XPRESS, [MS-XCA] section 2.4, which dedup uses for its chunks.
 *
 * <p>A u32 of flags comes before each 32 items, highest bit first. A clear flag is a literal byte. A set flag is a u16
 * match: the distance less one in the high 13 bits, and the length less 3 in the low 3 bits. Longer lengths continue in
 * a nibble (two matches share a byte), then a byte, then a u16, then a u32.</p>
 */
final class XpressDecompressor {

    private static final int MIN_MATCH = 3;

    private final byte[] in;
    private final byte[] out;
    private int inPosition;

    /** The offset of a byte whose high nibble the next long match uses, or -1. */
    private int nibblePosition = -1;

    private XpressDecompressor(byte[] in, byte[] out) {
        this.in = in;
        this.out = out;
    }

    /**
     * Decompresses a buffer.
     *
     * @param in  the compressed data.
     * @param out the buffer to fill.
     * @throws IOException if the compressed data is damaged, or does not fill the buffer.
     */
    static void decompress(byte[] in, byte[] out) throws IOException {
        new XpressDecompressor(in, out).decompress();
    }

    private void decompress() throws IOException {
        int outPosition = 0;
        int flags = 0;
        int flagCount = 0;

        while (outPosition < out.length) {
            if (flagCount == 0) {
                flags = LittleEndian.getInt32(in, take(4));
                flagCount = 32;
            }

            boolean match = flags < 0;
            flags <<= 1;
            flagCount--;

            if (!match) {
                out[outPosition++] = in[take(1)];
                continue;
            }

            int token = LittleEndian.getUInt16(in, take(2));
            int distance = (token >> 3) + 1;
            long length = readLength(token & 7) + MIN_MATCH;
            if (distance > outPosition || length > out.length - outPosition) {
                throw new IOException("XPRESS match of " + length + " bytes from " + distance + " back at " +
                    outPosition + " is outside the " + out.length + " byte buffer");
            }

            // One byte at a time, as a match may overlap what it writes
            for (int end = outPosition + (int) length; outPosition < end; outPosition++) {
                out[outPosition] = out[outPosition - distance];
            }
        }
    }

    private long readLength(int length) throws IOException {
        if (length < 7) {
            return length;
        }

        int nibble;
        if (nibblePosition < 0) {
            nibblePosition = take(1);
            nibble = in[nibblePosition] & 0xf;
        } else {
            nibble = (in[nibblePosition] & 0xff) >> 4;
            nibblePosition = -1;
        }
        if (nibble < 15) {
            return 7 + nibble;
        }

        int extra = in[take(1)] & 0xff;
        if (extra < 255) {
            return 7 + 15 + extra;
        }

        // From here the length is whole, not added to what came before
        long whole = LittleEndian.getUInt16(in, take(2));
        if (whole == 0) {
            whole = LittleEndian.getUInt32(in, take(4));
        }
        if (whole < 7 + 15) {
            throw new IOException("XPRESS match length " + whole + " is too small for its form");
        }
        return whole;
    }

    /**
     * Moves past some of the input.
     *
     * @return the offset it was at.
     */
    private int take(int size) throws IOException {
        if (size > in.length - inPosition) {
            throw new IOException("XPRESS data ends early, at " + in.length + " bytes");
        }
        int position = inPosition;
        inPosition += size;
        return position;
    }
}
