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
package org.jnode.fs;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.util.Iterator;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.ext2.Ext2FileSystemType;
import org.jnode.fs.xfs.XfsFileSystemType;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * A directory load interrupted at any one of its reads throws an {@link IOException} that says so; it does not leave
 * entries out, or fail as damage does. The next call lists the whole directory.
 */
public class DirectoryLoadInterruptedPartWayTest
{
    private static final int MOST_READS_TRIED = 60;

    private File testFile;
    private InterruptedDevice device;

    @After
    public void tearDown() throws Exception
    {
        Thread.interrupted();
        device.close();
        testFile.delete();
    }

    @Test
    public void testExt4() throws Exception
    {
        assertThrownAtEachRead("org/jnode/fs/ext4/inline.dd", Ext2FileSystemType.class, Ext2FileSystemType.ID, null);
    }

    @Test
    public void testXfsBlockDirectory() throws Exception
    {
        assertThrownAtEachRead("org/jnode/fs/xfs/v4/dir_types_xfs_v4.img", XfsFileSystemType.class, XfsFileSystemType.ID, "block-dir");
    }

    @Test
    public void testXfsLeafDirectory() throws Exception
    {
        assertThrownAtEachRead("org/jnode/fs/xfs/v4/dir_types_xfs_v4.img", XfsFileSystemType.class, XfsFileSystemType.ID, "leaf-dir");
    }

    private <T extends FileSystemType<?>> void assertThrownAtEachRead(String image, Class<T> type, Class<T> id, String name) throws Exception
    {
        testFile = FileSystemTestUtils.getTestFile(image);
        device = new InterruptedDevice(testFile);
        T fileSystemType = FileSystemTestUtils.createFSService(type.getName()).getFileSystemType(id);
        int expected = count(open(fileSystemType, name));

        int thrown = 0;
        for (int read = 1; read <= MOST_READS_TRIED; read++)
        {
            FSDirectory directory = open(fileSystemType, name);
            device.interruptAt(read);
            try
            {
                count(directory);
                assertNotNull("read " + read + " was interrupted, and nothing was thrown", device.pending);
                break;
            }
            catch (IOException e)
            {
                thrown++;
                assertTrue("interrupt flag set at read " + read, Thread.interrupted());
            }
            assertEquals("entries on the next call after read " + read, expected, count(directory));
        }
        assertTrue("no read was interrupted", thrown > 0);
    }

    private FSDirectory open(FileSystemType<?> type, String name) throws Exception
    {
        FSDirectory root = type.create(device, true).getRootEntry().getDirectory();
        return name == null ? root : root.getEntry(name).getDirectory();
    }

    private static int count(FSDirectory directory) throws IOException
    {
        int count = 0;
        for (Iterator<? extends FSEntry> entries = directory.iterator(); entries.hasNext(); entries.next())
        {
            count++;
        }
        return count;
    }

    /**
     * A device that has one of its reads interrupted, without the thread's flag set, so that later reads would work.
     */
    private static final class InterruptedDevice extends FileDevice
    {
        private IOException pending;
        private int readsBefore;

        InterruptedDevice(File file) throws IOException
        {
            super(file, "r");
        }

        void interruptAt(int read)
        {
            pending = new InterruptedIOException("Interrupted read " + read);
            readsBefore = read - 1;
        }

        @Override
        public void read(long devOffset, ByteBuffer dest) throws IOException
        {
            if (pending != null && readsBefore-- == 0)
            {
                IOException failure = pending;
                pending = null;
                throw failure;
            }
            super.read(devOffset, dest);
        }
    }
}
