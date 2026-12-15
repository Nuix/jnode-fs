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
import org.jnode.fs.FSEntry;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.DIRECTORIES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.PRIVATE_DATA;
import static org.junit.Assert.assertThrows;

/**
 * The cost of a broken hard link does not grow with the number of {@link HfsPlusFile} and {@link HfsPlusDirectory}
 * instances made for it, as callers make several per item: a target that no lookup found, and a private directory that
 * is not there, are remembered for the volume. The device reads are counted; each catalog node read is one read.
 */
public class HfsPlusHardLinkLookupCostTest
{
    private static final int INSTANCES = 10_000;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test(timeout = 120000)
    public void testMissingINodeIsLookedUpOncePerVolume() throws Exception
    {
        assertFileLinkCostIsBounded(HfsPlusImageEditor.open(FILES_IMAGE).renameAll("iNode27", "xNode27"),
            "missing iNode27");
    }

    @Test(timeout = 120000)
    public void testMissingINodeWithoutPrivateDirectoryIsLookedUpOncePerVolume() throws Exception
    {
        assertFileLinkCostIsBounded(HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4")
            .renameAll("iNode27", "xNode27"), "missing iNode27, no private directory");
    }

    @Test(timeout = 120000)
    public void testLinkFoundByCnidWithoutPrivateDirectoryDoesNotListTheRootAgain() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll(PRIVATE_DATA, "\u0000\u0000\u0000\u0000HFS+ Private Dat4").save();
        try (CountingFileDevice device = new CountingFileDevice(testFile))
        {
            HfsPlusEntry entry = linkEntry(device);
            new HfsPlusFile(entry).getLength();
            long start = System.nanoTime();
            long before = device.reads;
            for (int i = 0; i < INSTANCES; i++)
            {
                assertThat(new HfsPlusFile(entry).getLength(), is(1933L));
            }
            long perInstance = (device.reads - before) / INSTANCES;
            probe("found by CNID, no private directory", start, device.reads - before);
            // The lookup by CNID: two descents of a one-level catalog; the root is not listed again.
            assertThat(perInstance, is(lessThanOrEqualTo(2L)));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test(timeout = 120000)
    public void testMissingDirectoryTargetIsLookedUpOncePerVolume() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(DIRECTORIES_IMAGE).renameAll("dir_25", "xir_25").save();
        try (CountingFileDevice device = new CountingFileDevice(testFile))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            FSEntry clone = fs.getRootEntry().getDirectory().getEntry("dir1").getDirectory().getEntry("clone");
            HfsPlusEntry entry = (HfsPlusEntry) clone;
            MissingHardLinkTargetException first = assertThrows(MissingHardLinkTargetException.class,
                () -> new HfsPlusDirectory(entry).iterator());
            long start = System.nanoTime();
            long before = device.reads;
            for (int i = 0; i < INSTANCES; i++)
            {
                MissingHardLinkTargetException again = assertThrows(MissingHardLinkTargetException.class,
                    () -> new HfsPlusDirectory(entry).iterator());
                assertThat(again.getMessage(), is(first.getMessage()));
            }
            probe("missing dir_25", start, device.reads - before);
            assertThat(device.reads - before, is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private void assertFileLinkCostIsBounded(HfsPlusImageEditor editor, String what) throws Exception
    {
        File testFile = editor.save();
        try (CountingFileDevice device = new CountingFileDevice(testFile))
        {
            HfsPlusEntry entry = linkEntry(device);
            MissingHardLinkTargetException first = assertThrows(MissingHardLinkTargetException.class,
                () -> new HfsPlusFile(entry).getLength());
            long start = System.nanoTime();
            long before = device.reads;
            for (int i = 0; i < INSTANCES; i++)
            {
                MissingHardLinkTargetException again = assertThrows(MissingHardLinkTargetException.class,
                    () -> new HfsPlusFile(entry).read(0, ByteBuffer.allocate(16)));
                assertThat(again.getMessage(), is(first.getMessage()));
            }
            probe(what, start, device.reads - before);
            assertThat(device.reads - before, is(0L));
        }
        finally
        {
            testFile.delete();
        }
    }

    private HfsPlusEntry linkEntry(FileDevice device) throws Exception
    {
        HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
        return (HfsPlusEntry) fs.getRootEntry().getDirectory().getEntry("arrest.txt");
    }

    private static void probe(String what, long start, long reads)
    {
        System.out.println("Timing probe, " + what + ": " + INSTANCES + " new instances in " +
            (System.nanoTime() - start) / 1_000_000 + " ms, " + reads + " device reads");
    }
}
