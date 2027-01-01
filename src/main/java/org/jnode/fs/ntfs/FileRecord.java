/*
 * $Id$
 *
 * Copyright (C) 2003-2015 JNode.org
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
 
package org.jnode.fs.ntfs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.stream.Collectors;

import lombok.Getter;
import org.jnode.fs.ntfs.attribute.AttributeListAttribute;
import org.jnode.fs.ntfs.attribute.AttributeListBuilder;
import org.jnode.fs.ntfs.attribute.AttributeListEntry;
import org.jnode.fs.ntfs.attribute.NTFSAttribute;
import org.jnode.fs.ntfs.attribute.NTFSNonResidentAttribute;
import org.jnode.fs.ntfs.attribute.NTFSResidentAttribute;
import org.jnode.fs.ntfs.attribute.ReparsePointAttribute;
import org.jnode.fs.ntfs.attribute.ReparsePointTags;
import org.jnode.fs.ntfs.datarun.CompressedDataRun;
import org.jnode.fs.ntfs.datarun.CompressionUnitProblem;
import org.jnode.fs.ntfs.datarun.DataRun;
import org.jnode.fs.ntfs.datarun.DataRunInterface;
import org.jnode.fs.ntfs.dedup.DedupStream;
import org.jnode.fs.ntfs.dedup.DedupVolume;
import org.jnode.fs.ntfs.wof.WofCompressedStream;
import org.jnode.fs.ntfs.wof.WofCompressionFormat;
import org.jnode.fs.util.FSUtils;
import org.jnode.fs.util.Interruptions;
import org.jnode.util.LittleEndian;
import org.jnode.util.NumberUtils;

/**
 * MFT file record structure.
 *
 * @author Chira
 * @author Ewout Prangsma (epr@users.sourceforge.net)
 * @author Daniel Noll (daniel@noll.id.au) (new attribute iteration support)
 */
public class FileRecord extends NTFSRecord {

    /**
     * The name of the stream holding the data of a WOF compressed file.
     */
    public static final String WOF_STREAM_NAME = "WofCompressedData";

    private static final int WOF_PROVIDER_FILE = 2;

    private static final int WOF_REPARSE_DATA_SIZE = 16;

    /**
     * The volume this record is a part of.
     */
    @Getter
    private final NTFSVolume volume;

    /**
     * The cluster size for the volume containing this record.
     */
    @Getter
    private final int clusterSize;

    /**
     * Gets the reference number (index number) of this record within the MFT. This value is not actually stored in the
     * record, but passed in from the outside.
     */
    @Getter
    private final long referenceNumber;

    /**
     * Cached attribute list attribute.
     */
    protected AttributeListAttribute attributeListAttribute;

    /**
     * The stored attributes.
     */
    protected List<NTFSAttribute> storedAttributeList;

    /**
     * A cached copy of the full list of attributes.
     */
    protected List<NTFSAttribute> attributeList;

    /**
     * A cached copy of the attribute list attributes.
     */
    protected List<NTFSAttribute> attributeListAttributes;

    /**
     * Cached standard information attribute.
     */
    private StandardInformationAttribute standardInformationAttribute;

    /**
     * List of file name attributes.
     */
    private List<FileNameAttribute> fileNameAttributes;

    /**
     * The outcome of looking for WOF compressed data, once looked for. Volatile so that reads after the first,
     * including every MFT record fetch, need no lock.
     */
    private volatile WofLookup wofLookup;

    /**
     * The deduplicated file data, once looked for: empty if the file is not deduplicated. Volatile for the same reason.
     */
    private volatile Optional<DedupStream> dedupLookup;

    /**
     * Why the attribute list could not be read, if it could not, leaving only the attributes stored here.
     */
    private Exception attributeListFailure;

    /**
     * Why the walk of the attributes stored here stopped before the end marker, if it did.
     */
    private Exception storedAttributeFailure;

    /**
     * Whether attributes may be missing: the stored walk hit an attribute it couldn't read, which may hide the
     * $ATTRIBUTE_LIST, or an attribute list entry was left out.
     */
    private volatile boolean attributeListIncomplete;

    /**
     * Initialize this instance.
     *
     * @param volume          reference to the NTFS volume.
     * @param referenceNumber the reference number of the file within the MFT.
     * @param buffer          data buffer.
     * @param offset          offset into the buffer.
     */
    public FileRecord(NTFSVolume volume, long referenceNumber, byte[] buffer, int offset) throws IOException {
        this(volume, volume.getClusterSize(), true, referenceNumber,
            buffer, offset);
    }

    /**
     * Initialize this instance.
     *
     * @param volume          reference to the NTFS volume.
     * @param clusterSize     the cluster size for the volume containing this record.
     * @param strictFixUp     indicates whether an exception should be throw if fix-up values don't match.
     * @param referenceNumber the reference number of the file within the MFT.
     * @param buffer          data buffer.
     * @param offset          offset into the buffer.
     */
    public FileRecord(NTFSVolume volume, int clusterSize, boolean strictFixUp, long referenceNumber,
                      byte[] buffer, int offset) throws IOException {

        super(strictFixUp, buffer, offset);

        this.volume = volume;
        this.clusterSize = clusterSize;
        this.referenceNumber = referenceNumber;
    }

    /**
     * Checks if the record appears to be valid.
     *
     * @throws IOException if an error occurs.
     */
    public void checkIfValid() throws IOException {
        // check for the magic number to see if we have a file record
        if (getMagic() != Magic.FILE) {
            if (log.isDebugEnabled()) {
                log.debug("Invalid magic number found for FILE record({}): {} -- dumping buffer", referenceNumber, getMagic());
                for (int off = 0; off < getBuffer().length; off += 32) {
                    StringBuilder builder = new StringBuilder();
                    for (int i = off; i < off + 32 && i < getBuffer().length; i++) {
                        String hex = Integer.toHexString(getBuffer()[i]);
                        while (hex.length() < 2) {
                            hex = '0' + hex;
                        }

                        builder.append(' ').append(hex);
                    }
                    log.debug(builder.toString());
                }
            }

            throw new IOException("Invalid magic found on record(" + referenceNumber + "): " + getMagic());
        }

        // This additional sanity check is possible if the record also contains the MFT number.
        // Helps catch bugs where a record is being read from the wrong offset.
        final long storedReferenceNumber = getStoredReferenceNumber();
        if (storedReferenceNumber >= 0 && referenceNumber != storedReferenceNumber) {
            throw new IOException("Stored reference number " + getStoredReferenceNumber()
                + " does not match reference number " + referenceNumber);
        }
    }

