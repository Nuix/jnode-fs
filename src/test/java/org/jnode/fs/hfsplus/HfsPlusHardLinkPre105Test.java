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
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * A file hard link in the form written before macOS 10.5: typed {@code hlnk}/{@code hfs+}, without the
 * hard-link-chain flag. Its inode is looked up in the private data directory only, by its listing and by key, never by
 * CNID; when it is not found, the link fails as a typed 10.5 link does.
 *
 * <p>No pre-10.5 image is known, so arrest.txt (CNID 28, link reference 27) of a real image has its flag cleared.</p>
 */
public class HfsPlusHardLinkPre105Test
{
    /** The offset of the flags in a file record; the 32 bits written there also cover the zero reserved field. */
    private static final int FLAGS_OFFSET = 2;

    /** The thread-exists flag alone, without the hard-link-chain flag, as the flags of a file record. */
    private static final long UNFLAGGED = 0x0002L << 16;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLinkWithoutTheFlagReadsItsINode() throws Exception
    {
        byte[] expected;
        File intact = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(intact, "r"))
        {
            expected = read(link(mount(device), "diapers.txt"));
        }
        finally
        {
            intact.delete();
        }

        File testFile = pre105Link().save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            HfsPlusFile link = link(fs, "arrest.txt");

            assertThat(link.isHardLinked(), is(true));
            assertThat(link.getHardLinkFile().getEntry().getName(), is("iNode27"));
            assertThat(link.isHardLinkTargetUnresolved(), is(false));
            byte[] actual = read(link);
            assertThat(actual.length, is(1933));
            assertThat("the inode's content", Arrays.equals(actual, expected), is(true));
            int blockSize = fs.getVolumeHeader().getBlockSize();
            assertThat(link.getSlackSpace().length, is(blockSize - 1933 % blockSize));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testLinkWithoutTheFlagWhoseINodeIsMissingFailsOncePerVolume() throws Exception
    {
        File testFile = pre105Link().renameAll("iNode27", "xNode27").save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            HfsPlusFile link = link(fs, "arrest.txt");

            MissingHardLinkTargetException failure =
                assertThrows(MissingHardLinkTargetException.class, link::getLength);
            assertThat(failure.getTargetName(), is("iNode27"));
            assertThat(failure.getLinkCnid(), is(28L));
            assertThat(failure.getCause(), is(nullValue()));
            assertThat(failure.getMessage(), containsString("not looked up by CNID"));
            assertThrows(MissingHardLinkTargetException.class, () -> link.read(0, ByteBuffer.allocate(16)));
            assertThrows(MissingHardLinkTargetException.class, link::isHardLinked);
            assertThat(link.isHardLinkTargetUnresolved(), is(false));

            // Remembered for the volume: a new instance throws without looking again.
            MissingHardLinkTargetException again = assertThrows(MissingHardLinkTargetException.class,
                () -> link(fs, "arrest.txt").getHardLinkFile());
            assertThat(again.getMessage(), is(failure.getMessage()));
            assertThat(fs.lookups("iNode27"), is(1));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testLinkWithoutTheFlagIsNotLookedUpByCnid() throws Exception
    {
        // The private data directory's folder record carries another CNID: neither its listing nor the lookup by key
        // finds iNode27, only the lookup by CNID does (through the directory's thread record).
        File testFile = pre105Link()
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat("a flagged link is found by CNID", link(fs, "diapers.txt").getLength(), is(1933L));

            MissingHardLinkTargetException failure =
                assertThrows(MissingHardLinkTargetException.class, link(fs, "arrest.txt")::getLength);
            assertThat(failure.getTargetName(), is("iNode27"));

            // Remembered as missing for links that are not looked up by CNID only: a flagged link to the same
            // reference number still looks it up by CNID.
            assertThat(link(fs, "diapers.txt").getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * @return the image with arrest.txt's hard-link-chain flag cleared; its type stays {@code hlnk}/{@code hfs+}.
     */
    private static HfsPlusImageEditor pre105Link() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, UNFLAGGED);
    }

    private static HfsPlusFile link(HfsPlusFileSystem fs, String name) throws Exception
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(name).getFile();
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        return fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }

    private static byte[] read(FSFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }
}
