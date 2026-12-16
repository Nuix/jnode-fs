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
import java.nio.ByteBuffer;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.hfsplus.extent.ExtentDescriptor;

/**
 * A device whose reads of the attributes file's first extent fail with a given exception, once
 * {@link #failAttributeReads} is called: an {@link IOException} for an unreadable device, an unchecked exception for a
 * damaged attributes B-tree whose reader fails unchecked.
 */
final class AttributesFailingDevice extends FileDevice
{
    private long failFrom = Long.MAX_VALUE;
    private long failTo = Long.MAX_VALUE;
    private Exception failure;

    AttributesFailingDevice(File file) throws IOException
    {
        super(file, "r");
    }

    /**
     * @param failure an {@link IOException} or a {@link RuntimeException}, thrown by each read of the extent.
     */
    void failAttributeReads(HfsPlusFileSystem fs, Exception failure)
    {
        int blockSize = fs.getVolumeHeader().getBlockSize();
        ExtentDescriptor extent = fs.getVolumeHeader().getAttributesFile().getExtent(0);
        failFrom = extent.getStartOffset(blockSize);
        failTo = failFrom + extent.getBlockCount() * blockSize;
        this.failure = failure;
    }

    @Override
    public void read(long devOffset, ByteBuffer dest) throws IOException
    {
        if (devOffset < failTo && devOffset + dest.remaining() > failFrom)
        {
            if (failure instanceof IOException)
            {
                throw (IOException) failure;
            }
            throw (RuntimeException) failure;
        }
        super.read(devOffset, dest);
    }
}
