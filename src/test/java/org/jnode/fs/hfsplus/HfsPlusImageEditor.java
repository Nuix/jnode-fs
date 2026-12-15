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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jnode.fs.FileSystemTestUtils;
import org.jnode.fs.hfsplus.catalog.CatalogFile;
import org.jnode.fs.hfsplus.catalog.CatalogFolder;
import org.jnode.util.BigEndian;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;

/**
 * Damages the catalog of an expanded HFS+ test image in place, to make volumes that no real image is known to show.
 *
 * <p>Every edit keeps the record sizes, so the B-tree nodes stay readable. A record is found by its bytes on disk:
 * a file or folder record by its node name followed by its record type, a thread record by its key (the CNID and an
 * empty name) followed by its record type. Every copy found is edited: the journal of a journaled volume holds older
 * copies of catalog nodes.</p>
 */
final class HfsPlusImageEditor
{
    /** The offset of the CNID (folderID or fileID) in a file or folder record. */
    static final int ID_OFFSET = 8;

    /** The offset of {@code permissions.special} in a file or folder record: the link reference number of a link. */
    static final int SPECIAL_OFFSET = 44;

    /** The offset of the data fork in a file record, and its length: logical size, clump size, blocks, 8 extents. */
    static final int DATA_FORK_OFFSET = 88;
    static final int FORK_LENGTH = 80;

    /** The length of a thread record's key: key length (2), CNID (4), empty name (2). */
    private static final int THREAD_KEY_LENGTH = 8;

    private final File file;
    private final byte[] image;

    private HfsPlusImageEditor(File file) throws IOException
    {
        this.file = file;
        this.image = Files.readAllBytes(file.toPath());
    }

    /**
     * Expands a test image into a temporary file, for editing.
     *
     * @param path the image's resource path, without the .gz suffix.
     */
    static HfsPlusImageEditor open(String path) throws IOException
    {
        return new HfsPlusImageEditor(FileSystemTestUtils.getTestFile(path));
    }

    /**
     * Renames every catalog record that carries the node name (the file or folder record, its thread record and any
     * index key), by rewriting the name's UTF-16BE bytes. The names must be the same length.
     */
    HfsPlusImageEditor renameAll(String name, String newName)
    {
        byte[] from = name.getBytes(StandardCharsets.UTF_16BE);
        byte[] to = newName.getBytes(StandardCharsets.UTF_16BE);
        assertThat("same length", to.length, is(from.length));

        int replaced = 0;
        for (int i = 0; i <= image.length - from.length; i++)
        {
            if (matchesAt(i, from))
            {
                System.arraycopy(to, 0, image, i, to.length);
                replaced++;
            }
        }
        assertThat("catalog records renamed", replaced, greaterThan(0));
        return this;
    }

    /**
     * Sets a 32-bit field of the file or folder record whose key carries the node name.
     *
     * @param fieldOffset the field's offset in the record data, for example {@link #SPECIAL_OFFSET}.
     */
    HfsPlusImageEditor setRecordField(String name, int recordType, int fieldOffset, long value)
    {
        for (int offset : recordOffsets(name, recordType))
        {
            BigEndian.setInt32(image, offset + fieldOffset, (int) value);
        }
        return this;
    }

    /**
     * Copies bytes of one file or folder record into another, for example a file record's data fork.
     *
     * @param fieldOffset the bytes' offset in the record data, for example {@link #DATA_FORK_OFFSET}.
     */
    HfsPlusImageEditor copyRecordBytes(String from, String to, int recordType, int fieldOffset, int length)
    {
        int source = recordOffsets(from, recordType).get(0) + fieldOffset;
        byte[] bytes = new byte[length];
        System.arraycopy(image, source, bytes, 0, length);
        for (int offset : recordOffsets(to, recordType))
        {
            System.arraycopy(bytes, 0, image, offset + fieldOffset, length);
        }
        return this;
    }