    /**
     * Gets the allocated size of the FILE record in bytes.
     *
     * @return Returns the allocated size.
     */
    public long getAllocatedSize() {
        return getUInt32(0x1C);
    }

    /**
     * Gets the reference number of the base record. For continuation MFT entries this will reference the main record.
     * For main records this should match {@link #referenceNumber}.
     *
     * @return Returns the base reference number.
     */
    public long getBaseReferenceNumber() {
        return getUInt48(0x20);
    }

    /**
     * Gets the real size of the FILE record in bytes.
     *
     * @return Returns the realSize.
     */
    public long getRealSize() {
        return getUInt32(0x18);
    }

    /**
     * Is this record in use?
     *
     * @return {@code true} if the record is in use.
     */
    public boolean isInUse() {
        return (getFlags() & 0x01) != 0;
    }

    /**
     * Is this a directory?
     *
     * @return {@code true} if the record is a directory.
     */
    public boolean isDirectory() {
        return (getFlags() & 0x02) != 0;
    }

    /**
     * Gets the hard link count.
     *
     * @return Returns the hardLinkCount.
     */
    public int getHardLinkCount() {
        return getUInt16(0x12);
    }

    /**
     * Gets the byte offset to the first attribute in this mft record from the start of the mft record.
     *
     * @return the first attribute offset.
     */
    public int getFirstAttributeOffset() {
        return getUInt16(0x14);
    }

    /**
     * Gets the flags.
     *
     * @return Returns the flags.
     */
    public int getFlags() {
        return getUInt16(0x16);
    }

    /**
     * Gets the Next Attribute Id.
     *
     * @return Returns the nextAttributeID.
     */
    public int getNextAttributeID() {
        return getUInt16(0x28);
    }

    /**
     * Gets the $LogFile sequence number.
     *
     * @return the $LogFile sequence number.
     */
    public long getLsn() {
        return getInt64(0x08);
    }

    /**
     * Gets the number of times this mft record has been reused.
     *
     * @return Returns the sequenceNumber.
     */
    public int getSequenceNumber() {
        return getUInt16(0x10);
    }

    /**
     * @return Returns the updateSequenceOffset.
     */
    public int getUpdateSequenceOffset() {
        return getUInt16(0x4);
    }

    /**
     * Gets the stored reference number. This can be compared against the reference number to confirm that the correct
     * file record was returned, however it is not available on all versions of NTFS, and even on recent versions some
     * MFT records lack it.
     *
     * @return the stored file reference number, or {@code -1} if it is not stored.
     */
    public long getStoredReferenceNumber() {
        // Expected to be 0x2A pre-XP.
        if (getUpdateSequenceOffset() >= 0x30) {
            return getUInt32(0x2C);
        } else {
            return -1;
        }
    }

    /**
     * <p>Gets the name of this file.</p>
     *
     * <p>The file name can be different for every hard-linked copy of the file. To find the correct name
     * we need to look for a matching parent MFT index. If the {@code parentRef} cannot be matched to
     * a {@link FileNameAttribute}, this will return the first file name found.
     *
     * <p>Currently preferring names in the {@link FileNameAttribute.NameSpace#WIN32} namespace, with a fallback
     * to values in other namespaces.</p>
     *
     * @param parentRef the parent MFT record reference.
     * @return the filename.
     */
    public String getFileName(long parentRef) {
        FileNameAttribute firstNameAttribute = null;
        FileNameAttribute attributeByParentRef = null;

        for (FileNameAttribute fileNameAttribute : getFileNameAttributes()) {
            if (firstNameAttribute == null || firstNameAttribute.getNameSpace() != FileNameAttribute.NameSpace.WIN32) {
                firstNameAttribute = fileNameAttribute;
            }
            if (fileNameAttribute.getParentMftIndex() == parentRef &&
                (attributeByParentRef == null || attributeByParentRef.getNameSpace() != FileNameAttribute.NameSpace.WIN32)) {
                attributeByParentRef = fileNameAttribute;
            }
        }

        if (attributeByParentRef != null) {
            return attributeByParentRef.getFileName();
        } else if (firstNameAttribute != null) {
            return firstNameAttribute.getFileName();
        } else {
            return null;
        }
    }

    /**
     * Gets the standard information attribute for this file record.
     *
     * @return the standard information attribute.
     */
    public StandardInformationAttribute getStandardInformationAttribute() {
        if (standardInformationAttribute == null) {
            standardInformationAttribute =
                (StandardInformationAttribute) findAttributeByType(NTFSAttribute.Types.STANDARD_INFORMATION);
        }
        return standardInformationAttribute;
    }

    /**
     * Gets all the file name attributes for this file record.
     *
     * @return a list of file name attributes.
     */
    public synchronized List<FileNameAttribute> getFileNameAttributes() {
        if (fileNameAttributes == null) {
            List<FileNameAttribute> found = new ArrayList<>(10);
            Iterator<NTFSAttribute> iterator = findAttributesByType(NTFSAttribute.Types.FILE_NAME);

            while (iterator.hasNext()) {
                found.add((FileNameAttribute) iterator.next());
            }
            if (Interruptions.isInterruption(attributeListFailure)) {
                return found;
            }
            fileNameAttributes = found;
        }

        return fileNameAttributes;
    }

    /**
     * Gets the attributes stored in this file record.
     *
     * @return an iterator over attributes stored in this file record.
     */
    public List<NTFSAttribute> getAllStoredAttributes() {
        List<NTFSAttribute> stored = storedAttributeList;
        if (stored == null) {
            stored = readStoredAttributes();
            storedAttributeList = stored;
        }
        return stored;
    }

    /**
     * Finds a single stored attribute by ID.
     *
     * @param id the ID.
     * @return the attribute found, or {@code null} if not found.
     */
    private NTFSAttribute findStoredAttributeByID(int id) {
        for (NTFSAttribute attr : getAllStoredAttributes()) {
            if (attr != null && attr.getAttributeID() == id) {
                return attr;
            }
        }
        return null;
    }

    /**
     * Finds a single stored attribute by type.
     *
     * @param typeID the type ID
     * @return the attribute found, or {@code null} if not found.
     * @see NTFSAttribute.Types
     */
    private NTFSAttribute findStoredAttributeByType(NTFSAttribute.Types typeID) {
        for (NTFSAttribute attr : getAllStoredAttributes()) {
            if (attr != null && attr.getAttributeType() == typeID) {
                return attr;
            }
        }
        return null;
    }

