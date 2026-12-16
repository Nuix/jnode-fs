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
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A hard link whose flag and reference number survive but whose Finder type and creator are damaged (no longer
 * {@code hlnk}/{@code hfs+}) reads its inode, as in version 2.0.3, when the private data directory is found and holds
 * it; and reads its own data, without failing, otherwise. The lookup by CNID is not used for it.
 */
public class HfsPlusHardLinkDamagedTypeTest
{
    /** The offset of the Finder file type in a file record. */
    private static final int FILE_TYPE_OFFSET = 48;

    /** The offset of the flags in a file record; the 32 bits written there also cover the zero reserved field. */
    private static final int FLAGS_OFFSET = 2;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testUntypedLinkReadsItsINode() throws Exception
    {
        byte[] expected = readLink(HfsPlusImageEditor.open(FILES_IMAGE));
        byte[] actual = readLink(untypedLink());

        assertThat(actual.length, is(1933));
        assertThat("same content", Arrays.equals(actual, expected), is(true));
    }

    @Test
    public void testUntypedLinkWhoseINodeIsFoundOnlyByCnidReadsItsOwnData() throws Exception
    {
        // The private data directory is found, but under another CNID, so neither its listing nor the lookup by key
        // finds the inode; only the lookup by CNID would, and it is not used for an untyped link (as in 2.0.3).
        File testFile = untypedLink()
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDataDirectory() == null, is(false));
            HfsPlusFile link = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();

            assertThat(link.getHardLinkFile(), is(nullValue()));
            assertThat(link.isHardLinked(), is(false));
            assertThat(read(link).length, is(0));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testUntypedLinkWithoutINodeReadsItsOwnData() throws Exception
    {
        assertReadsItsOwnData(untypedLink().renameAll("iNode27", "xNode27"));
    }

    @Test
    public void testUntypedLinkWithoutPrivateDataDirectoryReadsItsOwnData() throws Exception
    {
        // Version 2.0.3 looked an untyped link up only when the private data directory was found.
        assertReadsItsOwnData(untypedLink().renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4"));
    }

    @Test
    public void testUntypedLinkWithoutTheFlagReadsItsOwnData() throws Exception
    {
        // Only the flag, not the reference number, says that an untyped file may be a link.
        File testFile = untypedLink()
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, 0)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();

            assertThat(link.getCatalogFile().getPermissions().getSpecial(), is(27L));
            assertThat(link.getHardLinkFile(), is(nullValue()));
            assertThat(read(link).length, is(0));
        }
        finally
        {
            testFile.delete();
        }
    }

    static HfsPlusImageEditor untypedLink() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, 0);
    }

    private void assertReadsItsOwnData(HfsPlusImageEditor editor) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = (HfsPlusFile) mount(device).getRootEntry().getDirectory().getEntry("arrest.txt")
                .getFile();

            assertThat((link.getCatalogFile().getFlags() & CatalogFile.FLAGS_HARDLINK_CHAIN) != 0, is(true));
            assertThat(link.getHardLinkFile(), is(nullValue()));
            assertThat(link.isHardLinked(), is(false));
            assertThat(link.getLength(), is(link.getCatalogFile().getDatas().getTotalSize()));
            assertThat(read(link).length, is(0));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * Reads the link arrest.txt from an image.
     */
    private byte[] readLink(HfsPlusImageEditor editor) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            return read(mount(device).getRootEntry().getDirectory().getEntry("arrest.txt").getFile());
        }
        finally
        {
            testFile.delete();
        }
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        HfsPlusFileSystemType type = fss.getFileSystemType(HfsPlusFileSystemType.ID);
        return type.create(device, true);
    }

    private static byte[] read(FSFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }
}
