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
import java.io.IOException;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * When the root entry cannot be read to find the private data directory, the private data directory is looked up by
 * key; if that finds nothing (here it is renamed), a hard link's lookup goes on without it: the lookup by CNID still
 * runs, and the failure is the cause of a missing target.
 *
 * <p>No image is known whose root entry fails to read while the rest of the catalog reads, so the file system's
 * {@link HfsPlusFileSystem#getRootEntry()} fails once the link's entry has been read.</p>
 */
public class HfsPlusHardLinkRootFailureTest
{
    private static final String RENAMED_PRIVATE_DATA = "\u0000\u0000\u0000\u0000HFS+ Private Dat4";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLinkReadsINodeFoundByCnid() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).renameAll(PRIVATE_DATA, RENAMED_PRIVATE_DATA).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootFailingFileSystem fs = new RootFailingFileSystem(device);
            HfsPlusFile link = fs.linkWithRootFailing("arrest.txt");

            assertThat(link.getLength(), is(1933L));
            assertThat(errors.linesContaining("CNID 28", "Error finding the private data directory"), is(1L));
            assertThrows(IllegalStateException.class, fs::getPrivateDataDirectory);
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testRootFailureIsTheCauseOfAMissingTarget() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, RENAMED_PRIVATE_DATA)
            .renameAll("iNode27", "xNode27")
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFile link = new RootFailingFileSystem(device).linkWithRootFailing("arrest.txt");

            MissingHardLinkTargetException failure = HfsPlusMissingHardLinkTargetTest.failureOf(link);
            assertThat(failure.getMessage(), containsString("Error finding the private data directory"));
            assertThat(failure.getCause().getCause().getMessage(), is("root unreadable"));

            // Not remembered as missing: the next call looks again.
            assertThat(HfsPlusMissingHardLinkTargetTest.failureOf(link).getCause() == null, is(false));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testUntypedLinkReadsItsOwnDataAndIsLookedUpAgainByANewInstance() throws Exception
    {
        File testFile = HfsPlusHardLinkDamagedTypeTest.untypedLink()
            .renameAll(PRIVATE_DATA, RENAMED_PRIVATE_DATA)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootFailingFileSystem fs = new RootFailingFileSystem(device);
            HfsPlusFile link = fs.linkWithRootFailing("arrest.txt");

            assertThat(link.getLength(), is(link.getCatalogFile().getDatas().getTotalSize()));
            assertThat(link.isHardLinkTargetUnresolved(), is(true));
            // Looked up although the private data directory is not known: the failure is logged, and so is the
            // outcome, as a failed lookup rather than a missing inode.
            assertThat(errors.linesContaining("WARN", "CNID 28", "Error finding the private data directory"),
                is(1L));
            assertThat(errors.linesContaining("WARN", "CNID 28", "iNode27 could not be looked up (a lookup failed)"),
                is(1L));
            int before = fs.rootReads;
            link.getHardLinkFile();
            assertThat("not looked up again by the same instance", fs.rootReads, is(before));
            assertThat(new HfsPlusFile(link.getEntry()).isHardLinkTargetUnresolved(), is(true));
            assertThat("looked up again by a new instance", fs.rootReads, is(before + 1));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testPrivateDataDirectoryIsFoundByKeyWhenTheRootEntryCannotBeRead() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            RootFailingFileSystem fs = new RootFailingFileSystem(device);
            HfsPlusFile link = fs.linkWithRootFailing("arrest.txt");

            assertThat(link.getLength(), is(1933L));
            assertThat(fs.getPrivateDataDirectory().getDirectoryId(), is("18"));
            assertThat(errors.linesContaining("WARN", "could not be read (java.io.IOException: root unreadable)",
                "found by key"), is(1L));
            assertThat(errors.linesContaining("Error finding the private data directory"), is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private class RootFailingFileSystem extends HfsPlusFileSystem
    {
        private boolean failing;
        int rootReads;

        RootFailingFileSystem(FileDevice device) throws Exception
        {
            super(device, true, fss.getFileSystemType(HfsPlusFileSystemType.ID));
            read();
        }

        HfsPlusFile linkWithRootFailing(String name) throws IOException
        {
            HfsPlusEntry entry = new HfsPlusEntry(this, null, name,
                getCatalog().getRecord(new CatalogNodeId(2), new HfsUnicodeString(name)));
            failing = true;
            return new HfsPlusFile(entry);
        }

        @Override
        public HfsPlusEntry getRootEntry() throws IOException
        {
            rootReads++;
            if (failing)
            {
                throw new IOException("root unreadable");
            }
            return super.getRootEntry();
        }
    }
}
