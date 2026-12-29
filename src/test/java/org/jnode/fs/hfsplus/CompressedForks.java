/*
 * $Id$
 *
 * Copyright (C) 2003-2014 JNode.org
 *
 * This library is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published
 * by the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this library; If not, write to the Free Software Foundation, Inc.,
 * 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA.
 */
package org.jnode.fs.hfsplus;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.fs.hfsplus.attributes.AttributeData;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.compression.DecmpfsDiskHeader;
import org.jnode.util.LittleEndian;

/**
 * Hand-built compressed files: resource forks whose chunks are stored uncompressed, and decmpfs attributes.
 */
final class CompressedForks
{
    /** The CNID of the files made here. */
    static final long CNID = 100;

    private static final byte ZLIB_STORED = (byte) 0xff;
    private static final byte LZVN_STORED = 0x06;

    private CompressedForks()
    {
    }

    static byte[] zlibFork(byte[]... chunks)
    {
        // The number of chunks is at 0x104, then each chunk's offset from there and its length.
        byte[] fork = new byte[0x108 + 8 * chunks.length + storedLength(chunks)];
        LittleEndian.setInt32(fork, 0x104, chunks.length);
        int offset = 0x108 + 8 * chunks.length;
        for (int i = 0; i < chunks.length; i++)
        {
            int next = store(fork, offset, ZLIB_STORED, chunks[i]);
            LittleEndian.setInt32(fork, 0x108 + 8 * i, offset - 0x104);
            LittleEndian.setInt32(fork, 0x10c + 8 * i, next - offset);
            offset = next;
        }
        return fork;
    }

    static byte[] lzvnFork(byte[]... chunks)
    {
        // Each chunk's offset, then the end of the last one. The first is also the length of this table.
        int offset = 4 * (chunks.length + 1);
        byte[] fork = new byte[offset + storedLength(chunks)];
        for (int i = 0; i < chunks.length; i++)
        {
            LittleEndian.setInt32(fork, 4 * i, offset);
            offset = store(fork, offset, LZVN_STORED, chunks[i]);
        }
        LittleEndian.setInt32(fork, 4 * chunks.length, offset);
        return fork;
    }

    private static int storedLength(byte[][] chunks)
    {
        return Arrays.stream(chunks).mapToInt(chunk -> chunk == null ? 0 : 1 + chunk.length).sum();
    }

    private static int store(byte[] fork, int offset, byte marker, byte[] chunk)
    {
        if (chunk == null)
        {
            return offset;
        }
        fork[offset] = marker;
        System.arraycopy(chunk, 0, fork, offset + 1, chunk.length);
        return offset + 1 + chunk.length;
    }

    /**
     * @return a file with the resource fork; a read past the end of the fork fails.
     */
    static HfsPlusFile file(HfsPlusEntry entry, byte[] resourceFork)
    {
        return file(entry, new Fork(resourceFork));
    }

    static HfsPlusFile file(HfsPlusEntry entry, HfsPlusForkData resources)
    {
        CatalogFile catalogFile = new CatalogFile(0, new CatalogNodeId(CNID), null, resources);
        return new HfsPlusFile(entry)
        {
            @Override
            public CatalogFile getCatalogFile()
            {
                return catalogFile;
            }
        };
    }

    static DecmpfsDiskHeader header(long uncompressedSize)
    {
        byte[] header = new byte[DecmpfsDiskHeader.LENGTH];
        LittleEndian.setInt64(header, 8, uncompressedSize);
        return new DecmpfsDiskHeader(header, 0);
    }

    static AttributeData attribute(byte[] compressed)
    {
        return new AttributeData()
        {
            @Override
            public long getSize()
            {
                return DecmpfsDiskHeader.LENGTH + compressed.length;
            }

            @Override
            public void read(HfsPlusFileSystem fs, long fileOffset, ByteBuffer dest)
            {
                dest.put(compressed, (int) fileOffset - DecmpfsDiskHeader.LENGTH, dest.remaining());
            }
        };
    }

    /**
     * A resource fork in memory that keeps the length of the longest read asked of it.
     */
    static final class Fork extends HfsPlusForkData
    {
        private final byte[] content;
        private int longestRead;

        Fork(byte[] content)
        {
            super(new CatalogNodeId(CNID), content.length, 0, 0);
            this.content = content;
        }

        int longestRead()
        {
            return longestRead;
        }

        @Override
        public void read(HfsPlusFileSystem fileSystem, long offset, ByteBuffer buffer) throws IOException
        {
            longestRead = Math.max(longestRead, buffer.remaining());
            if (offset + buffer.remaining() > content.length)
            {
                throw new EOFException("Read past the end of the fork");
            }
            buffer.put(content, (int) offset, buffer.remaining());
        }
    }
}
