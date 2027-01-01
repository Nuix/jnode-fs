package org.jnode.fs.ntfs.dedup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.sameInstance;
import static org.junit.Assert.assertThrows;

/**
 * Tests {@link DedupContainers}.
 */
public class DedupContainersTest {

    @Test
    public void testUsesTheGenerationNamedOrTheNewest() throws Exception {
        DedupContainers containers = new DedupContainers("Data", new DedupTestData.TestDirectory(new byte[0],
            Arrays.asList("0000000a.00000001.ccc", "0000000A.0000000F.CCC", "0000000a.00000002.ccc", "0000000b.00000099.ccc",
                "0000000a.000000ff.log", "stamp.dat")));

        DedupContainer newest = find(containers, 10, 15);

        assertThat(find(containers, 10, 7), is(sameInstance(newest)));
        assertThat(find(containers, 10, 2), is(not(sameInstance(newest))));
        assertThat(find(containers, 12, 1), is(nullValue()));
    }

    @Test
    public void testListsTheDirectoryOnceAndOpensEachContainerOnce() throws Exception {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            names.add(String.format("%08x.00000001.ccc", i));
        }
        DedupTestData.TestDirectory directory = new DedupTestData.TestDirectory(new byte[0], names);
        DedupContainers containers = new DedupContainers("Data", directory);

        for (int i = 0; i < 20_000; i++) {
            // Half of the containers are missing, and the generations are all different
            find(containers, i % 4000, i);
        }

        assertThat(directory.listed, is(1));
        assertThat(directory.opened, is(2000));
    }

    @Test
    public void testPartlyReadableDirectoryIsListedOnce() throws Exception {
        int[] listed = {0};
        DedupContainers containers = new DedupContainers("Data", new DedupContainers.Directory() {
            @Override
            public void list(Map<String, Long> files) throws IOException {
                listed[0]++;
                files.put("00000001.00000001.ccc", 0L);
                throw new IOException("damaged");
            }

            @Override
            public DedupFileSource open(long reference) {
                return DedupTestData.source(new byte[0]);
            }
        });

        for (int i = 0; i < 3; i++) {
            assertThat(find(containers, 1, 1), is(notNullValue()));
            assertThat(assertThrows(IOException.class, () -> find(containers, 2, 1)).getMessage(), is("damaged"));
        }
        assertThat(listed[0], is(1));
    }

    private static DedupContainer find(DedupContainers containers, int id, int generation) throws IOException {
        return containers.find(DedupRecordLocation.read(DedupTestData.location(1, id, 0, generation), 0));
    }
}
