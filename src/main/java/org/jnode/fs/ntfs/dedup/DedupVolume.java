package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import org.jnode.fs.ntfs.FileNameAttribute;
import org.jnode.fs.ntfs.FileRecord;
import org.jnode.fs.ntfs.MasterFileTable;
import org.jnode.fs.ntfs.NTFSVolume;
import org.jnode.fs.ntfs.attribute.NTFSAttribute;
import org.jnode.fs.ntfs.attribute.ReparsePointAttribute;
import org.jnode.fs.ntfs.attribute.ReparsePointTags;
import org.jnode.fs.ntfs.index.IndexEntry;
import org.jnode.fs.ntfs.index.NTFSIndex;
import org.jnode.fs.util.Interruptions;

/**
 * The chunk stores of an NTFS volume. They are looked for when the first file needs them.
 */
public final class DedupVolume {

    private static final String[] CHUNK_STORES = {"system volume information", "dedup", "chunkstore"};

    private final NTFSVolume volume;
    private final Map<String, DedupChunkStore> stores = new HashMap<>();

    /** The file reference of each chunk store's directory by its name, once looked for. */
    private Map<String, Long> storeDirectories;
    private IOException failure;

    public DedupVolume(NTFSVolume volume) {
        this.volume = volume;
    }

    /**
     * Checks whether a reparse point is that of a deduplicated file: by its tag, or, in case that is damaged, by its data.
     *
     * @param reparsePoint the reparse point.
     * @return {@code true} if it is.
     * @throws IOException if it cannot be read.
     */
    public static boolean isDedupReparsePoint(ReparsePointAttribute reparsePoint) throws IOException {
        return reparsePoint.getReparseTag() == ReparsePointTags.IO_REPARSE_TAG_DEDUP ||
            DedupReparseData.isUndamaged(reparsePoint.getReparseData());
    }

    /**
     * Opens the content of a deduplicated file.
     *
     * @param file         the file's record.
     * @param reparsePoint its dedup reparse point.
     * @return the content. If the chunks cannot be found, it fails when a part that needs them is read.
     * @throws IOException if the thread was interrupted.
     */
    public DedupStream open(FileRecord file, ReparsePointAttribute reparsePoint) throws IOException {
        DedupReparseData reparseData;
        try {
            reparseData = new DedupReparseData(reparsePoint.getReparseData(), nameOf(file));
        } catch (IOException | RuntimeException e) {
            if (Interruptions.isInterruption(e)) {
                throw e;
            }
            return openUnreadable(file, asIOException("the dedup reparse point cannot be read", e));
        }

        DedupChunkStore store = null;
        IOException storeFailure = null;
        try {
            store = getStore(reparseData.getStoreId());
        } catch (IOException e) {
            if (Interruptions.isInterruption(e)) {
                throw e;
            }
            storeFailure = e;
        }
        return new DedupStream(new RecordSource(file), new DataRunAllocation(file), reparseData, store, storeFailure);
    }

    /**
     * Opens the content of a file whose reparse point cannot be read, but that may be deduplicated: its data attribute is
     * sparse, and the volume has a chunk store. Its sparse parts then fail to read, and so do allocated
     * blocks of zeros.
     *
     * @param file   the file's record.
     * @param reason why the reparse point cannot be read.
     * @return the content, or {@code null} if the file cannot be deduplicated.
     * @throws IOException if the thread was interrupted.
     */
    public DedupStream openIfPossiblyDeduplicated(FileRecord file, IOException reason) throws IOException {
        long length = file.getAttributeTotalSize(NTFSAttribute.Types.DATA, null);
        return new DataRunAllocation(file).isAllocatedUpTo(length) || !hasStores() ? null : openUnreadable(file, reason);
    }

    private static String nameOf(FileRecord file) {
        return "file " + file.getReferenceNumber();
    }

    private static DedupStream openUnreadable(FileRecord file, IOException reason) {
        return new DedupStream(new RecordSource(file), new DataRunAllocation(file), null, null, reason);
    }