    /**
     * Gets the attributes list attribute, if the record has one.
     *
     * @return the attribute, or {@code null}.
     */
    public AttributeListAttribute getAttributeListAttribute() {
        if (attributeListAttribute == null) {
            // Linux NTFS docs say there can only be one of these, so I'll believe them.
            attributeListAttribute =
                (AttributeListAttribute) findStoredAttributeByType(NTFSAttribute.Types.ATTRIBUTE_LIST);
        }

        return attributeListAttribute;
    }

    /**
     * Gets a collection of all attributes in this file record, including any attributes
     * which are stored in other file records referenced from an $ATTRIBUTE_LIST attribute.
     *
     * <p>If those records cannot be read this gives only the attributes stored here, and so does everything that looks for an
     * attribute, a name or a size through this. If the thread was interrupted the next call reads them again, so whoever keeps
     * such a result has to call {@link #checkAttributesNotInterrupted()} first.</p>
     *
     * @return a collection of all attributes.
     */
    public List<NTFSAttribute> getAllAttributes() {
        return getAllAttributes(referenceNumber -> {
            // When reading the MFT itself don't attempt to check the index is in range
            // (we won't know the total MFT length yet)
            MasterFileTable mft = getVolume().getMFT();
            return getReferenceNumber() == MasterFileTable.SystemFiles.MFT
                   ? mft.getRecordUnchecked(referenceNumber)
                   : mft.getRecord(referenceNumber);
        });
    }

    /**
     * Gets all attributes in this file record, looking up the records an $ATTRIBUTE_LIST names with the given
     * supplier.
     *
     * @param recordSupplier supplies the records holding listed attributes.
     * @return a collection of all attributes.
     */
    synchronized List<NTFSAttribute> getAllAttributes(FileRecordSupplier recordSupplier) {
        if (attributeList == null) {
            attributeListFailure = null;
            attributeListIncomplete = storedAttributeFailure != null;
            try {
                attributeList = new ArrayList<>(getAllStoredAttributes());
                if (getAttributeListAttribute() != null) {
                    log.debug("Attributes in attribute list ({})", referenceNumber);
                    if (attributeListAttributes == null) {
                        attributeListAttributes = readAttributeListAttributes(recordSupplier);
                    }
                    attributeList = new ArrayList<>(attributeListAttributes);
                }

                if (log.isDebugEnabled()) {
                    log.debug("Final list of attributes for {}:\n{}", referenceNumber, attributeList.stream().map(Objects::toString).collect(Collectors.joining("\n")));
                }
            } catch (Exception e) {
                boolean interrupted = Interruptions.isInterruption(e);
                if (interrupted) {
                    log.debug("Interrupted getting attributes for file record: {}, returning stored attributes", referenceNumber, e);
                } else {
                    log.error("Error getting attributes for file record: {}, returning stored attributes", referenceNumber, e);
                }
                attributeListFailure = e;
                attributeListIncomplete = true;
                List<NTFSAttribute> storedHere = storedAttributeList != null
                    ? new ArrayList<>(storedAttributeList)
                    : new ArrayList<NTFSAttribute>();
                if (interrupted) {
                    // The next call starts again. The attributes stored here may have the data runs of others added already.
                    // The attribute list itself is kept, as a subclass may have replaced it
                    attributeList = null;
                    storedAttributeList = null;
                    storedAttributeFailure = null;
                } else {
                    attributeList = storedHere;
                }
                return storedHere;
            }
        }

        return attributeList;
    }

    /**
     * Gets the first attribute in this file record with a given type.
     *
     * @param attrTypeID the type ID of the attribute we're looking for.
     * @return the attribute.
     */
    public NTFSAttribute findAttributeByType(NTFSAttribute.Types attrTypeID) {
        if (log.isDebugEnabled()) {
            log.debug("{}:findAttributeByType(0x{})", referenceNumber, NumberUtils.hex(attrTypeID.getValue(), 4));
        }

        for (NTFSAttribute attr : getAllAttributes()) {
            if (attr.getAttributeType() == attrTypeID) {
                if (log.isDebugEnabled()) {
                    log.debug("{}:findAttributeByType(0x{}) found", referenceNumber, NumberUtils.hex(attrTypeID.getValue(), 4));
                }
                return attr;
            }
        }

        if (log.isDebugEnabled()) {
            log.debug("{}:findAttributeByType(0x{}) not found", referenceNumber, NumberUtils.hex(attrTypeID.getValue(), 4));
        }
        return null;
    }

    /**
     * Gets attributes in this file record with a given type.
     *
     * @param attrTypeID the type ID of the attribute we're looking for.
     * @return an iterator for the matching the attributes.
     */
    public Iterator<NTFSAttribute> findAttributesByType(final NTFSAttribute.Types attrTypeID) {
        if (log.isDebugEnabled()) {
            log.debug("{}:findAttributesByType(0x{})", referenceNumber, NumberUtils.hex(attrTypeID.getValue(), 4));
        }

        return new FilteredAttributeIterator(getAllAttributes().iterator()) {
            @Override
            protected boolean matches(NTFSAttribute attr) {
                return attr.getAttributeType() == attrTypeID;
            }
        };
    }

    /**
     * Gets attributes in this file record with a given type and name.
     *
     * @param attrTypeID the type ID of the attribute we're looking for.
     * @param name       the name to look for.
     * @return an iterator for the matching the attributes.
     */
    public Iterator<NTFSAttribute> findAttributesByTypeAndName(final NTFSAttribute.Types attrTypeID, final String name) {
        if (log.isDebugEnabled()) {
            log.debug("{}:findAttributesByTypeAndName(0x{},{})", referenceNumber, NumberUtils.hex(attrTypeID.getValue(), 4), name);
        }
        return new FilteredAttributeIterator(getAllAttributes().iterator()) {
            @Override
            protected boolean matches(NTFSAttribute attr) {
                if (attr.getAttributeType() == attrTypeID) {
                    String attrName = attr.getAttributeName();
                    if (Objects.equals(name, attrName)) {
                        return true;
                    }
                }
                return false;
            }
        };
    }

