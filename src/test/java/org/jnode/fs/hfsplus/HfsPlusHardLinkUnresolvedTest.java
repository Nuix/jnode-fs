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
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;

/**
 * {@link HfsPlusFile#isHardLinkTargetUnresolved()}: true for a file flagged but not typed as a hard link whose inode
 * is not found, false otherwise; and such a file is looked up once per instance, whether a lookup failed with an
 * exception or the lookups found nothing.
 *
 * <p>arrest.txt is made untyped as in {@link HfsPlusHardLinkDamagedTypeTest}; its inode is iNode27.</p>
 */
public class HfsPlusHardLinkUnresolvedTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testUntypedLinkWithoutINodeIsUnresolvedAndNotLookedUpAgain() throws Exception
    {
        File testFile = withoutINode().save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            HfsPlusFile link = link(fs);

            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            assertThat(link.getLength(), is(link.getCatalogFile().getDatas().getTotalSize()));
            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            assertThat(fs.lookups("iNode27"), is(1));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testFailedLookupIsNotTriedAgainOnTheSameInstanceAndLogsNoFileName() throws Exception
    {
        File testFile = withoutINode().save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            fs.failing("iNode27", new IllegalStateException("failing"));
            HfsPlusFile link = link(fs);

            assertThat(link.getLength(), is(link.getCatalogFile().getDatas().getTotalSize()));
            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            assertThat(fs.lookups("iNode27"), is(1));
            assertThat(link(fs).isHardLinkTargetUnresolved(), is(true));
            assertThat("a new instance looks again", fs.lookups("iNode27"), is(2));

            assertThat(errors.linesContaining("CNID 28", "iNode27", "failing"), is(2L));
            assertThat("no file name in the log", errors.linesContaining("arrest.txt"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testOrdinaryFilesLinksAndINodesAreNotUnresolved() throws Exception
    {
        File testFile = HfsPlusHardLinkDamagedTypeTest.untypedLink().save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            ListingOverrideFileSystem fs = new ListingOverrideFileSystem(device, fss);
            FSDirectory root = fs.getRootEntry().getDirectory();

            HfsPlusFile ordinary = (HfsPlusFile) root.getEntry(".DS_Store").getFile();
            assertThat(ordinary.isHardLinkTargetUnresolved(), is(false));

            HfsPlusFile untypedWithINode = link(fs);
            assertThat(untypedWithINode.isHardLinkTargetUnresolved(), is(false));
            assertThat(untypedWithINode.getLength(), is(1933L));

            HfsPlusFile typed = (HfsPlusFile) root.getEntry("diapers.txt").getFile();
            assertThat(typed.isHardLinkTargetUnresolved(), is(false));
            assertThat(typed.getLength(), is(1933L));

            HfsPlusFile inode = (HfsPlusFile) root.getEntry(PRIVATE_DATA).getDirectory().getEntry("iNode27").getFile();
            assertThat(inode.isHardLinkTargetUnresolved(), is(false));
            assertThat(untypedWithINode.getHardLinkFile().isHardLinkTargetUnresolved(), is(false));
            assertThat(fs.lookups("iNode27"), is(2));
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

    private static HfsPlusImageEditor withoutINode() throws Exception
    {
        return HfsPlusHardLinkDamagedTypeTest.untypedLink().renameAll("iNode27", "xNode27");
    }
}
