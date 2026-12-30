package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jnode.fs.util.Interruptions;

/**
 * The container files in one directory of a chunk store, {@code <ID>.<generation>.ccc} with both in hexadecimal.
 *
 * <p>The directory is listed once, when first needed, and each container is opened once. So the cost of finding a chunk
 * does not grow with the number of containers. If part of the directory cannot be read, that is remembered too: opening the
 * volume again is the way to try again. An interrupted read is not remembered. An opened container is kept too: there is about
 * one for each GiB of the chunk store, and it holds its file record but no chunks.</p>
 */
final class DedupContainers {

    /**
     * The directory the containers are in.
     */
    interface Directory {
        /**
         * Lists the files.
         *
         * @param files filled with a reference for each file by its name, up to where the directory is damaged. Nothing is
         *              added if there is no such directory.
         * @throws IOException if part of the directory cannot be read.
         */
        void list(Map<String, Long> files) throws IOException;

        DedupFileSource open(long reference) throws IOException;
    }

    private static final Pattern NAME = Pattern.compile("([0-9a-f]{8})\\.([0-9a-f]{8})\\.ccc", Pattern.CASE_INSENSITIVE);

    private final String name;
    private final Directory directory;
    private final Map<Long, DedupContainer> opened = new HashMap<>();

    /** The file of each generation of each container. */
    private Map<Long, TreeMap<Long, Long>> files;

    /** Why the list is not complete, if it is not. */
    private IOException failure;

    DedupContainers(String name, Directory directory) {
        this.name = name;
        this.directory = directory;
    }

    /**
     * Finds a container.
     *
     * @param location a record in the container. If the generation it names is gone, the newest one is used.
     * @return the container, or {@code null} if the directory does not have it.
     * @throws IOException if the directory or the file cannot be read.
     */
    synchronized DedupContainer find(DedupRecordLocation location) throws IOException {
        if (files == null) {
            files = listFiles();
        }

        TreeMap<Long, Long> generations = files.get(location.getContainerId());
        if (generations == null) {
            if (failure != null) {
                throw new IOException(failure.getMessage(), failure);
            }
            return null;
        }

        Long generation = generations.containsKey(location.getGeneration()) ? location.getGeneration() : generations.lastKey();
        Long file = generations.get(generation);
        DedupContainer container = opened.get(file);
        if (container == null) {
            container = new DedupContainer(String.format("%s\\%08x.%08x.ccc", name, location.getContainerId(), generation),
                directory.open(file));
            opened.put(file, container);
        }
        return container;
    }

    private Map<Long, TreeMap<Long, Long>> listFiles() throws IOException {
        Map<String, Long> names = new HashMap<>();
        try {
            directory.list(names);
        } catch (IOException e) {
            if (Interruptions.isInterruption(e)) {
                throw e;
            }
            failure = e;
        }

        Map<Long, TreeMap<Long, Long>> found = new HashMap<>();
        names.forEach((file, reference) -> {
            Matcher matcher = NAME.matcher(file);
            if (matcher.matches()) {
                found.computeIfAbsent(Long.parseLong(matcher.group(1), 16), id -> new TreeMap<>())
                    .put(Long.parseLong(matcher.group(2), 16), reference);
            }
        });
        return found;
    }
}
