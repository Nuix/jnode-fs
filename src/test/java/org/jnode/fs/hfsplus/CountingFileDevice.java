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

/**
 * A read-only file device that counts its reads: each catalog node read is one read.
 */
final class CountingFileDevice extends FileDevice
{
    long reads;

    CountingFileDevice(File file) throws IOException
    {
        super(file, "r");
    }

    @Override
    public void read(long devOffset, ByteBuffer dest) throws IOException
    {
        reads++;
        super.read(devOffset, dest);
    }
}
