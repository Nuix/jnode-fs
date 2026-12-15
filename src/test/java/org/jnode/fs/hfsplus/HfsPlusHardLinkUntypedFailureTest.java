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
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * A file flagged as a hard link but not typed as one (arrest.txt made untyped as in
 * {@link HfsPlusHardLinkDamagedTypeTest}) whose inode cannot be found: a lookup that keeps failing is made, and logged,
 * once per {@link HfsPlusFile} instance however often the file is read; and on a volume without a private data
 * directory the file is unresolved without a lookup.
 */
public class HfsPlusHardLinkUntypedFailureTest
{
    private static final int CALLS = 200;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLookupThatKeepsFailingIsMadeOncePerInstance() throws Exception
    {
        File testFile = HfsPlusHardLinkDamagedTypeTest.untypedLink().renameAll("iNode27", "xNode27").save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            fs.failing("iNode27", new IllegalStateException("persistent"));
            HfsPlusFile link = link(fs);
            long ownLength = link.getCatalogFile().getDatas().getTotalSize();

            for (int i = 0; i < CALLS; i++)
            {
                assertThat(link.getLength(), is(ownLength));
                link.read(0, ByteBuffer.allocate((int) ownLength));
                assertThat(link.isHardLinked(), is(false));
                assertThat(link.isHardLinkTargetUnresolved(), is(true));
            }

            assertThat(fs.lookups("iNode27"), is(1));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "persistent"), is(1L));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "hard link flag"), is(1L));

            // A new instance looks again, once.
            HfsPlusFile again = link(fs);
            for (int i = 0; i < CALLS; i++)
            {
                assertThat(again.getLength(), is(ownLength));
            }
            assertThat(again.isHardLinkTargetUnresolved(), is(true));
            assertThat(fs.lookups("iNode27"), is(2));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "persistent"), is(2L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testUntypedLinkOnAVolumeWithoutPrivateDataDirectoryIsUnresolved() throws Exception
    {
        File testFile = HfsPlusHardLinkDamagedTypeTest.untypedLink()
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            assertThat(fs.getPrivateDataDirectory(), is(nullValue()));
            HfsPlusFile link = link(fs);

            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            assertThat(link.getHardLinkFile(), is(nullValue()));
            assertThat(link.isHardLinked(), is(false));
            assertThat(link.getLength(), is(link.getCatalogFile().getDatas().getTotalSize()));
            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "hard link flag"), is(1L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static HfsPlusFile link(HfsPlusFileSystem fs) throws Exception
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry("arrest.txt").getFile();
    }
}
