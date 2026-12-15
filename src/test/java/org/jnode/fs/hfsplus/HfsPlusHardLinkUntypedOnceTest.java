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

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;

/**
 * A file flagged as a hard link but not typed as one, whose inode is not found, is looked up once per
 * {@link HfsPlusFile} and logged once, however often it is read; and an inode reached without its parent entry is not
 * looked up at all.
 */
public class HfsPlusHardLinkUntypedOnceTest
{
    /** The offset of the flags in a file record; the 32 bits written there also cover the zero reserved field. */
    private static final int FLAGS_OFFSET = 2;

    /** The hard-link-chain flag and the thread-exists flag, as the flags of a file record. */
    private static final long FLAGGED = (CatalogFile.FLAGS_HARDLINK_CHAIN | 0x0002L) << 16;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test(timeout = 60000)
    public void testUntypedFlaggedFileWithoutINodeIsLookedUpOnceWhileReadInChunks() throws Exception
    {
        byte[] expected = readInChunks(HfsPlusImageEditor.open(FILES_IMAGE), new int[1]);

        int[] lookups = new int[1];
        byte[] actual;
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            actual = readInChunks(HfsPlusImageEditor.open(FILES_IMAGE)
                .setRecordField(".DS_Store", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, FLAGGED)
                .setRecordField(".DS_Store", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET, 27)
                .renameAll("iNode27", "xNode27"), lookups);

            assertThat(errors.linesContaining("CNID", "iNode27", "hard link flag"), is(1L));
            assertThat("no file name in the log", errors.linesContaining(".DS_Store"), is(0L));
        }

        assertThat(actual.length, is(greaterThan(64 * 10)));
        assertThat("own data", Arrays.equals(actual, expected), is(true));
        assertThat(lookups[0], is(1));
    }

    @Test
    public void testINodeReachedWithoutItsParentIsNotLookedUp() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            LeafRecord record = fs.getCatalog().getRecord(new CatalogNodeId(18), new HfsUnicodeString("iNode27"));
            HfsPlusFile inode = new HfsPlusFile(new HfsPlusEntry(fs, null, "iNode27", record));
            CatalogFile catalogFile = inode.getCatalogFile();
            assertThat("flagged", (catalogFile.getFlags() & CatalogFile.FLAGS_HARDLINK_CHAIN) != 0, is(true));

            assertThat(inode.getHardLinkFile(), is(nullValue()));
            assertThat(inode.getLength(), is(1933L));
            assertThat(fs.lookups("iNode" + catalogFile.getPermissions().getSpecial()), is(0));
            assertThat(errors.linesContaining("iNode27"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * Reads .DS_Store from the image in chunks of 64 bytes, counting the private data directory's lookups of iNode27.
     */
    private byte[] readInChunks(HfsPlusImageEditor editor, int[] lookups) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            FSFile file = fs.getRootEntry().getDirectory().getEntry(".DS_Store").getFile();
            ByteBuffer content = ByteBuffer.allocate((int) file.getLength());
            for (long offset = 0; offset < file.getLength(); offset += 64)
            {
                ByteBuffer chunk = ByteBuffer.allocate((int) Math.min(64, file.getLength() - offset));
                file.read(offset, chunk);
                content.put(chunk.array());
            }
            lookups[0] = fs.lookups("iNode27");
            return content.array();
        }
        finally
        {
            testFile.delete();
        }
    }
}
