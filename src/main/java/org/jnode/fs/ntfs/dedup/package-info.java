/**
 * Reads files that the Data Deduplication role of Windows Server has optimised.
 *
 * <p>Such a file has an {@code IO_REPARSE_TAG_DEDUP} reparse point, and its unnamed data attribute is sparse. The content
 * is in the volume's chunk store, {@code \System Volume Information\Dedup\ChunkStore\{GUID}.ddp}:</p>
 *
 * <pre>
 * reparse point -&gt; one entry for each range of the file  ({@link org.jnode.fs.ntfs.dedup.DedupRange})
 *               -&gt; stream map in Stream\*.ccc            ({@link org.jnode.fs.ntfs.dedup.DedupStreamMap})
 *               -&gt; chunks in Data\*.ccc or Hotspot\*.ccc ({@link org.jnode.fs.ntfs.dedup.DedupChunkStore})
 * </pre>
 *
 * <p>Microsoft does not document the format. The layouts here come from "Forensic analysis of deduplicated file systems"
 * (Lanterna and Barili, DFRWS EU 2017) and from the MIT licensed DiscUtils. They were checked against one volume that Windows
 * Server 2025 deduplicated (format 0x0103, one range for each file) and against 165 files of the short format 0x0201 from
 * a published sample. {@code SOURCE.md} of the tests says where to get both. The hashes of the chunks match in both, and so do
 * the checksums of the reparse points. Several ranges in a file, format 0x0102, moved records, the {@code Hotspot} directory
 * and later container generations were not in that data, so are tested only with a volume made for it.</p>
 *
 * <p>Up to 68 MiB of stream maps and chunks are kept in memory for each chunk store of an open volume.</p>
 *
 * <p>Known limits. In each case the part of the file concerned fails to read:</p>
 * <ul>
 * <li>A chunk compressed with LZNT1 or XPRESS Huffman, or of more than 1 MiB. Windows is only known to write
 * XPRESS (plain LZ77) chunks and uncompressed ones, of up to 128 KiB.</li>
 * <li>A compressed chunk that is damaged so that it cannot be decompressed to its end, which one lost sector is enough for. All
 * of it fails, up to 128 KiB of each file that has it, though what is before the damage could be decompressed.</li>
 * <li>A range whose stream map is more than 64 MiB, which is enough for about 64 GiB. Ranges are usually 1 GiB, but the short
 * format has one range for the whole file.</li>
 * <li>An allocated block of zeros where the chunk store has other data, if there is no readable recall bitmap. NTFS allocates
 * 64 KiB or more around what is written, so up to 60 KiB around each block written since cannot be read. The bitmap
 * cannot be read if its pages are elsewhere on the volume, which is expected for files over about 128 MiB, or if it uses
 * the default block size. The short format has none, and files with bitmap type 2 neither.</li>
 * <li>A chunk store whose directory, or a directory above it, has a damaged index block before the entry for it. Most of what
 * is listed before the damage is found.</li>
 * <li>A file whose reparse tag is damaged into the one of WOF, which differs in one bit.</li>
 * <li>A moved record that is not among the first 508 of its container's redirection table.</li>
 * </ul>
 *
 * <p>These do not fail:</p>
 * <ul>
 * <li>Without a readable recall bitmap, the data runs tell what was written since. If they are damaged in a way that does not
 * show, a part of the file can have the content from before it was written.</li>
 * <li>A part that the recall bitmap says was written since reads as zeros if the data runs have nothing there, as it may have
 * been cleared later.</li>
 * <li>A chunk that can be read, but does not match its hash, is returned as it is, and so are the chunks of a file whose
 * reparse point does not match its checksum.
 * {@link org.jnode.fs.ntfs.dedup.DedupStream#getDamagedRanges} tells which parts of the file that affects. The other
 * checksums of the chunk store (CRC-64) are not checked, so a stream map overwritten with a part of another one gives the
 * content of another file, if it still ends where it should.</li>
 * <li>A file reads as zeros if its reparse point is damaged in two places: the tag looks like another one of Microsoft, and the
 * data does not match its checksum.</li>
 * <li>So does a deleted file without a reparse point, if it is not flagged as having one either. The paper says that Windows
 * removes the reparse point. What happens to the flag was not checked.</li>
 * </ul>
 */
package org.jnode.fs.ntfs.dedup;
