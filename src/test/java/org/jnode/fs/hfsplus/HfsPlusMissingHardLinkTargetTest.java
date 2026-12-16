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
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

/**
 * Hard links whose target is really gone, as on a damaged or partly imaged volume: neither the private data
 * directory nor the target's thread record leads to it.
 *
 * <p>No real image with a missing target is known, so each test damages the catalog of a real image with hard links
 * (see {@link HfsPlusImageEditor}). A renamed target no longer carries the name {@code iNode<n>} or {@code dir_<n>}
 * in its thread record either, so the lookup by CNID must not take it.</p>
 */
public class HfsPlusMissingHardLinkTargetTest
{
    static final String FILES_IMAGE = "org/jnode/fs/hfsplus/hard-linked-files.dmg";
    static final String DIRECTORIES_IMAGE = "org/jnode/fs/hfsplus/hard-linked-directories.dmg";
    static final String PRIVATE_DATA = "\u0000\u0000\u0000\u0000HFS+ Private Data";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testFileHardLinkWithRenamedINodeFailsNamingTheINode() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll("iNode27", "xNode27").save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            HfsPlusFile link = (HfsPlusFile) root.getEntry("arrest.txt").getFile();

            assertFailsNaming(link, "iNode27", "arrest.txt");

            // The other files on the volume still read, the renamed inode among them.
            assertThat(root.getEntry(".DS_Store").getFile().getLength(), is(6148L));
            FSDirectory privateData = root.getEntry(PRIVATE_DATA).getDirectory();
            assertThat(privateData.getEntry("xNode27").getFile().getLength(), is(1933L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFileHardLinkWithINodeAndThreadRecordGoneFailsNamingTheINode() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .moveThreadRecord(27, 0x7fff0001L)
            .renameAll("iNode27", "xNode27")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            assertFailsNaming((HfsPlusFile) root.getEntry("diapers.txt").getFile(), "iNode27", "diapers.txt");
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFileHardLinkWithoutPrivateDataDirectoryOrINodeFailsRatherThanReadingNothing() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .renameAll("iNode27", "xNode27")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = mount(device);
            assertThat(fs.getPrivateDataDirectory() == null, is(true));
            HfsPlusFile link = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();

            assertFailsNaming(link, "iNode27", "arrest.txt");
            assertThat(failureOf(link).getMessage(), containsString("the private data directory was not found"));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testDirectoryHardLinkWithRenamedTargetFailsNamingTheTarget() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).renameAll("dir_25", "xir_25").save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            FSDirectory root = mount(device).getRootEntry().getDirectory();
            FSDirectory dir1 = root.getEntry("dir1").getDirectory();

            // The link itself is still listed; listing its contents is what needs the target.
            MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
                () -> dir1.getEntry("clone").getDirectory().iterator());
            assertThat(failure.getTargetName(), is("dir_25"));
            assertThat(failure.getMessage(), containsString("dir_25"));
            assertThat(failure.getMessage(), containsString("clone"));

            // The rest of the volume still reads.
            assertThat(root.getEntry(".DS_Store").getFile().getLength(), is(6148L));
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

    /**
     * Asserts that both the length and the content of a hard link fail with a {@link MissingHardLinkTargetException}
     * naming the target and the link.
     */
    static void assertFailsNaming(HfsPlusFile link, String target, String linkName)
    {
        MissingHardLinkTargetException lengthFailure =
            assertThrows(MissingHardLinkTargetException.class, link::getLength);
        assertThat(lengthFailure.getMessage(), containsString(target));
        assertThat(lengthFailure.getMessage(), containsString(linkName));
        assertThat(lengthFailure.getTargetName(), is(target));
        assertThat(lengthFailure.getLinkCnid(), is(link.getCatalogFile().getFileId().getId()));

        MissingHardLinkTargetException readFailure =
            assertThrows(MissingHardLinkTargetException.class, () -> link.read(0, ByteBuffer.allocate(16)));
        assertThat(readFailure.getMessage(), containsString(target));
    }

    /**
     * @return the exception that looking up the link's target throws.
     */
    static MissingHardLinkTargetException failureOf(HfsPlusFile link)
    {
        return assertThrows(MissingHardLinkTargetException.class, link::getHardLinkFile);
    }
}