    /**
     * Changes the record type of the file or folder record whose key carries the node name.
     */
    HfsPlusImageEditor setRecordType(String name, int recordType, int newRecordType)
    {
        for (int offset : recordOffsets(name, recordType))
        {
            BigEndian.setInt16(image, offset, newRecordType);
        }
        return this;
    }

    /**
     * Damages the key of the file or folder record keyed by the node name: its name length is set to 0xffff, so that
     * the key cannot be read (it would run past the node). Its node can no longer be parsed whole (a listing fails),
     * while a lookup of another key in the node skips the damaged record.
     */
    HfsPlusImageEditor breakKeyName(String name, int recordType)
    {
        for (int offset : recordOffsets(name, recordType))
        {
            BigEndian.setInt16(image, offset - name.length() * 2 - 2, 0xffff);
        }
        return this;
    }

    /**
     * Rewrites the key of the thread record for a CNID so that it is keyed by another CNID: the thread record can then
     * no longer be found for the original CNID.
     */
    HfsPlusImageEditor moveThreadRecord(long cnid, long newCnid)
    {
        for (int keyOffset : threadKeyOffsets(cnid))
        {
            BigEndian.setInt32(image, keyOffset + 2, (int) newCnid);
        }
        return this;
    }

    /**
     * Sets a 16-bit field of the thread record for a CNID: the record type at 0, the name length at 8.
     */
    HfsPlusImageEditor setThreadRecordShort(long cnid, int fieldOffset, int value)
    {
        for (int keyOffset : threadKeyOffsets(cnid))
        {
            BigEndian.setInt16(image, keyOffset + THREAD_KEY_LENGTH + fieldOffset, value);
        }
        return this;
    }

    /**
     * Applies any other edit to the image bytes, for example a {@link CatalogNodeEdits} edit.
     */
    HfsPlusImageEditor edit(Consumer<byte[]> change)
    {
        change.accept(image);
        return this;
    }

    /**
     * Writes the edits to the temporary file.
     *
     * @return the temporary file; the caller deletes it.
     */
    File save() throws IOException
    {
        Files.write(file.toPath(), image);
        return file;
    }

    /**
     * @return the offsets of the record data of the file or folder records keyed by the name.
     */
    private List<Integer> recordOffsets(String name, int recordType)
    {
        byte[] key = ByteBuffer.allocate(2 + name.length() * 2 + 2)
            .putShort((short) name.length())
            .put(name.getBytes(StandardCharsets.UTF_16BE))
            .putShort((short) recordType)
            .array();
        List<Integer> found = new ArrayList<>();
        for (int offset : indexesOf(key))
        {
            found.add(offset + key.length - 2);
        }
        assertThat("record " + name + " found", found.isEmpty(), is(false));
        return found;
    }

    /**
     * @return the offsets of the keys of the thread records for the CNID.
     */
    private List<Integer> threadKeyOffsets(long cnid)
    {
        List<Integer> found = new ArrayList<>();
        for (int threadType : new int[] {CatalogFile.RECORD_TYPE_FILE_THREAD, CatalogFolder.RECORD_TYPE_FOLDER_THREAD})
        {
            byte[] key = ByteBuffer.allocate(THREAD_KEY_LENGTH + 2)
                .putShort((short) 6).putInt((int) cnid).putShort((short) 0).putShort((short) threadType)
                .array();
            found.addAll(indexesOf(key));
        }
        assertThat("thread record for CNID " + cnid + " found", found.isEmpty(), is(false));
        return found;
    }

    private List<Integer> indexesOf(byte[] pattern)
    {
        List<Integer> found = new ArrayList<>();
        for (int i = 0; i <= image.length - pattern.length; i++)
        {
            if (matchesAt(i, pattern))
            {
                found.add(i);
            }
        }
        return found;
    }

    private boolean matchesAt(int offset, byte[] pattern)
    {
        for (int j = 0; j < pattern.length; j++)
        {
            if (image[offset + j] != pattern[j])
            {
                return false;
            }
        }
        return true;
    }
}
