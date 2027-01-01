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
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.util.ArrayList;
import java.util.List;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.FileSystemType;
import org.jnode.fs.ext2.Ext2FileSystem;
import org.jnode.fs.ext2.Ext2FileSystemType;
import org.jnode.fs.service.FileSystemService;
import org.junit.After;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * A directory whose entries' load is interrupted throws the interruption, for HFS+ and for the file systems that share
 * {@link org.jnode.fs.spi.AbstractFSDirectory} (here ext4), rather than reading as empty; the next call loads it. Any
 * other failed load is logged and reads as empty, as before.
 */
public class DirectoryLoadInterruptTest
{
    private File testFile;
    private FailingDevice device;

    @After
    public void tearDown() throws Exception
    {
        Thread.interrupted();
        device.close();
        testFile.delete();
    }

    @Test
    public void testHfsPlusInterruptedLoad() throws Exception
    {
        assertInterruptionsAreThrown(hfsPlusRoot());
    }

    @Test
    public void testExt4InterruptedLoad() throws Exception
    {
        assertInterruptionsAreThrown(ext4Root());
    }

    @Test
    public void testHfsPlusFailedLoadReadsAsEmpty() throws Exception
    {
        assertOtherFailuresReadAsEmpty(hfsPlusRoot());
    }

    @Test
    public void testExt4FailedLoadReadsAsEmpty() throws Exception
    {
        assertOtherFailuresReadAsEmpty(ext4Root());
    }

    private void assertInterruptionsAreThrown(FSDirectory directory) throws Exception
    {
        assertThrown(directory, new ClosedByInterruptException(), true);
        assertThrown(directory, new IOException("Read failed", new InterruptedIOException()), false);
        assertThrown(directory, new IOException("Read failed while the flag was set"), true);

        assertTrue("the next call loads the entries", directory.iterator().hasNext());
    }

    private void assertThrown(FSDirectory directory, IOException failure, boolean setsFlag)
    {
        device.fail(failure, setsFlag);

        List<Throwable> causes = new ArrayList<>();
        for (Throwable t = assertThrows(IOException.class, directory::iterator); t != null; t = t.getCause())
        {
            causes.add(t);
        }
        assertThat(causes, hasItem(sameInstance(failure)));
        assertTrue("interrupt flag set", Thread.interrupted());
        device.fail(null, false);
    }

    private void assertOtherFailuresReadAsEmpty(FSDirectory directory) throws Exception
    {
        device.fail(new SocketTimeoutException("Read timed out"), false);
        assertFalse(directory.iterator().hasNext());
        assertFalse(Thread.currentThread().isInterrupted());

        device.fail(new IOException("Bad sector"), false);
        assertFalse(directory.iterator().hasNext());

        device.fail(null, false);
        assertTrue("the next call loads the entries", directory.iterator().hasNext());
    }

    private FSDirectory hfsPlusRoot() throws Exception
    {
        HfsPlusFileSystemType type = open("org/jnode/fs/hfsplus/compressed.dd", HfsPlusFileSystemType.class, HfsPlusFileSystemType.ID);
        return type.create(device, true).getRootEntry().getDirectory();
    }

    private FSDirectory ext4Root() throws Exception
    {
        Ext2FileSystemType type = open("org/jnode/fs/ext4/inline.dd", Ext2FileSystemType.class, Ext2FileSystemType.ID);
        Ext2FileSystem fs = type.create(device, true);
        return fs.getRootEntry().getDirectory();
    }

    private <T extends FileSystemType<?>> T open(String image, Class<T> type, Class<T> id) throws Exception
    {
        FileSystemService fss = FileSystemTestUtils.createFSService(type.getName());
        testFile = FileSystemTestUtils.getTestFile(image);
        device = new FailingDevice(testFile);
        T found = fss.getFileSystemType(id);
        assertEquals(type, found.getClass());
        return found;
    }

    /**
     * A device whose reads fail with a chosen exception, as an interrupted, slow or damaged one's do.
     */
    private static final class FailingDevice extends FileDevice
    {
        private IOException failure;
        private boolean setsFlag;

        FailingDevice(File file) throws IOException
        {
            super(file, "r");
        }

        void fail(IOException failure, boolean setsFlag)
        {
            this.failure = failure;
            this.setsFlag = setsFlag;
        }

        @Override
        public void read(long devOffset, ByteBuffer dest) throws IOException
        {
            if (failure != null)
            {
                if (setsFlag)
                {
                    Thread.currentThread().interrupt();
                }
                throw failure;
            }
            super.read(devOffset, dest);
        }
    }
}
