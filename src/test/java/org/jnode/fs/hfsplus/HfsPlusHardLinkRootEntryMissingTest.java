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
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * A volume whose root folder record cannot be found, so that the root entry is {@code null}: the private data
 * directory is still found by key, and links read their inodes. When the lookup by key finds nothing too (here the
 * private data directory is renamed), looking for it fails with an unchecked exception (a
 * {@link NullPointerException}, as in version 2.0.3), a hard link's lookup goes on without it, and the lookup by CNID
 * finds the inode.
 */
public class HfsPlusHardLinkRootEntryMissingTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testRootEntryThatCannotBeMadeStillLetsTheLinkReadItsINodeFoundByCnid() throws Exception
    {
        // The root folder's record is keyed under another parent, so the file system finds no root entry; the
        // private data directory is renamed, so the lookup by key finds nothing, and the lookup of the private data
        // directory fails with an unchecked exception (a NullPointerException).
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .edit(rootFolderKeyedUnder(volumeName(), 0x7fff0001))
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getRootEntry() == null, is(true));
            assertThat(linkOutsideTheRoot(fs).getLength(), is(1933L));
            assertThat(errors.linesContaining("CNID 28", "Error finding the private data directory",
                "NullPointerException"), is(1L));
            assertThrows(NullPointerException.class, fs::getPrivateDataDirectory);
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testRootEntryThatCannotBeMadeStillLetsThePrivateDataDirectoryBeFoundByKey() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).edit(rootFolderKeyedUnder(volumeName(), 0x7fff0001))
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getRootEntry() == null, is(true));
            assertThat(linkOutsideTheRoot(fs).getLength(), is(1933L));
            assertThat(fs.getPrivateDataDirectory().getDirectoryId(), is("18"));
            assertThat(errors.linesContaining("WARN", "could not be read (java.lang.NullPointerException",
                "found by key"), is(1L));
            assertThat(errors.linesContaining("Error finding the private data directory"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static HfsPlusFile linkOutsideTheRoot(HfsPlusFileSystem fs) throws Exception
    {
        return new HfsPlusFile(new HfsPlusEntry(fs, null, "arrest.txt",
            fs.getCatalog().getRecord(new CatalogNodeId(2), new HfsUnicodeString("arrest.txt"))));
    }

    private String volumeName() throws Exception
    {
        File intact = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(intact, "r"))
        {
            return mount(device).getVolumeName();
        }
        finally
        {
            intact.delete();
        }
    }

    /**
     * Changes the parent CNID (1) before the volume name, in the root folder record's key and in its thread record.
     */
    private static Consumer<byte[]> rootFolderKeyedUnder(String volumeName, int parent)
    {
        byte[] name = volumeName.getBytes(StandardCharsets.UTF_16BE);
        byte[] pattern = ByteBuffer.allocate(6 + name.length).putInt(1).putShort((short) volumeName.length()).put(name)
            .array();
        return image -> {
            int changed = 0;
            for (int i = 0; i <= image.length - pattern.length; i++)
            {
                if (startsWith(image, i, pattern))
                {
                    ByteBuffer.wrap(image, i, 4).putInt(parent);
                    changed++;
                }
            }
            assertThat("root folder records found", changed > 0, is(true));
        };
    }

    private static boolean startsWith(byte[] image, int offset, byte[] pattern)
    {
        for (int j = 0; j < pattern.length; j++)
        {
            if (image[offset + j] != pattern[j])
            {
                return false;
            }
        }
        return true;
    }

    private HfsPlusFileSystem mount(FileDevice device) throws Exception
    {
        return fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }
}
