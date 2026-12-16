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
import java.util.Arrays;
import org.jnode.driver.block.FileDevice;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.service.FileSystemService;
import org.junit.Before;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.Assert.assertThrows;

/**
 * A file typed as a hard link file whose inode is not found, and whose content is compressed in its own decmpfs
 * attribute, so that its data fork is empty (decided 2026-12-15, BD8): it has content of its own, so it is not taken
 * as a link; it reads its own content, as in version 2.0.3, logs one warning per instance, and
 * {@link HfsPlusFile#isHardLinkTargetUnresolved()} is {@code true}.
 *
 * <p>No image holds such a file, so the zlib-compressed {@code zlib.txt} of a real image is given the Finder type and
 * creator of a hard link file and a reference number with no inode, without the hard-link-chain flag (a link written
 * before macOS 10.5) and with it.</p>
 */
public class HfsPlusHardLinkCompressedOwnContentTest
{
    private static final String COMPRESSED_IMAGE = "org/jnode/fs/hfsplus/compressed.dd";
    private static final String NAME = "zlib.txt";

    /** The offsets of the flags (with the zero reserved field after them) and of the Finder type and creator. */
    private static final int FLAGS_OFFSET = 2;
    private static final int FILE_TYPE_OFFSET = 48;
    private static final int FILE_CREATOR_OFFSET = 52;

    /** The thread-exists flag and the hard-link-chain flag, as the flags of a file record. */
    private static final long FLAGGED = (0x0002L | CatalogFile.FLAGS_HARDLINK_CHAIN) << 16;
    static final long NO_SUCH_INODE = 0x7fff0000L;
    private static final int INSTANCES = 20;

    private FileSystemService fss;

    @Before
    public void setUp() throws Exception
    {
        fss = FileSystemTestUtils.createFSService(HfsPlusFileSystemType.class.getName());
    }

    @Test
    public void testPre105TypedLinkWithCompressedContentReadsItsOwnContent() throws Exception
    {
        assertReadsOwnContent(typedAsALink());
    }

    @Test
    public void testFlaggedTypedLinkWithCompressedContentReadsItsOwnContent() throws Exception
    {
        assertReadsOwnContent(typedAsALink().setRecordField(NAME, CatalogFile.RECORD_TYPE_FILE, FLAGS_OFFSET, FLAGGED));
    }

    /**
     * The same file with no inode, whose decmpfs attribute cannot be read (the attributes file's reads fail): whether
     * it has content of its own is unknown, so it is taken as a link, and the attribute's failure is suppressed in the
     * {@link MissingHardLinkTargetException}.
     */
    @Test
    public void testUnreadableCompressedDataIsSuppressedInTheMissingTarget() throws Exception
    {
        File testFile = typedAsALink().save();
        try (AttributesFailingDevice device = new AttributesFailingDevice(testFile))
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            HfsPlusFile file = file(fs);
            device.failAttributeReads(fs, new IOException("The attributes file cannot be read"));

            MissingHardLinkTargetException failure = assertThrows(MissingHardLinkTargetException.class,
                file::getLength);

            assertThat(failure.getTargetName(), is("iNode" + NO_SUCH_INODE));
            assertThat(failure.getSuppressed().length, is(1));
            assertThat(failure.getSuppressed()[0].getMessage(),
                containsString("Error getting compressed data attribute"));
        }
        finally
        {
            testFile.delete();
        }
    }

    private void assertReadsOwnContent(HfsPlusImageEditor editor) throws Exception
    {
        byte[] expected = readIntact();
        File testFile = editor.save();
        try (FileDevice device = new FileDevice(testFile, "r");
             StandardErrorCapture errors = new StandardErrorCapture())
        {
            HfsPlusFileSystem fs = fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true);
            for (int i = 0; i < INSTANCES; i++)
            {
                HfsPlusFile file = file(fs);
                assertThat("an empty data fork", file.getCatalogFile().getDatas().getTotalSize(), is(0L));
                assertThat(file.isHardLinkTargetUnresolved(), is(true));
                assertThat(file.isHardLinked(), is(false));
                assertThat(file.getHardLinkFile(), is(nullValue()));
                assertThat(file.isCompressed(), is(true));
                assertThat("its own content", Arrays.equals(read(file), expected), is(true));
                assertThat("no slack for compressed content", file.getSlackSpace().length, is(0));
            }

            assertThat("one warning per instance",
                errors.linesContaining("WARN", "is typed as a hard link", "content of its own"), is((long) INSTANCES));
        }
        finally
        {
            testFile.delete();
        }
    }

    static HfsPlusImageEditor typedAsALink() throws Exception
    {
        return HfsPlusImageEditor.open(COMPRESSED_IMAGE)
            .setRecordField(NAME, CatalogFile.RECORD_TYPE_FILE, FILE_TYPE_OFFSET, CatalogFile.HARDLINK_FILE_TYPE)
            .setRecordField(NAME, CatalogFile.RECORD_TYPE_FILE, FILE_CREATOR_OFFSET, CatalogFile.HARDLINK_FILE_CREATOR)
            .setRecordField(NAME, CatalogFile.RECORD_TYPE_FILE, HfsPlusImageEditor.SPECIAL_OFFSET, NO_SUCH_INODE);
    }

    private byte[] readIntact() throws Exception
    {
        File intact = HfsPlusImageEditor.open(COMPRESSED_IMAGE).save();
        try (FileDevice device = new FileDevice(intact, "r"))
        {
            HfsPlusFile file = file(fss.getFileSystemType(HfsPlusFileSystemType.ID).create(device, true));
            assertThat(file.isCompressed(), is(true));
            byte[] content = read(file);
            assertThat(content.length, is(6211));
            return content;
        }
        finally
        {
            intact.delete();
        }
    }

    static HfsPlusFile file(HfsPlusFileSystem fs) throws Exception
    {
        return (HfsPlusFile) fs.getRootEntry().getDirectory().getEntry(NAME).getFile();
    }

    private static byte[] read(HfsPlusFile file) throws Exception
    {
        ByteBuffer buffer = ByteBuffer.allocate((int) file.getLength());
        file.read(0, buffer);
        return buffer.array();
    }
}
