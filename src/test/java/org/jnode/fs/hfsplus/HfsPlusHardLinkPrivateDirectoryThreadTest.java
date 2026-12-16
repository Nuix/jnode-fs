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
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * When the private data directory's folder record carries a damaged CNID, the lookup by CNID takes iNode27 only if the
 * folder its thread record names (CNID 18) is the private data directory by its own thread record: a folder thread
 * record, in the root folder, under the private data directory's name. (The case where it is, and the inode is read,
 * is in {@link HfsPlusHardLinkCnidFallbackTest}.)
 */
public class HfsPlusHardLinkPrivateDirectoryThreadTest
{
    private static final long PRIVATE_DATA_CNID = 18;
    private static final long FSEVENTSD_CNID = 21;

    /** The offset of the low 16 bits of the parent ID in a thread record. */
    private static final int THREAD_PARENT_LOW = 6;

    /** The offset of the name length in a thread record. */
    private static final int THREAD_NAME_LENGTH = 8;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testParentNamedLikeThePrivateDirectoryOutsideTheRootIsNotTaken() throws Exception
    {
        File testFile = withDamagedPrivateDirectoryCnid()
            .setThreadRecordShort(PRIVATE_DATA_CNID, THREAD_PARENT_LOW, (int) FSEVENTSD_CNID)
            .save();
        assertLinkFails(testFile,
            "no file record with CNID 27, other than the link, is named iNode27 in the private data directory");
    }

    @Test
    public void testParentWithAFileThreadRecordIsNotTaken() throws Exception
    {
        File testFile = withDamagedPrivateDirectoryCnid()
            .setThreadRecordShort(PRIVATE_DATA_CNID, 0, CatalogFile.RECORD_TYPE_FILE_THREAD)
            .save();
        assertLinkFails(testFile,
            "no file record with CNID 27, other than the link, is named iNode27 in the private data directory");
    }

    @Test
    public void testDamagedParentThreadRecordIsARecordedFailure() throws Exception
    {
        File testFile = withDamagedPrivateDirectoryCnid()
            .setThreadRecordShort(PRIVATE_DATA_CNID, THREAD_NAME_LENGTH, 256)
            .save();
        MissingHardLinkTargetException failure = assertLinkFails(testFile,
            "The thread record for CNID 18 is damaged");
        assertThat(failure.getCause(), is(notNullValue()));
    }

    /**
     * The private data directory's folder record names CNID 0x7fff0000, so it lists nothing, and the thread record of
     * iNode27 names its real CNID, 18, as the parent.
     */
    private static HfsPlusImageEditor withDamagedPrivateDirectoryCnid() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .setRecordField(PRIVATE_DATA, CatalogFolder.RECORD_TYPE_FOLDER, HfsPlusImageEditor.ID_OFFSET, 0x7fff0000L);
    }

    private MissingHardLinkTargetException assertLinkFails(File testFile, String reason) throws Exception
    {
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            assertThat(fs.getPrivateDataDirectory(), is(notNullValue()));
            HfsPlusFile link = (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();

            HfsPlusMissingHardLinkTargetTest.assertFailsNaming(link, "iNode27", "arrest.txt");
            MissingHardLinkTargetException failure = HfsPlusMissingHardLinkTargetTest.failureOf(link);
            assertThat(failure.getMessage(), containsString(reason));
            return failure;
        }
        finally
        {
            testFile.delete();
        }
    }
}