    /**
     * Gets the total size used for the given attribute. Often the directory index entry and the FileRecord will have
     * stale values for the file length, so checking the length of the {@link NTFSAttribute.Types#DATA} attribute is the
     * most reliable way to get the actual file length.
     *
     * @param attrTypeID the type of attribute to get the size for, e.g. {@link NTFSAttribute.Types#DATA}.
     * @param name       the name of the attribute or {@code null} for no name.
     * @return the total size of the attribute.
     */
    public long getAttributeTotalSize(NTFSAttribute.Types attrTypeID, String name) {
        Iterator<NTFSAttribute> attributes = findAttributesByTypeAndName(attrTypeID, name);

        if (!attributes.hasNext()) {
            // If the file is deleted, or a partial record from a volume shadow copy, then it may not have all
            // expected attributes
            log.debug("{}:No attributes found for attribute type: {} ({}), returning 0 as size", referenceNumber, attrTypeID, name);
            return 0;
        }

        NTFSAttribute attribute = attributes.next();
        if (attribute.isResident()) {
            // If the attribute is resident it should be the only attribute of that type present, so just return
            // the length
            return ((NTFSResidentAttribute) attribute).getAttributeLength();
        } else {
            // The total length seems to be stored in the first attribute of a certain type. E.g. if there are two
            // DATA attributes each with data runs, the first one has the total length, and the intermediate ones
            // seem to contain the length of that particular attribute. So here just return the length of the first
            // attribute
            return ((NTFSNonResidentAttribute) attribute).getAttributeActualSize();
        }
    }

    /**
     * Reads data from the file, as Windows shows it: decompressed if it is WOF compressed (see
     * {@link #getWofCompressedStream()}), and from the chunk store if it is deduplicated (see {@link #getDedupStream()}).
     *
     * @param fileOffset the offset into the file.
     * @param dest       the destination byte array into which to copy the file data.
     * @param off        the offset into the destination byte array.
     * @param len        the number of bytes of data to read.
     * @throws IOException if an error occurs reading from the filesystem.
     */
    public void readData(long fileOffset, byte[] dest, int off, int len) throws IOException {
        WofCompressedStream wof = getWofCompressedStream();
        DedupStream dedup = wof == null ? getDedupStream() : null;
        int lengthRead = 0;
        if (wof != null) {
            lengthRead = (int) Math.max(0, Math.min(len, wof.getUncompressedSize() - fileOffset));
            if (lengthRead > 0) {
                wof.read(fileOffset, dest, off, lengthRead);
            }
        } else if (dedup != null) {
            lengthRead = (int) Math.max(0, Math.min(len, dedup.getLength() - fileOffset));
            if (lengthRead > 0) {
                dedup.read(fileOffset, dest, off, lengthRead);
            }
        }

        // Explicitly look for the attribute with no name, to avoid getting alternate streams. For a WOF or deduplicated
        // file this reads what lies past the end from the sparse attribute, so it behaves as any other file does there.
        readData(NTFSAttribute.Types.DATA, null, fileOffset + lengthRead, dest, off + lengthRead, len - lengthRead, true);
    }

    /**
     * Gets the file data of a file optimised by the Data Deduplication role of Windows Server.
     *
     * <p>Such a file has a dedup reparse point, and an unnamed data attribute that is sparse but carries the real file
     * size. The data is in the volume's chunk store, except for what was written since the file was optimised.
     * {@link #readData(long, byte[], int, int)} reads through this. A part of the file whose chunks are missing or
     * cannot be read fails, rather than reading as zeros. See the {@code org.jnode.fs.ntfs.dedup} package for the known
     * limits.</p>
     *
     * <p>If the reparse point is damaged, or missing although the file is flagged as having one, there is no telling whether
     * the sparse parts of the file are deduplicated. They fail too if the volume has a chunk store, or is too damaged to
     * tell, and so do allocated blocks of zeros. Otherwise the file reads as any other.</p>
     *
     * @return the data, or {@code null} if the file is not deduplicated.
     * @throws IOException if the thread was interrupted. The next call looks again.
     */
    public DedupStream getDedupStream() throws IOException {
        Optional<DedupStream> lookup = dedupLookup;
        if (lookup == null) {
            synchronized (this) {
                lookup = dedupLookup;
                if (lookup == null) {
                    // An interruption leaves this method, so it is not kept
                    checkAttributesNotInterrupted();
                    lookup = Optional.ofNullable(findDedupStream());
                    dedupLookup = lookup;
                }
            }
        }
        return lookup.orElse(null);
    }

    private DedupStream findDedupStream() throws IOException {
        // Finding the chunk store reads the MFT, so the MFT itself cannot be in it
        if (getVolume() == null || referenceNumber == MasterFileTable.SystemFiles.MFT ||
            !findAttributesByTypeAndName(NTFSAttribute.Types.DATA, null).hasNext()) {
            return null;
        }

        NTFSAttribute attribute = findAttributeByType(NTFSAttribute.Types.REPARSE_POINT);
        IOException failure = null;
        if (attribute instanceof ReparsePointAttribute) {
            ReparsePointAttribute reparsePoint = (ReparsePointAttribute) attribute;
            try {
                if (DedupVolume.isDedupReparsePoint(reparsePoint)) {
                    return getVolume().getDedupVolume().open(this, reparsePoint);
                }
                if (!reparsePoint.isWellFormed()) {
                    failure = new IOException("the reparse point holds other data");
                }
            } catch (IOException e) {
                failure = e;
            } catch (UncheckedIOException e) {
                failure = e.getCause();
            }
        } else if (attribute == null && isFlaggedAsReparsePoint()) {
            failure = new IOException("the reparse point is missing");
        }
        if (Interruptions.isInterruption(failure)) {
            throw failure;
        }

        // Without the tag there is no telling whether the sparse parts of the file are deduplicated, or really zeros
        return failure == null ? null : getVolume().getDedupVolume().openIfPossiblyDeduplicated(this, failure);
    }

