package org.jnode.fs.ntfs.dedup;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

/**
 * Tests {@link DedupCache}.
 */
public class DedupCacheTest {

    @Test
    public void testDropsWhatWasUsedLeastRecently() {
        DedupCache<String, String> cache = new DedupCache<>(100 + 2 * DedupCache.ENTRY_OVERHEAD);
        cache.put("a", "A", 40);
        cache.put("b", "B", 40);
        cache.get("a");
        cache.put("c", "C", 40);

        assertThat(cache.get("a"), is("A"));
        assertThat(cache.get("b"), is(nullValue()));
        assertThat(cache.get("c"), is("C"));
    }

    @Test
    public void testKeepsOneValueThatIsTooLarge() {
        DedupCache<String, String> cache = new DedupCache<>(100 + 2 * DedupCache.ENTRY_OVERHEAD);
        cache.put("a", "A", 40);
        cache.put("b", "B", 4000);

        assertThat(cache.get("a"), is(nullValue()));
        assertThat(cache.get("b"), is("B"));
    }

    @Test
    public void testAReplacedValueIsCountedOnce() {
        DedupCache<String, String> cache = new DedupCache<>(100 + 2 * DedupCache.ENTRY_OVERHEAD);
        for (int i = 0; i < 10; i++) {
            cache.put("a", "A", 40);
        }
        cache.put("b", "B", 40);

        assertThat(cache.get("a"), is("A"));
        assertThat(cache.get("b"), is("B"));
    }

    @Test
    public void testManySmallValuesDoNotTakeMoreThanTheLimit() {
        DedupCache<Integer, String> cache = new DedupCache<>(1 << 20);
        for (int i = 0; i < 100_000; i++) {
            cache.put(i, "A", 1);
        }

        int kept = 0;
        for (int i = 0; i < 100_000; i++) {
            kept += cache.get(i) == null ? 0 : 1;
        }
        assertThat(kept, is((1 << 20) / (DedupCache.ENTRY_OVERHEAD + 1)));
    }
}
