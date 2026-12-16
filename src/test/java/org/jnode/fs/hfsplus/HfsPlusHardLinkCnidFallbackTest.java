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
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FSFile;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * Hard links whose target is on the volume but cannot be found by name, so it is found by its CNID (the link
 * reference number) through its thread record.
 *
 * <p>Each test damages the catalog of a real image (see {@link HfsPlusImageEditor}) so that the private data
 * directory cannot be found, or lists nothing because its own CNID is changed, and checks that the link still reads
 * its target's real data. In the second case the target's thread record names the directory's old CNID, whose thread
 * record puts it in the root folder under the private directory's name, so it is taken.</p>
 */
public class HfsPlusHardLinkCnidFallbackTest
{
    private static final String PRIVATE_DIRECTORY_DATA = ".HFS+ Private Directory Data\r";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testFileHardLinkReadsINodeWhenPrivateDataDirectoryIsMissing() throws Exception
    {
        byte[] expected = readLink(HfsPlusImageEditor.open(FILES_IMAGE).save());

        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            FSDirectory root = fs.getRootEntry().getDirectory();

            HfsPlusFile link = (HfsPlusFile) root.getEntry("arrest.txt").getFile();
            assertSameContent(read(link), expected);
            // The inode found by CNID, outside a known private data directory, is not taken for a link itself.
            HfsPlusFile found = link.getHardLinkFile();
            assertThat(found.getHardLinkFile(), is(nullValue()));
            assertThat(found.isHardLinkTargetUnresolved(), is(false));

            // The inode itself, still listed in the renamed directory, reads its own data.
            HfsPlusFile inode = (HfsPlusFile) root.getEntry("\u0000\u0000\u0000\u0000HFS+ Private Dat4")
                .getDirectory().getEntry("iNode27").getFile();
            assertThat(inode.isHardLinked(), is(false));
            assertSameContent(read(inode), expected);
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFileHardLinkReadsINodeWhenPrivateDataDirectoryHasAnotherCnid() throws Exception
    {
        byte[] expected = readLink(HfsPlusImageEditor.open(FILES_IMAGE).save());

        // The directory's own CNID points at nothing, so listing it finds no iNode27.
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDataDirectory().getEntry("iNode27"), is(nullValue()));

            assertSameContent(read(fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile()), expected);
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryHardLinkListsTargetWhenPrivateDirectoryDataDirectoryIsMissing() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .renameAll(PRIVATE_DIRECTORY_DATA, ".HFS+ Private Directory Dat4\r")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDirectoryDataDirectory(), is(nullValue()));
            FSDirectory root = fs.getRootEntry().getDirectory();

            assertListsTheTargetsFile(root.getEntry("dir1").getDirectory().getEntry("clone").getDirectory());

            // The target itself, still listed in the renamed directory, lists its own contents.
            assertListsTheTargetsFile(root.getEntry(".HFS+ Private Directory Dat4\r").getDirectory()
                .getEntry("dir_25").getDirectory());
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryHardLinkListsTargetWhenPrivateDirectoryDataDirectoryHasAnotherCnid() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE)
            .setRecordField(PRIVATE_DIRECTORY_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET,
                0x7fff0000L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDirectoryDataDirectory().getEntry("dir_25"), is(nullValue()));

            FSDirectory root = fs.getRootEntry().getDirectory();
            assertListsTheTargetsFile(root.getEntry("dir2").getDirectory().getEntry("clone").getDirectory());
        }
        finally
        {
            testFile.delete();
        }
    }

    private void assertListsTheTargetsFile(FSDirectory directory) throws Exception
    {
        FSFile file = directory.getEntry("file.txt").getFile();
        assertThat(file.getLength(), is(38L));
        assertThat(directory.iterator().hasNext(), is(true));
    }

    /**
     * Reads the link arrest.txt from an image, then deletes the image.
     */
    private byte[] readLink(File image) throws Exception
    {
        try (FileDevice device = new FileDevice(image, "r"))
        {
            byte[] content = read(mount(device).getRootEntry().getDirectory().getEntry("arrest.txt").getFile());
            assertThat(content.length, is(1933));
            return content;
        }
        finally
        {
            image.delete();
        }
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        HfsPlusFileSystemType type = fss.getFileSystemType(HfsPlusFileSystemType.ID);
        return type.create(device, true);
    }

    private static void assertSameContent(byte[] actual, byte[] expected)
    {
        assertThat(actual.length, is(expected.length));
        assertThat("same content", Arrays.equals(actual, expected), is(true));
    }

    private static byte[] read(FSFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }
}