    /**
     * Gets the WOF compressed form of the file data, for a file compressed with {@code compact /exe}.
     *
     * <p>Such a file has a WOF reparse point naming the file provider and a compression format, an unnamed data
     * attribute that is sparse with nothing allocated but carries the real file size, and the data itself in the
     * {@value #WOF_STREAM_NAME} stream. The stream is still listed among the file's streams, as it is on disk.
     * The WIM provider, which points into an external WIM file, is not supported.</p>
     *
     * <p>A file that is WOF compressed but cannot be read this way fails rather than reading the unnamed attribute,
     * which holds nothing but zeros.</p>
     *
     * @return the stream, or {@code null} if the data is not WOF compressed.
     * @throws IOException if the data is WOF compressed in a form that cannot be read, or if the thread was interrupted. After an
     *                     interruption the next call looks again.
     */
    public WofCompressedStream getWofCompressedStream() throws IOException {
        WofLookup lookup = wofLookup;
        if (lookup == null) {
            synchronized (this) {
                lookup = wofLookup;
                if (lookup == null) {
                    checkAttributesNotInterrupted();
                    try {
                        lookup = new WofLookup(findWofCompressedStream(), null);
                    } catch (IOException e) {
                        if (Interruptions.isInterruption(e)) {
                            throw e;
                        }
                        // Kept, so that each read of a file that cannot be read fails without looking again
                        lookup = new WofLookup(null, new IOException(
                            "Cannot read the WOF compressed data of " + this + ": " + e.getMessage(), e));
                    }
                    wofLookup = lookup;
                }
            }
        }
        return lookup.get();
    }

    /**
     * Checks whether the file looks WOF compressed without its reparse point: it has the WOF stream, or its unnamed
     * $DATA is missing or has nothing allocated. Any other reparse point file reads its unnamed $DATA as usual.
     */
    private boolean looksWofCompressed() {
        if (findAttributesByTypeAndName(NTFSAttribute.Types.DATA, WOF_STREAM_NAME).hasNext()) {
            return true;
        }

        Iterator<NTFSAttribute> data = findAttributesByTypeAndName(NTFSAttribute.Types.DATA, null);
        if (!data.hasNext()) {
            return true;
        }

        NTFSAttribute first = data.next();
        if (first.isResident()) {
            return false;
        }
        for (DataRunInterface run : ((NTFSNonResidentAttribute) first).getDataRuns()) {
            if (!(run instanceof DataRun) || !((DataRun) run).isSparse()) {
                return false;
            }
        }
        return true;
    }

    private WofCompressedStream findWofCompressedStream() throws IOException {
        NTFSAttribute reparsePoint = findAttributeByType(NTFSAttribute.Types.REPARSE_POINT);
        if (reparsePoint == null && isAttributeListIncomplete() && isFlaggedAsReparsePoint() && looksWofCompressed()) {
            throw new IOException("the reparse point is missing: it may be in an attribute that could not be read",
                attributeListFailure != null ? attributeListFailure : storedAttributeFailure);
        }
        if (!(reparsePoint instanceof ReparsePointAttribute)) {
            return null;
        }

        int tag;
        try {
            tag = ((ReparsePointAttribute) reparsePoint).getReparseTag();
        } catch (UncheckedIOException e) {
            // Without the tag there is no telling whether this is WOF. Without the stream it could not be read as
            // WOF either way, so leave it to read as any other reparse point does.
            if (!Interruptions.isInterruption(e) &&
                !findAttributesByTypeAndName(NTFSAttribute.Types.DATA, WOF_STREAM_NAME).hasNext()) {
                return null;
            }
            throw e.getCause();
        }
        if (tag != ReparsePointTags.IO_REPARSE_TAG_WOF) {
            return null;
        }

        // WOF_EXTERNAL_INFO {version, provider}, then the file provider's {version, format}
        byte[] value = ((ReparsePointAttribute) reparsePoint).getReparseData();
        if (value.length < WOF_REPARSE_DATA_SIZE) {
            throw new IOException("the reparse point holds " + value.length + " bytes, too few for WOF");
        }

        int wofVersion = LittleEndian.getInt32(value, 0);
        int provider = LittleEndian.getInt32(value, 4);
        int providerVersion = LittleEndian.getInt32(value, 8);
        int formatId = LittleEndian.getInt32(value, 12);
        WofCompressionFormat format = WofCompressionFormat.fromId(formatId);
        if (wofVersion != 1 || provider != WOF_PROVIDER_FILE || providerVersion != 1 || format == null) {
            throw new IOException(String.format("unsupported WOF version %d provider %d version %d format %d",
                wofVersion, provider, providerVersion, formatId));
        }

        if (!findAttributesByTypeAndName(NTFSAttribute.Types.DATA, WOF_STREAM_NAME).hasNext() ||
            !findAttributesByTypeAndName(NTFSAttribute.Types.DATA, null).hasNext()) {
            throw new IOException("the " + WOF_STREAM_NAME + " stream or the unnamed data attribute is missing");
        }

        return new WofCompressedStream(
            (offset, dest, destOffset, length) ->
                readData(NTFSAttribute.Types.DATA, WOF_STREAM_NAME, offset, dest, destOffset, length, true),
            getAttributeTotalSize(NTFSAttribute.Types.DATA, WOF_STREAM_NAME),
            getAttributeTotalSize(NTFSAttribute.Types.DATA, null),
            format);
    }

    private boolean isFlaggedAsReparsePoint() {
        try {
            StandardInformationAttribute standardInformation = getStandardInformationAttribute();
            return standardInformation != null &&
                StandardInformationAttribute.Flags.REPARSE_POINT.isSet(standardInformation.getFlags());
        } catch (IndexOutOfBoundsException e) {
            // The data of the file may still be intact
            log.warn("{}:The flags of the file are outside its record", referenceNumber, e);
            return false;
        }
    }

    /**
     * The outcome of looking for WOF compressed data: the stream, none, or why it cannot be read.
     */
    private static final class WofLookup {
        private final WofCompressedStream stream;
        private final IOException failure;

        WofLookup(WofCompressedStream stream, IOException failure) {
            this.stream = stream;
            this.failure = failure;
        }

        WofCompressedStream get() throws IOException {
            if (failure != null) {
                throw new IOException(failure.getMessage(), failure);
            }
            return stream;
        }
    }

