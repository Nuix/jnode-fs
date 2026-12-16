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
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.HardLinkLookupMemory.Scope;
import org.jnode.fs.hfsplus.HardLinkTargets.Kind;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * {@link HardLinkLookupMemory}: missing targets are remembered per target, or per link when a lookup rejected the link
 * itself, and no more than {@link HardLinkLookupMemory#MAX_MISSING_TARGETS} per volume; and the cost of looking up one
 * more broken link does not grow with the number of broken links. The device reads are counted on a real image
 * (a one-level catalog, so each descent of the catalog B-tree is one read).
 */
public class HardLinkLookupMemoryTest
{
    private static final int LINKS = HardLinkLookupMemory.MAX_MISSING_TARGETS + 5_000;
    private static final long FIRST_REFERENCE = 1_000_000;

    private File testFile;
    private CountingFileDevice device;
    private HfsPlusFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        device = new CountingFileDevice(testFile);
        fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test(timeout = 300000)
    public void testManyBrokenLinksCostTheSamePerLinkAndAreRememberedUpToTheBound()
    {
        // The first lookup lists the root and the private data directory, once per volume.
        missing(FIRST_REFERENCE - 1, 28);
        long start = System.nanoTime();
        long mostReads = 0;
        for (int i = 0; i < LINKS; i++)
        {
            long before = device.reads;
            missing(FIRST_REFERENCE + i, 28);
            mostReads = Math.max(mostReads, device.reads - before);
        }
        System.out.println("Timing probe, " + LINKS + " distinct missing targets in " +
            (System.nanoTime() - start) / 1_000_000 + " ms, at most " + mostReads + " device reads per link");

        // The key lookup and the CNID lookup: one descent each, whatever the number of broken links before.
        assertThat(mostReads, is(lessThanOrEqualTo(2L)));
        assertThat(fs.hardLinkLookups().missingTargetCount(), is(HardLinkLookupMemory.MAX_MISSING_TARGETS));

        long before = device.reads;
        missing(FIRST_REFERENCE, 29);
        assertThat("remembered: no read", device.reads - before, is(0L));
        missing(FIRST_REFERENCE + LINKS - 1, 29);
        assertThat("past the bound: looked up again", device.reads - before, is(greaterThan(0L)));
    }

    @Test
    public void testMissingTargetIsRememberedForEveryLinkToIt()
    {
        missing(99, 28);
        long before = device.reads;

        MissingHardLinkTargetException failure = missing(99, 29);

        assertThat(device.reads - before, is(0L));
        assertThat(failure.getLinkCnid(), is(29L));
        assertThat(failure.getMessage(), containsString("link-29 (CNID 29)"));
        assertThat(failure.getMessage(), containsString("no file record with CNID 99, other than the link, is named"));
    }

    @Test
    public void testTargetRejectedAsTheLinkItselfIsRememberedForThatLinkOnly()
    {
        // A link whose own CNID is 27 rejects iNode27 (CNID 27) in every lookup. The lookup by CNID reads only the
        // thread record, which puts iNode27 in the private data directory, where the lookup by key read it: two reads.
        missing(99, 28);
        long before = device.reads;
        MissingHardLinkTargetException failure = missing(27, 27);
        assertThat(device.reads - before, is(2L));
        assertThat(failure.getMessage(), containsString(
            "no file record with CNID 27, other than the link, is named iNode27 in the private data directory"));

        HfsPlusEntry inode = new HardLinkTargetLookup(fs, Kind.INODE).find(new CatalogNodeId(27), "arrest.txt", 28);
        assertThat(inode.getName(), is("iNode27"));
        assertThat(fs.hardLinkLookups().knownMissingTarget(Kind.INODE, new CatalogNodeId(27), Scope.WITH_CNID, 27)
            == null, is(false));
    }

    @Test
    public void testLinkWithCnidZeroIsNotTakenForEveryLink()
    {
        MissingReasons aboutTheLink = new MissingReasons();
        aboutTheLink.addForTheLinkItself(MissingReasons.Reason.NOT_KEYED);
        HardLinkLookupMemory memory = new HardLinkLookupMemory();
        CatalogNodeId reference = new CatalogNodeId(27);

        memory.rememberMissingTarget(Kind.INODE, reference, Scope.WITH_CNID, 0, aboutTheLink);

        assertThat(memory.knownMissingTarget(Kind.INODE, reference, Scope.WITH_CNID, 0) == null, is(false));
        assertThat("not for another link", memory.knownMissingTarget(Kind.INODE, reference, Scope.WITH_CNID, 28),
            is(nullValue()));
    }

    @Test
    public void testHeapPerRememberedTarget()
    {
        HardLinkLookupMemory memory = new HardLinkLookupMemory();
        MissingReasons reasons = new MissingReasons();
        reasons.add(MissingReasons.Reason.NOT_LISTED);
        long before = usedHeap();
        for (int i = 0; i < HardLinkLookupMemory.MAX_MISSING_TARGETS; i++)
        {
            memory.rememberMissingTarget(Kind.INODE, new CatalogNodeId(FIRST_REFERENCE + i), Scope.WITH_CNID, 28,
                reasons);
        }
        long used = usedHeap() - before;
        System.out.println("Memory probe: " + memory.missingTargetCount() + " missing targets in about " +
            used / 1024 + " KiB, " + used / memory.missingTargetCount() + " bytes each");
        assertThat(memory.missingTargetCount(), is(HardLinkLookupMemory.MAX_MISSING_TARGETS));
    }

    private MissingHardLinkTargetException missing(long reference, long linkCnid)
    {
        return assertThrows(MissingHardLinkTargetException.class, () -> new HardLinkTargetLookup(fs, Kind.INODE)
            .find(new CatalogNodeId(reference), "link-" + linkCnid, linkCnid));
    }

    private static long usedHeap()
    {
        for (int i = 0; i < 3; i++)
        {
            System.gc();
        }
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }
}
