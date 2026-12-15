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
import org.jnode.fs.hfsplus.HardLinkTargets.Kind;
import org.jnode.fs.hfsplus.catalog.CatalogNodeId;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * {@link HardLinkTargetLookup}: a listing of the private directory that fails with an unchecked exception does not stop
 * the later lookups, a failed lookup is logged when a later one finds the target, and the lookup by CNID does not take
 * the link itself.
 *
 * <p>No image is known whose listing fails that way, or whose lookup by key fails while the lookup by CNID does not, so
 * the listing fails through {@link ListingOverrideFileSystem} and the lookup by key in a subclass.</p>
 */
public class HardLinkTargetLookupFailureTest
{
    private static final CatalogNodeId REFERENCE = new CatalogNodeId(27);

    private File testFile;
    private FileDevice device;
    private ListingOverrideFileSystem fs;

    @Before
    public void setUp() throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
        testFile = HfsPlusImageEditor.open(FILES_IMAGE).save();
        device = new FileDevice(testFile, "r");
        fs = new ListingOverrideFileSystem(device, fss);
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testListingThatThrowsFallsBackToTheLookupByKeyAndIsLogged()
    {
        fs.failing("iNode27", new NullPointerException());
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusEntry inode = new HardLinkTargetLookup(fs, Kind.INODE)
                .find(REFERENCE, "arrest.txt", 28);

            assertThat(inode.getName(), is("iNode27"));
            assertThat("found by key, under the private directory", inode.getParent() == null, is(false));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "NullPointerException"), is(1L));
            assertThat("no file name in the log", errors.linesContaining("arrest.txt"), is(0L));
        }
    }

    @Test
    public void testListingThatThrowsIsTheCauseWhenNothingIsFound()
    {
        IllegalStateException listingFailure = new IllegalStateException("damaged key");
        fs.failing("iNode99", listingFailure);

        MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
            () -> new HardLinkTargetLookup(fs, Kind.INODE)
                .find(new CatalogNodeId(99), "arrest.txt", 28));

        assertThat(failure.getCause(), is(instanceOf(IOException.class)));
        assertThat(failure.getCause().getCause(), is(listingFailure));
        assertThat(failure.getMessage(), containsString("damaged key"));
    }

    @Test
    public void testFailedLookupByKeyIsLoggedWhenTheLookupByCnidFindsTheTarget()
    {
        fs.override("iNode27", null);
        HardLinkTargetLookup lookup = new HardLinkTargetLookup(fs, Kind.INODE)
        {
            @Override
            LeafRecord findInDirectory(HfsPlusDirectory directory, CatalogNodeId linkReference) throws IOException
            {
                throw new IOException("key lookup failed");
            }
        };
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusEntry inode = lookup.find(REFERENCE, "arrest.txt", 28);

            assertThat(inode.getName(), is("iNode27"));
            assertThat(errors.linesContaining("CNID 28", "iNode27", "key lookup failed"), is(1L));
            assertThat("no file name in the log", errors.linesContaining("arrest.txt"), is(0L));
        }
    }

    @Test
    public void testNothingIsLoggedWhenNoLookupFails()
    {
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            new HardLinkTargetLookup(fs, Kind.INODE).find(REFERENCE, "arrest.txt", 28);

            assertThat(errors.linesContaining("CNID 28"), is(0L));
        }
    }

    @Test
    public void testRecordFoundByCnidIsNotTakenWhenTheLinkPointsAtItself()
    {
        // The lookup by CNID only returns a record with the CNID it is given; here that CNID is the link's own. It is
        // made without the private directory: iNode27's thread record names it, where the lookup by key answers.
        fs.override("iNode28", null);
        HardLinkTargetLookup lookup = new HardLinkTargetLookup(fs, Kind.INODE)
        {
            @Override
            LeafRecord findByCnid(CatalogNodeId linkReference, HardLinkTargets.KeyLookup keyLookup) throws IOException
            {
                return HardLinkTargets.findByCnid(fs, Kind.INODE, REFERENCE, null, keyLookup);
            }
        };

        MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
            () -> lookup.find(new CatalogNodeId(28), "arrest.txt", 28));

        assertThat(failure.getMessage(), containsString("the record with CNID 28 is the link's own"));
    }
}