    /**
     * Reads data from the file.
     *
     * @param attributeType the attribute type to read from.
     * @param streamName the stream name to read from, or {@code null} to read from the default stream.
     * @param fileOffset the offset into the file.
     * @param dest       the destination byte array into which to copy the file data.
     * @param off        the offset into the destination byte array.
     * @param len        the number of bytes of data to read.
     * @param limitToInitialised {@code true} if the data read in should be limited to the initalised part of the
     *                    attribute.
     * @throws IOException if an error occurs reading from the filesystem.
     */
    public void readData(NTFSAttribute.Types attributeType, String streamName, long fileOffset, byte[] dest, int off, int len,
                         boolean limitToInitialised)
        throws IOException {

        if (log.isDebugEnabled()) {
            log.debug("{}:readData: offset {}, attr: {}, stream: {}, length {}, file record = {}", referenceNumber, fileOffset, attributeType, streamName, len, this);
        }

        if (len == 0) {
            return;
        }

        checkAttributesNotInterrupted();
        Iterator<NTFSAttribute> dataAttrs = findAttributesByTypeAndName(attributeType, streamName);

        if (!dataAttrs.hasNext()) {
            throw new IOException(attributeType + " attribute not found, file record = " + this);
        }

        NTFSAttribute attr = dataAttrs.next();
        if (attr.isResident()) {
            if (dataAttrs.hasNext()) {
                throw new IOException("Resident attribute should be by itself, file record = " + this);
            }

            NTFSResidentAttribute resData = (NTFSResidentAttribute) attr;
            int attrLength = resData.getAttributeLength();
            if (attrLength < len) {
                throw new IOException("File data(" + attrLength + "b) is not large enough to read:" + len + "b, file record = " + this);
            }
            resData.getData(resData.getAttributeOffset() + (int) fileOffset, dest, off, len);

            if (log.isDebugEnabled()) {
                log.debug("{}:readData: read from resident data", referenceNumber);
            }

            return;
        }

        // At this point we know that at least the first attribute is non-resident...

        // Limit to the initialised size for compressed attributes
        limitToInitialised = limitToInitialised || attr.isCompressedAttribute();

        NTFSNonResidentAttribute nresData = (NTFSNonResidentAttribute) attr;
        long initialisedSize = nresData.getAttributeInitializedSize();

        // Only the fragment that starts at VCN 0 records the sizes; the fragments continuing a split attribute
        // carry zero in all three of them. A zero there means 'not recorded' and there is nothing to limit to, but
        // a zero on the first fragment means the attribute holds no initialised data at all, so the whole of it
        // reads as zeros.
        if (initialisedSize == 0 && nresData.getStartVCN() != 0) {
            limitToInitialised = false;
        }

        // Calculate start and end offsets and clusters
        int clusterSize = getClusterSize();
        long startCluster = fileOffset / clusterSize;
        long endOffset = (fileOffset + len - 1);
        long endCluster = endOffset / clusterSize;
        int nrClusters = (int) (endCluster - startCluster + 1);
        int clustersToRead = nrClusters;

        if (limitToInitialised && endOffset >= initialisedSize) {
            long lastInitialisedCluster = FSUtils.roundUpToBoundary(clusterSize, initialisedSize);
            clustersToRead = Math.max((int) ((lastInitialisedCluster / clusterSize) - startCluster), 0);
        }

        byte[] tmp = new byte[nrClusters * clusterSize];

        int clustersRead = nresData.readVCN(startCluster, tmp, 0, clustersToRead);

        if (clustersRead > 0 && limitToInitialised) {
            // Any part of the buffer past the 'initialised' part of the attribute is uninitialised and must be read
            // as zeros. Annoyingly the initialised portion isn't even cluster aligned, so the tail of the last
            // initialised cluster holds whatever happened to be on disk and has to be cleared here.

            long uninitialisedStart = initialisedSize - startCluster * (long) clusterSize;
            int startIndex = (int) Math.min(Math.max(uninitialisedStart, 0), tmp.length);

            if (startIndex < tmp.length) {
                Arrays.fill(tmp, startIndex, tmp.length, (byte) 0);
            }
        }

        if (log.isDebugEnabled()) {
            log.debug("{}:readData: read {} from non-resident attributes", referenceNumber, clustersRead);
        }

        if (clustersRead != clustersToRead) {
            throw new IOException("Requested " + clustersToRead + " clusters but only read " + clustersRead +
                ", file offset = " + fileOffset + ", file record = " + this);
        }

        System.arraycopy(tmp, (int) (fileOffset % clusterSize), dest, off, len);
    }

    /**
     * Gets the compression units of a stream that fail strict LZNT1, by the VCN they start at. Their decoded bytes are
     * not reliable: such a unit is usually read from clusters that now hold other data.
     *
     * <p>Every unit is checked: one that this record hasn't read yet is read now, so the result doesn't depend on
     * what was read before. In the unit that holds the valid data length, a last chunk cut short, or a short chunk
     * followed by slack rather than an end marker, is expected and isn't reported. When the first extent isn't
     * found, the last unit is taken to hold it. Units wholly past it were never written and aren't reported.</p>
     *
     * @param attributeType the attribute type.
     * @param streamName    the stream name, or {@code null} for the default stream.
     * @return the problems for each failing unit, in VCN order; empty if there are none.
     * @throws IOException if a unit can't be read.
     */
    public SortedMap<Long, Set<CompressionUnitProblem>> getCorruptCompressionUnits(NTFSAttribute.Types attributeType,
                                                                                String streamName)
        throws IOException {
        TreeMap<Long, CompressedDataRun> units = new TreeMap<>();
        Iterator<NTFSAttribute> attributes = findAttributesByTypeAndName(attributeType, streamName);
        long initialisedSize = -1;

        while (attributes.hasNext()) {
            NTFSAttribute attribute = attributes.next();
            if (attribute.isResident() || !attribute.isCompressedAttribute()) {
                continue;
            }

            NTFSNonResidentAttribute nonResident = (NTFSNonResidentAttribute) attribute;
            if (nonResident.getStartVCN() == 0) {
                initialisedSize = nonResident.getAttributeInitializedSize();
            }

            for (DataRunInterface run : nonResident.getDataRuns()) {
                if (run instanceof CompressedDataRun) {
                    units.put(run.getFirstVcn(), (CompressedDataRun) run);
                }
            }
        }

        int clusterSize = getClusterSize();
        if (initialisedSize < 0 && !units.isEmpty()) {
            CompressedDataRun last = units.lastEntry().getValue();
            initialisedSize = last.getFirstVcn() * (long) clusterSize + 1;
        }

        SortedMap<Long, Set<CompressionUnitProblem>> corrupt = new TreeMap<>();
        for (CompressedDataRun unit : units.values()) {
            long unitStart = unit.getFirstVcn() * (long) clusterSize;
            if (unitStart >= initialisedSize) {
                continue;
            }

            if (!unit.isChecked()) {
                int clusters = (int) unit.getLength();
                unit.readClusters(unit.getFirstVcn(), new byte[clusters * clusterSize], 0, clusters, clusterSize,
                    getVolume());
            }

            Set<CompressionUnitProblem> problems = unit.getProblems();
            if (problems.isEmpty()) {
                continue;
            }

            long unitEnd = unitStart + unit.getLength() * clusterSize;
            if (initialisedSize > unitStart && initialisedSize < unitEnd) {
                Set<CompressionUnitProblem> rest = new LinkedHashSet<>(problems);
                rest.remove(CompressionUnitProblem.CHUNK_PAST_STORED_DATA);
                rest.remove(CompressionUnitProblem.SHORT_CHUNK);
                problems = Collections.unmodifiableSet(rest);
            }

            if (!problems.isEmpty()) {
                corrupt.put(unit.getFirstVcn(), problems);
            }
        }

        return corrupt;
    }

