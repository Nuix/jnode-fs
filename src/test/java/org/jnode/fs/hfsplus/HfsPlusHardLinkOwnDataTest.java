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
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;

/**
 * A file typed as a hard link file whose inode is not found, but whose own data fork is not empty (decided
 * 2026-12-15, BD1): a real link's own data fork is empty, so it is not taken as a link; it reads its own data, logs one
 * warning per instance, and {@link HfsPlusFile#isHardLinkTargetUnresolved()} is {@code true}. With an empty data fork
 * it still throws {@link MissingHardLinkTargetException} ({@link HfsPlusMissingHardLinkTargetTest}).
 *
 * <p>No image holds such a file, so arrest.txt (CNID 28) is given iNode27's data fork (the same blocks), and iNode27
 * is renamed so that no lookup finds it.</p>
 */
public class HfsPlusHardLinkOwnDataTest
{
    /** The flags of a file record and the zero reserved field after them: thread exists, no hard-link-chain flag. */
    private static final int FLAGS_OFFSET = 2;
    private static final long UNFLAGGED = 0x0002L << 16;
    private static final int INSTANCES = 100;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testTypedLinkWithOwnDataReadsItsOwnData() throws Exception
    {
        assertReadsOwnData(withOwnData());
    }

    @Test
    public void testPre105LinkWithOwnDataReadsItsOwnData() throws Exception
    {
        assertReadsOwnData(withOwnData()
            .setRecordField("arrest.txt", CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, UNFLAGGED));
    }

    private void assertReadsOwnData(HfsPlusImageEditor editor) throws Exception
    {
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            byte[] expected = read((HfsPlusFile) fs.getPrivateDataDirectory().getEntry("xNode27").getFile());

            for (int i = 0; i < INSTANCES; i++)
            {
                HfsPlusFile link = link(fs);
                assertThat(link.isHardLinkTargetUnresolved(), is(true));
                assertThat(link.isHardLinked(), is(false));
                assertThat(link.getHardLinkFile(), is(nullValue()));
                assertThat(link.getLength(), is(1933L));
                for (int j = 0; j < 2; j++)
                {
                    assertThat("its own data", Arrays.equals(read(link), expected), is(true));
                }
            }

            assertThat("one warning per instance",
                errors.linesContaining("WARN", "CNID 28", "iNode27 was not found", "content of its own"),
                is((long) INSTANCES));
            assertThat("no file name at warning level", errors.linesContaining("WARN", "arrest.txt"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    /**
     * @return the image with arrest.txt given iNode27's data fork, and iNode27 renamed.
     */
    private static HfsPlusImageEditor withOwnData() throws Exception
    {
        return HfsPlusImageEditor.open(FILES_IMAGE)
            .copyRecordBytes("iNode27", "arrest.txt", CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.DATA_FORK_OFFSET,
                HfsPlusImageEditor.FORK_LENGTH)
            .renameAll("iNode27", "xNode27");
    }

    private static HfsPlusFile link(HfsPlusFileSystem fs) throws Exception
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();
    }

    private static byte[] read(HfsPlusFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }
}