    /**
     * Gets a chunk store. A failure is remembered, as for the containers, so that a damaged volume does not search its root
     * directory again for every file. An interruption is not.
     */
    private synchronized DedupChunkStore getStore(String id) throws IOException {
        DedupChunkStore store = stores.get(id);
        if (store == null) {
            listStores();
            Long reference = storeDirectories.get(id.toLowerCase(Locale.ROOT) + ".ddp");
            if (reference == null) {
                throw failure != null ? new IOException(failure.getMessage(), failure)
                    : new IOException("the dedup chunk store " + id + " is missing");
            }
            store = new DedupChunkStore(folder -> new DedupContainers(folder, new StoreFolder(reference, folder)));
            stores.put(id, store);
        }
        return store;
    }

    /**
     * Checks whether the volume has chunk stores, or may have as it is too damaged to tell.
     */
    private synchronized boolean hasStores() throws IOException {
        listStores();
        return failure != null || !storeDirectories.isEmpty();
    }

    private void listStores() throws IOException {
        if (storeDirectories != null) {
            return;
        }
        Map<String, Long> found = new HashMap<>();
        try {
            Long directory = (long) MasterFileTable.SystemFiles.ROOT;
            for (int i = 0; i < CHUNK_STORES.length && directory != null; i++) {
                directory = find(directory, CHUNK_STORES[i]);
            }
            if (directory != null) {
                list(directory, found);
            }
        } catch (IOException e) {
            if (Interruptions.isInterruption(e)) {
                throw e;
            }
            failure = e;
        }
        storeDirectories = found;
    }

    /**
     * Finds a file in a directory.
     *
     * @param name the name in lower case.
     * @return the file's reference, or {@code null} if it is not there.
     */
    private Long find(long directory, String name) throws IOException {
        Long[] found = {null};
        visit(directory, (file, reference) -> {
            found[0] = file.equals(name) ? reference : null;
            return found[0] == null;
        });
        return found[0];
    }

    private void list(long directory, Map<String, Long> files) throws IOException {
        visit(directory, (file, reference) -> {
            files.put(file, reference);
            return true;
        });
    }

    /**
     * Visits the files of a directory, by name in lower case and reference, until the visitor returns {@code false}.
     */
    private void visit(long directory, BiPredicate<String, Long> visitor) throws IOException {
        try {
            Iterator<IndexEntry> entries = new NTFSIndex(getRecord(directory), "$I30").iterator();
            boolean more = true;
            while (more && entries.hasNext()) {
                IndexEntry entry = entries.next();
                String name = new FileNameAttribute.Structure(entry, IndexEntry.CONTENT_OFFSET).getFileName();
                more = visitor.test(name.toLowerCase(Locale.ROOT), entry.getFileReferenceNumber());
            }
        } catch (RuntimeException e) {
            // The index classes throw these for a damaged directory
            throw asIOException("a directory of the dedup chunk store cannot be read", e);
        }
    }

    private FileRecord getRecord(long reference) throws IOException {
        FileRecord record = volume.getMFT().getRecord(reference);
        record.checkAttributesNotInterrupted();
        return record;
    }

    private static IOException asIOException(String message, Exception e) {
        return e instanceof IOException ? (IOException) e : new IOException(message + ": " + e, e);
    }

    /**
     * A directory of containers in a chunk store.
     */
    private final class StoreFolder implements DedupContainers.Directory {
        private final long store;
        private final String name;

        StoreFolder(long store, String name) {
            this.store = store;
            this.name = name.toLowerCase(Locale.ROOT);
        }

        @Override
        public void list(Map<String, Long> files) throws IOException {
            Long folder = find(store, name);
            if (folder != null) {
                DedupVolume.this.list(folder, files);
            }
        }

        @Override
        public DedupFileSource open(long reference) throws IOException {
            return new RecordSource(getRecord(reference));
        }
    }

    /**
     * Reads the unnamed data attribute of a record as it is stored. This never reads through a chunk store, so a
     * container that claims to be deduplicated cannot make the reads go round in a circle.
     */
    private static final class RecordSource implements DedupFileSource {
        private final FileRecord file;

        RecordSource(FileRecord file) {
            this.file = file;
        }

        @Override
        public String toString() {
            return nameOf(file);
        }

        @Override
        public long getLength() {
            return file.getAttributeTotalSize(NTFSAttribute.Types.DATA, null);
        }

        @Override
        public void read(long offset, byte[] dest, int destOffset, int length) throws IOException {
            file.readData(NTFSAttribute.Types.DATA, null, offset, dest, destOffset, length, true);
        }
    }
}