    @Override
    public String toString() {
        String fileName = null;

        try {
            // Only look at stored attributes to determine the file name to avoid a possible stack overflow
            for (NTFSAttribute attribute : getAllStoredAttributes()) {
                if (attribute.getAttributeType() == NTFSAttribute.Types.FILE_NAME) {
                    FileNameAttribute fileNameAttribute = (FileNameAttribute) attribute;
                    if (fileName == null || fileNameAttribute.getNameSpace() == FileNameAttribute.NameSpace.WIN32) {
                        fileName = fileNameAttribute.getFileName();
                    }
                }
            }
        } catch (Exception e) {
            log.debug("Error getting file name for file record: " + referenceNumber, e);
        }

        if (isInUse()) {
            return String.format("FileRecord [%d name='%s']", referenceNumber, fileName);
        } else {
            return String.format("FileRecord [%d unused name='%s']", referenceNumber, fileName);
        }
    }

    /**
     * Reads in all attributes referenced by the attribute-list attribute, merging the fragments of each split
     * attribute into its first. The list names this record's attributes too, so the result also holds those, and
     * any attributes stored here that the list does not name, such as the attribute list itself, come first.
     *
     * @param recordSupplier the FILE record supplier.
     * @return the list of attributes.
     */
    private List<NTFSAttribute> readAttributeListAttributes(FileRecordSupplier recordSupplier) {
        Iterator<AttributeListEntry> entryIterator;
        try {
            if (getAttributeListAttribute() == null) {
                return Collections.emptyList();
            }
            entryIterator = attributeListAttribute.getAllEntries();
        } catch (Exception e) {
            throw new IllegalStateException("Error getting attributes from attribute list, file record: " +
                referenceNumber, e);
        }

        AttributeListBuilder attributeListBuilder = new AttributeListBuilder();
        Set<NTFSAttribute> listedHere = new LinkedHashSet<>();

        while (entryIterator.hasNext()) {
            AttributeListEntry entry = entryIterator.next();

            try {
                // If it's resident (i.e. in the current file record) then we don't need to
                // look it up, and doing so would risk infinite recursion.
                NTFSAttribute attribute;
                if (entry.getFileReferenceNumber() == referenceNumber) {
                    attribute = findStoredAttributeByID(entry.getAttributeID());
                    if (attribute != null) {
                        listedHere.add(attribute);
                    }
                    attributeListBuilder.add(attribute);
                } else {
                    if (entry.getFileReferenceNumber() == 0) {
                        log.debug("{}:Skipping lookup for entry: {}", referenceNumber, entry);
                        continue;
                    }

                    if (log.isDebugEnabled()) {
                        log.debug("{}:Looking up MFT entry for: {}", referenceNumber, entry.getFileReferenceNumber());
                    }

                    FileRecord holdingRecord = recordSupplier.getRecord(entry.getFileReferenceNumber());
                    if (holdingRecord == null) {
                        log.error("Failed to look up holding record {} for entry '{}'", referenceNumber, entry);
                        attributeListIncomplete = true;
                    } else if (!holds(holdingRecord, entry)) {
                        log.info("{}:Skipping entry '{}': record {} (base {}, sequence {}) belongs to another file",
                            referenceNumber, entry, entry.getFileReferenceNumber(),
                            holdingRecord.getBaseReferenceNumber(), holdingRecord.getSequenceNumber());
                        attributeListIncomplete = true;
                    } else {
                        attribute = holdingRecord.findStoredAttributeByID(entry.getAttributeID());

                        if (attribute == null) {
                            if (isInUse()) {
                                log.error("Failed to find an attribute matching entry '{}' in the holding record, ref={}", entry, referenceNumber);
                            }
                            attributeListIncomplete = true;
                            if (storedAttributeFailure == null) {
                                // The holding record's own walk may have stopped before the attribute
                                storedAttributeFailure = holdingRecord.storedAttributeFailure;
                            }
                        } else {
                            attributeListBuilder.add(attribute);
                        }
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("Error getting MFT or FileRecord for attribute in list, ref = 0x" +
                    Long.toHexString(entry.getFileReferenceNumber()) + " record=" + this, e);
            }
        }

        List<NTFSAttribute> attributes = new ArrayList<>();
        for (NTFSAttribute attribute : getAllStoredAttributes()) {
            if (attribute != null && !listedHere.contains(attribute)) {
                attributes.add(attribute);
            }
        }
        attributes.addAll(attributeListBuilder.toList());
        return attributes;
    }

    /**
     * Checks that a record named by an attribute list entry is still this file's extension record. Once a file is
     * deleted its extension records can be reused by another file, whose attributes would otherwise be taken as this
     * one's.
     *
     * <p>Freeing a record increments its sequence number, so the extension records of a deleted file are one past
     * the sequence its list recorded. The $MFT's extension records have base reference 0, like every base record,
     * so for the $MFT only the sequence tells them apart.</p>
     *
     * @param holdingRecord the record the entry names.
     * @param entry         the entry.
     * @return {@code true} if the record belongs to this file.
     */
    private boolean holds(FileRecord holdingRecord, AttributeListEntry entry) {
        if (holdingRecord.getBaseReferenceNumber() != referenceNumber) {
            return false;
        }

        int listed = (int) entry.getFileSequenceNumber();
        int actual = holdingRecord.getSequenceNumber();
        if (actual == listed) {
            return true;
        }

        int freed = (listed + 1) & 0xFFFF;
        return !isInUse() && !holdingRecord.isInUse() && actual == (freed == 0 ? 1 : freed);
    }

    /**
     * Fails if the thread was interrupted while the attributes in other records were read, as {@link #getAllAttributes()} then
     * gives only a part of them. The next call reads them again.
     *
     * @throws IOException if it was.
     */
    public synchronized void checkAttributesNotInterrupted() throws IOException {
        getAllAttributes();
        if (Interruptions.isInterruption(attributeListFailure)) {
            throw new IOException("Interrupted reading the attributes of record " + referenceNumber, attributeListFailure);
        }
    }

    /**
     * Checks whether attributes may be missing from {@link #getAllAttributes()}: the walk of the stored attributes
     * stopped at one it couldn't read, so a $ATTRIBUTE_LIST past it isn't seen, or an entry of the attribute list was
     * left out because its holding record couldn't be read, didn't hold the attribute, or now belongs to another
     * file.
     *
     * @return {@code true} if the attributes may be incomplete.
     */
    public boolean isAttributeListIncomplete() {
        getAllAttributes();
        return attributeListIncomplete;
    }

    /**
     * Works out how far into the record the attribute walk is allowed to go: the used size for a record in use, and
     * the allocated size for a deleted one, bounded by what is in the buffer.
     *
     * <p>On a deleted record the used size is often stale and cuts through an attribute, while the chain past it is
     * intact and ends on the marker within the allocated size. On a record in use it is current, and the slack past
     * it can still hold attributes of the record's previous owner, which must not be read as live. A deleted record
     * whose allocated size is implausible falls back to the used size. When both are implausible the buffer is the
     * only bound, so a buffer holding several records must not be passed with a corrupt record in it.</p>
     *
     * @return the exclusive upper bound, relative to the start of the record.
     */
    private int getAttributeWalkLimit() {
        int limit = getBuffer().length - getOffset();
        int minimum = getFirstAttributeOffset() + 8;

        long allocatedSize = getAllocatedSize();
        boolean allocatedPlausible = allocatedSize >= minimum && allocatedSize <= limit;
        if (allocatedPlausible) {
            limit = (int) allocatedSize;
        }

        long usedSize = getRealSize();
        if ((isInUse() || !allocatedPlausible) && usedSize >= minimum && usedSize < limit) {
            limit = (int) usedSize;
        }

        return limit;
    }

    /**
     * Reads in the stored attributes.
     *
     * @return the stored attributes.
     */
    public List<NTFSAttribute> readStoredAttributes() {
        AttributeListBuilder attributeListBuilder = new AttributeListBuilder();
        int offset = getFirstAttributeOffset();

        // Without this bound a corrupt size walks off the end of the buffer.
        final int limit = getAttributeWalkLimit();

        while (true) {
            if (offset < 0 || offset + 4 > limit) {
                log.debug("{}:Attribute offset {} is outside the record (limit {}), stopping the walk",
                    referenceNumber, offset, limit);
                break;
            }

            int type = getUInt32AsInt(offset);

            if (type == 0xFFFFFFFF) {
                // Normal end of list condition.
                break;
            } else if (offset + NTFSAttribute.COMMON_HEADER_LENGTH > limit ||
                       offset + NTFSAttribute.getHeaderLength(this, offset) > limit) {
                // The end of list marker is only four bytes, so a whole header is only needed once a real attribute
                // turns out to follow. Building one reads all of it, so check for all of it first.
                log.debug("{}:Attribute header at offset {} runs past the end of the record (limit {}), stopping " +
                          "the walk", referenceNumber, offset, limit);
                break;
            } else {
                NTFSAttribute attribute;
                try {
                    attribute = NTFSAttribute.getAttribute(FileRecord.this, offset);
                } catch (RuntimeException e) {
                    stopWalk(offset, attributeListBuilder, e);
                    break;
                }

                if (attribute != null) {
                    if (log.isDebugEnabled()) {
                        log.debug("{}:Attribute: {}", referenceNumber, attribute.toDebugString());
                    }

                    int offsetToNextOffset = attribute.getSize();
                    if (offsetToNextOffset <= 0) {
                        log.debug("Non-positive offset, preventing infinite loop.  Data on disk may be corrupt.  "
                                  + "referenceNumber = {}", referenceNumber);
                        break;
                    } else if (offset + offsetToNextOffset > limit) {
                        log.debug("{}:Attribute at offset {} has size {} which runs past the end of the record "
                                  + "(limit {}).  Data on disk may be corrupt.", referenceNumber, offset,
                            offsetToNextOffset, limit);
                        break;
                    } else {
                        try {
                            attributeListBuilder.add(attribute);
                        } catch (RuntimeException e) {
                            stopWalk(offset, attributeListBuilder, e);
                            break;
                        }

                        if (offset < getRealSize() && offset + offsetToNextOffset > getRealSize()) {
                            log.debug("{}:Attribute at offset {} runs past the used size {}", referenceNumber, offset,
                                getRealSize());
                        }
                        offset += offsetToNextOffset;
                    }
                } else {
                    if (isInUse()) {
                        log.info("{}:attribute at offset {} invalid", referenceNumber, offset);
                    }
                    break;
                }
            }
        }

        return attributeListBuilder.toList();
    }

    /**
     * Records that the walk stopped at an attribute it couldn't read, keeping the ones before it.
     */
    private void stopWalk(int offset, AttributeListBuilder attributeListBuilder, RuntimeException e) {
        log.debug("{}:Attribute at offset {} could not be read, keeping the {} before it", referenceNumber, offset,
            attributeListBuilder.toList().size(), e);
        storedAttributeFailure = e;
        attributeListIncomplete = true;
    }

    /**
     * An iterator for filtering another iterator.
     */
    private abstract static class FilteredAttributeIterator implements Iterator<NTFSAttribute> {
        private final Iterator<NTFSAttribute> attributes;
        private NTFSAttribute cached;
        private boolean hasCached;

        private FilteredAttributeIterator(Iterator<NTFSAttribute> attributes) {
            this.attributes = attributes;
        }

        @Override
        public boolean hasNext() {
            if (hasCached) {
                return true;
            } else {
                nextMatch();
                return hasCached;
            }
        }

        @Override
        public NTFSAttribute next() {
            if (hasNext()) {
                hasCached = false;
                return cached;
            }

            throw new NoSuchElementException();
        }

        /**
         * Gets the next matching attribute.
         *
         * @return the next match.
         */
        private NTFSAttribute nextMatch() {
            while (attributes.hasNext()) {
                NTFSAttribute attribute = attributes.next();

                if (matches(attribute)) {
                    hasCached = true;
                    cached = attribute;
                    return attribute;
                }
            }

            hasCached = false;
            return null;
        }

        /**
         * Implemented by subclasses to perform matching logic.
         *
         * @param attr the attribute.
         * @return {@code true} if it matches, {@code false} otherwise.
         */
        protected abstract boolean matches(NTFSAttribute attr);

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }
    }
}
