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
import java.nio.channels.ClosedByInterruptException;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.jnode.fs.hfsplus.HfsPlusHardLinkCompressedOwnContentTest.NO_SUCH_INODE;
import static org.jnode.fs.hfsplus.HfsPlusHardLinkCompressedOwnContentTest.file;
import static org.jnode.fs.hfsplus.HfsPlusHardLinkCompressedOwnContentTest.typedAsALink;
import static org.junit.Assert.assertThrows;

/**
 * A file typed as a hard link file, with no inode and flagged compressed, whose decmpfs attribute cannot be read
 * because a damaged attributes B-tree fails with an unchecked exception: whether it has content of its own is unknown,
 * so it is taken as a link, and the failure is suppressed in the {@link MissingHardLinkTargetException}, as an
 * {@link java.io.IOException} is (see {@link HfsPlusHardLinkCompressedOwnContentTest}). An interruption while reading
 * the attribute stops the lookup with an {@link IllegalStateException} and sets the thread's interrupt flag.
 */
public class HfsPlusHardLinkCompressedFailureTest
{
    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testUncheckedFailureOfTheCompressedDataIsSuppressedInTheMissingTarget() throws Exception
    {
        File testFile = typedAsALink().save();
        try (AttributesFailingDevice device = new AttributesFailingDevice(testFile))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusFile file = file(fs);
            device.failAttributeReads(fs, new ArrayIndexOutOfBoundsException("damaged attributes node"));

            MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
                file::getLength);

            assertThat(failure.getTargetName(), is("iNode" + NO_SUCH_INODE));
            assertThat(failure.getSuppressed().length, is(1));
            assertThat(failure.getSuppressed()[0], is(instanceOf(ArrayIndexOutOfBoundsException.class)));
        }
        finally
        {
            testFile.delete();
        }
    }

    @Test
    public void testInterruptedReadOfTheCompressedDataStopsTheLookup() throws Exception
    {
        File testFile = typedAsALink().save();
        try (AttributesFailingDevice device = new AttributesFailingDevice(testFile))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusFile file = file(fs);
            device.failAttributeReads(fs, new ClosedByInterruptException());

            IllegalStateException failure = assertThrows(IllegalStateException.class, file::getLength);

            assertThat(Thread.interrupted(), is(true));
            assertThat(failure, is(instanceOf(IllegalStateException.class)));
            assertThat(failure instanceof MissingHardLinkTargetException, is(false));
            assertThat(failure.getCause(), is(instanceOf(ClosedByInterruptException.class)));
        }
        finally
        {
            Thread.interrupted();
            testFile.delete();
        }
    }
}
