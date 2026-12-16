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
import java.util.Iterator;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FSDirectory;
import org.jnode.fs.FSEntry;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.FILES_IMAGE;
import static org.jnode.fs.hfsplus.HfsPlusMissingHardLinkTargetTest.failureOf;

/**
 * The link's name in the message of a {@link MissingHardLinkTargetException} keeps the name but escapes its control
 * characters (a carriage return, a line feed, a NUL) as {@code \}{@code uXXXX}, as {@code Catalog} does for a key, so
 * that a logged message cannot be split into forged lines.
 */
public class HfsPlusHardLinkNameEscapeTest
{
    private static final String CONTROL_NAME = "a\r\n\u0000st.txt";

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testLinkNameWithControlCharactersIsEscapedInTheMessage() throws Exception
    {
        File testFile = HfsPlusImageEditor.open(FILES_IMAGE)
            .renameAll("arrest.txt", CONTROL_NAME)
            .renameAll("iNode27", "xNode27")
            .moveThreadRecord(27, 0x7fff0001L)
            .save();
        try (FileDevice device = new FileDevice(testFile, "r"))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusFile link = (HfsPlusFile) entryNamed(fs.getRootEntry().getDirectory(), CONTROL_NAME).getFile();

            String message = failureOf(link).getMessage();

            assertThat(message, containsString("for: a\\u000d\\u000a\\u0000st.txt (CNID "));
            assertThat(message, not(containsString("\r")));
            assertThat(message, not(containsString("\n")));
            assertThat(message, not(containsString("\u0000")));
        }
        finally
        {
            testFile.delete();
        }
    }

    private static FSEntry entryNamed(FSDirectory directory, String name) throws Exception
    {
        for (Iterator<? extends FSEntry> entries = directory.iterator(); entries.hasNext(); )
        {
            FSEntry entry = entries.next();
            if (name.equals(entry.getName()))
            {
                return entry;
            }
        }
        assertThat("no entry named " + name, null, is(notNullValue()));
        return null;
    }
}
