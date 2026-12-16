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
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.junit.Assert.assertThrows;

/**
 * A private data directory whose listing failed to load (it reads as empty): that is a failed lookup, not "not
 * found", so a target the other lookups do not find is not remembered as missing; and the listing is not read again on
 * that volume, while the lookups by key and by CNID still run.
 *
 * <p>No image is known whose private directory listing fails while the rest of the catalog reads, so the listing
 * fails through {@link ListingOverrideFileSystem#unlisted()}.</p>
 */
public class HfsPlusPrivateListingFailureTest
{
    private FileSystemService fss;
    private File testFile;
    private FileDevice device;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @After
    public void tearDown() throws Exception
    {
        device.close();
        testFile.delete();
    }

    @Test
    public void testUnloadedListingIsAFailureAndTheMissingTargetIsNotRemembered() throws Exception
    {
        ListingOverrideFileSystem fs = mount(HfsPlusImageEditor.open(FILES_IMAGE).renameAll("iNode27", "xNode27"));

        MissingHardLinkTargetException failure = HfsPlusMissingHardLinkTargetTest.failureOf(link(fs, "arrest.txt"));
        assertThat(failure.getCause(), is(notNullValue()));
        assertThat(failure.getMessage(),
            containsString("the listing of the private data directory could not be loaded"));

        // Not remembered as missing: a new instance looks again, and fails the same way.
        MissingHardLinkTargetException again = HfsPlusMissingHardLinkTargetTest.failureOf(link(fs, "arrest.txt"));
        assertThat(again.getCause(), is(notNullValue()));
    }

    @Test
    public void testUnloadedListingIsNotReadAgainAndTheINodeIsFoundByKey() throws Exception
    {
        ListingOverrideFileSystem fs = mount(HfsPlusImageEditor.open(FILES_IMAGE));
        try (StandardErrorCapture errors = new StandardErrorCapture())
        {
            assertThat(link(fs, "arrest.txt").getLength(), is(1933L));
            assertThat(fs.lookups("iNode27"), is(1));

            for (int i = 0; i < 100; i++)
            {
                assertThat(link(fs, "arrest.txt").getLength(), is(1933L));
                assertThat(link(fs, "diapers.txt").getLength(), is(1933L));
            }
            assertThat("the listing is not read again", fs.lookups("iNode27"), is(1));
            assertThat("one warning per volume, not per link or instance",
                errors.linesContaining("could not be loaded"), is(1L));
            assertThat(errors.linesContaining("WARN", "could not be loaded", "not read again on this volume"), is(1L));
        }
    }

    @Test
    public void testInterruptedLoadIsNotRememberedAndTheNextLookupListsAgain() throws Exception
    {
        ListingOverrideFileSystem fs = mount(HfsPlusImageEditor.open(FILES_IMAGE)).interruptingNextListing();
        HfsPlusFile link = link(fs, "arrest.txt");

        IllegalStateException interrupted = assertThrows(IllegalStateException.class, link::getLength);
        assertThat(interrupted instanceof MissingHardLinkTargetException, is(false));
        assertThat("interrupt flag kept", Thread.interrupted(), is(true));
        assertThat(fs.hardLinkLookups().isPrivateListingFailed(HardLinkTargets.Kind.INODE), is(false));

        assertThat(link.getLength(), is(1933L));
        assertThat("listed again", fs.lookups("iNode27"), is(2));
        assertThat(fs.hardLinkLookups().isPrivateListingFailed(HardLinkTargets.Kind.INODE), is(true));
    }

    private ListingOverrideFileSystem mount(HfsPlusImageEditor editor) throws Exception
    {
        testFile = editor.save();
        device = new FileDevice(testFile, "r");
        return new ListingOverrideFileSystem(device, fss).unlisted();
    }

    private static HfsPlusFile link(HfsPlusFileSystem fs, String name) throws Exception
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(name).getFile();
    }
}
