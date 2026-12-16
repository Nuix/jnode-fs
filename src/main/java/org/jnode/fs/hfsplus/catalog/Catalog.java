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
 
package org.jnode.fs.hfsplus.catalog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import org.jnode.fs.hfsplus.HFSPlusParams;
import org.jnode.fs.hfsplus.HfsPlusFileSystem;
import org.jnode.fs.hfsplus.HfsPlusForkData;
import org.jnode.fs.hfsplus.HfsUnicodeString;
import org.jnode.fs.hfsplus.SuperBlock;
import org.jnode.fs.hfsplus.tree.BTHeaderRecord;
import org.jnode.fs.hfsplus.tree.IndexRecord;
import org.jnode.fs.hfsplus.tree.LeafRecord;
import org.jnode.fs.hfsplus.tree.NodeDescriptor;
import org.jnode.util.BigEndian;
import org.jnode.util.ByteBufferUtils;
import org.jnode.util.NumberUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Catalog {

    private static final Logger log = LoggerFactory.getLogger(Catalog.class);

    /**
     * The most levels a lookup descends before it treats the B-tree as damaged (an index that points back up). 32 is a
     * margin chosen here, not a limit from TN1150, which bounds the depth only by the header record's 16-bit
     * {@code treeDepth} field. It is far above any real catalog: macOS writes catalog nodes of 4 KiB or more, and an
     * index node of 4 KiB holds at least seven records even with the longest keys (516 bytes), so each level divides
     * the count by seven or more and even 2^33 records (2^32 CNIDs, each with a thread record) need about 13 levels.
     */
    private static final int MAX_TREE_DEPTH = 32;

    private HfsPlusFileSystem fs;

    /**
     * B-Tree node descriptor
     */
    private NodeDescriptor btnd;

    /**
     * B-Tree Header record
     */
    private BTHeaderRecord bthr;

    private HfsPlusForkData catalogFile;

    private ByteBuffer buffer;

    /**
     * Create Catalog based on meta-data that exist on the file system.
     *
     * @param fs HFS+ file system that contains catalog informations.
     * @throws IOException
     */
    public Catalog(final HfsPlusFileSystem fs) throws IOException {
        log.debug("Load B-Tree catalog file.");
        this.fs = fs;
        SuperBlock sb = fs.getVolumeHeader();
        catalogFile = sb.getCatalogFile();

        if (!catalogFile.getExtent(0).isEmpty()) {
            buffer = ByteBuffer.allocate(NodeDescriptor.BT_NODE_DESCRIPTOR_LENGTH +
                BTHeaderRecord.BT_HEADER_RECORD_LENGTH);
            catalogFile.read(fs, 0, buffer);
            buffer.rewind();
            byte[] data = ByteBufferUtils.toArray(buffer);
            log.debug("Load catalog node descriptor.");
            btnd = new NodeDescriptor(data, 0);
            log.debug(btnd.toString());
            log.debug("Load catalog header record.");
            bthr = new BTHeaderRecord(data, NodeDescriptor.BT_NODE_DESCRIPTOR_LENGTH);
            log.debug(bthr.toString());

        }
    }

    /**
     * Create new Catalog
     *
     * @param params
     */
    public Catalog(HFSPlusParams params, HfsPlusFileSystem fs) {
        log.debug("Create B-Tree catalog file.");
        this.fs = fs;
        int nodeSize = params.getCatalogNodeSize();
        int bufferLength = 0;
        log.debug("Create catalog node descriptor.");
        btnd = new NodeDescriptor(0, 0, NodeDescriptor.BT_HEADER_NODE, 0, 3);
        log.debug(btnd.toString());
        bufferLength += NodeDescriptor.BT_NODE_DESCRIPTOR_LENGTH;
        //
        int totalNodes = params.getCatalogClumpSize() / params.getCatalogNodeSize();
        int freeNodes = totalNodes - 2;
        log.debug("Create catalog header record.");
        bthr =
            new BTHeaderRecord(1, 1, params.getInitializeNumRecords(), 1, 1, nodeSize,
                CatalogKey.MAXIMUM_KEY_LENGTH, totalNodes, freeNodes,
                params.getCatalogClumpSize(), BTHeaderRecord.BT_TYPE_HFS,
                BTHeaderRecord.KEY_COMPARE_TYPE_CASE_FOLDING,
                BTHeaderRecord.BT_VARIABLE_INDEX_KEYS_MASK +
                    BTHeaderRecord.BT_BIG_KEYS_MASK);
        log.debug(bthr.toString());
        bufferLength += BTHeaderRecord.BT_HEADER_RECORD_LENGTH;
        log.debug("Create root node.");
        long rootNodePosition = bthr.getRootNode() * nodeSize;
        bufferLength += (rootNodePosition - bufferLength);
        CatalogLeafNode rootNode = createRootNode(params);
        buffer = ByteBuffer.allocate(bufferLength + bthr.getNodeSize());
        buffer.put(btnd.getBytes());
        buffer.put(bthr.getBytes());
        buffer.position((int) rootNodePosition);
        buffer.put(rootNode.getBytes());
        buffer.rewind();
    }

    /**
     * Save catalog file to disk.
     *
     * @throws IOException
     */
    public void update() throws IOException {
        SuperBlock vh = fs.getVolumeHeader();
        long offset = vh.getCatalogFile().getExtent(0).getStartOffset(vh.getBlockSize());
        fs.getApi().write(offset, this.getBytes());
    }

    private CatalogLeafNode createRootNode(HFSPlusParams params) {
        int nodeSize = params.getCatalogNodeSize();
        NodeDescriptor nd =
            new NodeDescriptor(0, 0, NodeDescriptor.BT_LEAF_NODE, 1,
                params.getInitializeNumRecords());
        CatalogLeafNode rootNode = new CatalogLeafNode(nd, nodeSize);
        // First record (folder)
        HfsUnicodeString name = new HfsUnicodeString(params.getVolumeName());
        CatalogKey ck = new CatalogKey(CatalogNodeId.HFSPLUS_POR_CNID, name);
        CatalogFolder folder =
            new CatalogFolder(params.isJournaled() ? 2 : 0, CatalogNodeId.HFSPLUS_ROOT_CNID);
        LeafRecord record = new LeafRecord(ck, folder.getBytes());
        rootNode.addNodeRecord(record);
        // Second record (thread)
        CatalogKey tck = new CatalogKey(CatalogNodeId.HFSPLUS_POR_CNID, name);
        CatalogThread ct =
            new CatalogThread(CatalogFolder.RECORD_TYPE_FOLDER_THREAD,
                CatalogNodeId.HFSPLUS_ROOT_CNID, new HfsUnicodeString(""));
        record = new LeafRecord(tck, ct.getBytes());
        rootNode.addNodeRecord(record);
        log.debug(rootNode.toString());
        return rootNode;
    }

    /**
     * Create a new node in the catalog B-Tree.
     *
     * @param filename
     * @param parentId
     * @param nodeId
     * @param nodeType
     * @return the new node instance
     */
    public CatalogLeafNode createNode(String filename, CatalogNodeId parentId, CatalogNodeId nodeId,
                                      int nodeType) throws IOException {
        CatalogLeafNode node;
        HfsUnicodeString name = new HfsUnicodeString(filename);
        // find parent leaf record.
        LeafRecord record = this.getRecord(parentId, name);
        if (record == null) {
            NodeDescriptor nd = new NodeDescriptor(0, 0, NodeDescriptor.BT_LEAF_NODE, 1, 2);
            node = new CatalogLeafNode(nd, 8192);
            // Normal record
            CatalogKey key = new CatalogKey(parentId, name);
            if (nodeType == CatalogFolder.RECORD_TYPE_FOLDER) {
                CatalogFolder folder = new CatalogFolder(0, parentId);
                key = new CatalogKey(parentId, name);
                record = new LeafRecord(key, folder.getBytes());
                node.addNodeRecord(record);
            } else {
                // Catalog file
            }
            // Thread record
            key = new CatalogKey(parentId, name);
            int threadType;
            if (nodeType == CatalogFolder.RECORD_TYPE_FOLDER) {
                threadType = CatalogFolder.RECORD_TYPE_FOLDER_THREAD;
            } else {
                threadType = CatalogFile.RECORD_TYPE_FILE_THREAD;
            }
            CatalogThread thread = new CatalogThread(threadType, nodeId, name);
            record = new LeafRecord(key, thread.getBytes());
            node.addNodeRecord(record);

        } else {
            throw new IOException("Leaf record for parent (" + parentId.getId() + ") doesn't exist.");
        }
        return node;
    }

    /**
     * @param parentID
     * @return the leaf record, or possibly {code null}.
     * @throws IOException
     */
    public final LeafRecord getRecord(final CatalogNodeId parentID) throws IOException {
        long currentOffset = 0;
        LeafRecord lr = null;
        int nodeSize = bthr.getNodeSize();
        ByteBuffer nodeData = ByteBuffer.allocate(nodeSize);
        catalogFile.read(fs, (bthr.getRootNode() * nodeSize), nodeData);
        nodeData.rewind();
        byte[] data = ByteBufferUtils.toArray(nodeData);
        NodeDescriptor nd = new NodeDescriptor(data, 0);

        while (nd.isIndexNode()) {
            CatalogIndexNode node = new CatalogIndexNode(data, nodeSize);
            IndexRecord record = (IndexRecord) node.find(new CatalogKey(parentID));
            currentOffset = record.getIndex() * nodeSize;
            nodeData = ByteBuffer.allocate(nodeSize);
            catalogFile.read(fs, currentOffset, nodeData);
            nodeData.rewind();
            data = ByteBufferUtils.toArray(nodeData);
            nd = new NodeDescriptor(nodeData.array(), 0);
        }

        if (nd.isLeafNode()) {
            CatalogLeafNode node = new CatalogLeafNode(data, nodeSize);
            lr = (LeafRecord) node.find(new CatalogKey(parentID));
        }
        return lr;
    }

    /**
     * Find leaf records corresponding to parentID. The search begin at the root
     * node of the tree.
     *
     * @param parentID Parent node id
     * @return Array of LeafRecord
     * @throws IOException
     */
    public final List<LeafRecord> getRecords(final CatalogNodeId parentID) throws IOException {
        return getRecords(parentID, getBTHeaderRecord().getRootNode());
    }

    /**
     * Find leaf records corresponding to parentID. The search begin at the node
     * corresponding to the index passed as parameter.
     *
     * @param parentID   Parent node id
     * @param nodeNumber Index of node where the search begin.
     * @return Array of LeafRecord
     * @throws IOException
     */
    public final List<LeafRecord> getRecords(final CatalogNodeId parentID, final long nodeNumber)
        throws IOException {
        try {
            long currentNodeNumber = nodeNumber;
            int nodeSize = getBTHeaderRecord().getNodeSize();
            ByteBuffer nodeData = ByteBuffer.allocate(nodeSize);
            catalogFile.read(fs, (currentNodeNumber * nodeSize), nodeData);
            byte[] datas = nodeData.array();
            NodeDescriptor nd = new NodeDescriptor(datas, 0);
            if (nd.isIndexNode()) {
                CatalogIndexNode node = new CatalogIndexNode(datas, nodeSize);
                IndexRecord[] records = node.findAll(new CatalogKey(parentID));
                List<LeafRecord> lfList = new LinkedList<LeafRecord>();
                for (IndexRecord rec : records) {
                    List<LeafRecord> lfr = getRecords(parentID, rec.getIndex());
                    lfList.addAll(lfr);
                }
                return lfList;
            } else if (nd.isLeafNode()) {
                CatalogLeafNode node = new CatalogLeafNode(nodeData.array(), nodeSize);
                return node.findAll(new CatalogKey(parentID));
            } else {
                log.info(String.format("Node %d wasn't a leaf or index: %s\n%s", nodeNumber, nd, NumberUtils.hex(datas)));
                return Collections.emptyList();
            }

        } catch (Exception e) {
            log.error("Failed to get records.", e);
            throw new IOException(e);
        }
    }

    /**
     * Finds the leaf record with exactly this parent ID and node name. A thread record is found with the CNID of its
     * file or folder and an empty name.
     *
     * <p>Descends from the root node, at each index node following the record before the first record whose key is
     * greater than the key sought (the first record if all are greater), then looks for the exact key in the leaf
     * node reached. Names are compared as Java strings, by UTF-16 code unit. That is the order of an HFSX volume with
     * binary compare. An HFS+ volume orders names with case folding (TN1150), so on a catalog with index nodes a name
     * is missed ({@code null} is returned) whenever case folding orders it against one of the index keys on its way
     * differently from Java order. For example, with index keys {@code afile1.txt} ... {@code afile96.txt},
     * {@code Zfile1.txt} ... {@code Zfile92.txt} (case folded, a before Z), {@code Zfile92.txt} is looked for in the
     * first leaf node (Java puts Z before a, so the descent stops at the first lowercase key), and {@code link.txt},
     * which HFS+ puts before every {@code Zfile} key, is looked for in the leaf node of {@code Zfile92.txt}. Uppercase
     * against lowercase initials is the common case; non-ASCII characters and punctuation that case folding orders
     * differently are others. A volume whose catalog is a single leaf node, and names compared with keys of the same
     * case, are not affected. On a folder with many names of mixed-case initials, a large share of its names can be
     * missed. The listing ({@link #getRecords(CatalogNodeId)}) is not affected.</p>
     *
     * <p>One exception is handled: HFS+ sorts the NUL character after every other character (TN1150), where Java sorts
     * it first, so a name with a NUL character (such as {@code "\0\0\0\0HFS+ Private Data"}, the private data
     * directory) can sit in a later leaf node than the descent reaches. If the first descent does not find such a
     * name, or fails, a second descent looks for the part of the name before its first NUL followed by
     * {@code U+FFFF}, which reaches the leaf node holding the last name with that prefix, where HFS+ puts it. So a
     * lookup makes at most two descents.</p>
     *
     * @param parentID the parent folder's CNID, or the CNID of the file or folder for a thread record.
     * @param nodeName the node name, empty for a thread record.
     * @return the leaf record, or {@code null} if the leaf node reached (or, for a name with a NUL character, neither
     *     leaf node reached) holds no record with that key.
     * @throws IOException if the catalog's header record is missing, a node cannot be read or cannot be parsed, or the
     *     descent reaches an index node with no records or a node that is neither an index node nor a leaf node (a
     *     damaged node; the message gives node -1 for the header record), or the descent passes more
     *     levels than a catalog B-tree can have (a damaged tree whose index points back up), or no record of the leaf
     *     node reached has the key and one of its records could not be read (a damaged record is skipped when another
     *     record has the key). For a name with a NUL character, the first descent's failure is thrown when the second
     *     descent does not find the record either, with the second descent's failure, if any, suppressed in it; the
     *     first descent's failure is logged at debug level when the second descent finds the record.
     */
    public final LeafRecord getRecord(final CatalogNodeId parentID, final HfsUnicodeString nodeName)
        throws IOException {
        CatalogKey key = new CatalogKey(parentID, nodeName);
        String name = nodeName.getUnicodeString();
        int nul = name.indexOf('\0');
        if (nul < 0) {
            return getRecord(key, key);
        }

        IOException firstFailure = null;
        try {
            LeafRecord record = getRecord(key, key);
            if (record != null) {
                return record;
            }
        } catch (IOException e) {
            firstFailure = e;
        }
        CatalogKey afterPrefix = new CatalogKey(parentID, new HfsUnicodeString(name.substring(0, nul) + '\uffff'));
        try {
            LeafRecord record = getRecord(afterPrefix, key);
            if (record != null && firstFailure != null) {
                log.debug("Found " + describe(key) + " by a second descent after the first failed: " + firstFailure);
            }
            if (record != null || firstFailure == null) {
                return record;
            }
        } catch (IOException e) {
            if (firstFailure == null) {
                throw e;
            }
            firstFailure.addSuppressed(e);
        }
        throw firstFailure;
    }

    /**
     * One descent from the root node.
     *
     * @param searchKey the key that picks the child of each index node.
     * @param key the exact key looked for in the leaf node reached.
     * @return the leaf record, or {@code null}.
     * @throws IOException see {@link #getRecord(CatalogNodeId, HfsUnicodeString)}.
     */
    private LeafRecord getRecord(CatalogKey searchKey, CatalogKey key) throws IOException {
        long nodeNumber = -1;

        try {
            // The header record is missing when the catalog fork has no first extent.
            int nodeSize = getBTHeaderRecord().getNodeSize();
            nodeNumber = getBTHeaderRecord().getRootNode();

            for (int level = 0; level < MAX_TREE_DEPTH; level++) {
                ByteBuffer nodeData = ByteBuffer.allocate(nodeSize);
                catalogFile.read(fs, nodeNumber * nodeSize, nodeData);
                byte[] data = nodeData.array();

                NodeDescriptor descriptor = new NodeDescriptor(data, 0);
                if (descriptor.isLeafNode()) {
                    return findExact(data, nodeSize, nodeNumber, key);
                } else if (!descriptor.isIndexNode()) {
                    throw new IOException("Damaged catalog node " + nodeNumber +
                        ": neither an index nor a leaf node, looking up: " + describe(key));
                }

                IndexRecord child = findChild(new CatalogIndexNode(data, nodeSize), searchKey);
                if (child == null) {
                    throw new IOException("Damaged catalog node " + nodeNumber +
                        ": an index node without records, looking up: " + describe(key));
                }
                nodeNumber = child.getIndex();
            }
        } catch (RuntimeException e) {
            // A damaged catalog: no header record, a fork that cannot be read, offsets or key lengths outside a node,
            // or a key without a name.
            throw new IOException("Damaged catalog node " + nodeNumber + " looking up: " + describe(key), e);
        }

        throw new IOException("Catalog B-tree is deeper than " + MAX_TREE_DEPTH + " levels looking up: " +
            describe(key));
    }

    /**
     * Picks the child of an index node to descend to for a key: the last record whose key is not greater than it, or
     * the first record if every key is greater.
     *
     * @return the record, or {@code null} if the node has no records.
     */
    private static IndexRecord findChild(CatalogIndexNode node, CatalogKey key) {
        int count = node.getNodeDescriptor().getNumRecords();
        IndexRecord child = count > 0 ? node.getNodeRecord(0) : null;
        for (int i = 1; i < count; i++) {
            IndexRecord record = node.getNodeRecord(i);
            if (record.getKey().compareTo(key) > 0) {
                break;
            }
            child = record;
        }
        return child;
    }

    /**
     * Finds the record whose key has exactly this parent ID and node name in a leaf node. ({@link CatalogKey#equals}
     * compares the parent ID only.) Each record is read on its own: a record whose key or size cannot be read is
     * skipped (logged at debug level), so that one damaged record does not hide the others.
     *
     * @return the record, or {@code null} if no record has the key and every record could be read.
     * @throws IOException if no record has the key and a record could not be read: it may be the one sought.
     */
    private static LeafRecord findExact(byte[] data, int nodeSize, long nodeNumber, CatalogKey key)
        throws IOException {
        String name = key.getNodeName().getUnicodeString();
        // A damaged record count is bounded by the offsets that fit in the node after its descriptor.
        int count = Math.min(new NodeDescriptor(data, 0).getNumRecords(),
            (nodeSize - NodeDescriptor.BT_NODE_DESCRIPTOR_LENGTH) / 2 - 1);
        int skipped = 0;
        for (int i = 0; i < count; i++) {
            try {
                int offset = BigEndian.getUInt16(data, nodeSize - (i + 1) * 2);
                int next = BigEndian.getUInt16(data, nodeSize - (i + 2) * 2);
                CatalogKey recordKey = new CatalogKey(data, offset);
                HfsUnicodeString recordName = recordKey.getNodeName();
                if (recordKey.getParentId().getId() == key.getParentId().getId() && recordName != null &&
                    name.equals(recordName.getUnicodeString())) {
                    return new LeafRecord(recordKey, data, offset, next - offset);
                }
            } catch (RuntimeException e) {
                skipped++;
                log.debug("Skipping damaged record " + i + " of catalog node " + nodeNumber + ": " + e);
            }
        }
        if (skipped > 0) {
            throw new IOException("Damaged catalog node " + nodeNumber + ": " + skipped +
                " record(s) could not be read, looking up: " + describe(key));
        }
        return null;
    }

    /**
     * Describes a key for a message: its parent ID and its name, with control characters (such as the NUL characters
     * of the private data directory's name and the carriage return of the private directory data directory's)
     * escaped as a backslash, {@code u} and four hexadecimal digits, so that a logged message carries none.
     */
    static String describe(CatalogKey key) {
        HfsUnicodeString nodeName = key.getNodeName();
        String name = nodeName == null ? "" : nodeName.getUnicodeString();
        StringBuilder text = new StringBuilder("parent ").append(key.getParentId().getId()).append(", name \"");
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c)) {
                text.append(String.format("\\u%04x", (int) c));
            } else {
                text.append(c);
            }
        }
        return text.append('"').toString();
    }

    public final NodeDescriptor getBTNodeDescriptor() {
        return btnd;
    }

    public final BTHeaderRecord getBTHeaderRecord() {
        return bthr;
    }

    public ByteBuffer getBytes() {
        return buffer;
    }

}
