package com.seedcracker.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** SearchCheckpoint 的序列化、校验与原子写测试。 */
class SearchCheckpointTests {
    private static final List<StructureObservation> OBS = List.of(
            new StructureObservation(StructureKind.IGLOO, 12, 34),
            new StructureObservation(StructureKind.VILLAGE, 56, 78));

    @Test
    void saveLoadRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("nested").resolve("cp.json");
        List<SearchCheckpoint.Stripe> stripes = List.of(
                new SearchCheckpoint.Stripe(1024L, List.of(7L, 9L)),
                new SearchCheckpoint.Stripe(2048L, List.of()));
        String digest = SearchCheckpoint.liftingDigest(OBS, "1.21.4", 20, new long[]{1L, 2L});
        SearchCheckpoint.Snapshot snap = SearchCheckpoint.create(
                SearchCheckpoint.KIND_LIFTING, digest, 4096L, stripes);
        assertDoesNotThrow(() -> SearchCheckpoint.save(file, snap));
        assertTrue(Files.isRegularFile(file));
        assertTrue(Files.list(dir.resolve("nested")).noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));

        SearchCheckpoint.Snapshot loaded = SearchCheckpoint.load(
                file, SearchCheckpoint.KIND_LIFTING, digest).orElseThrow();
        assertEquals(SearchCheckpoint.ALGORITHM_VERSION, loaded.algorithmVersion());
        assertEquals(digest, loaded.problemDigest());
        assertEquals(2, loaded.stripes().size());
        assertEquals(2048L, loaded.stripes().get(1).cursor());
        assertEquals(List.of(7L, 9L), loaded.stripes().get(0).candidates());
    }

    @Test
    void loadRejectsMismatch(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("cp.json");
        SearchCheckpoint.Snapshot snap = SearchCheckpoint.create(
                SearchCheckpoint.KIND_LIFTING, "digest-a", 100L,
                List.of(new SearchCheckpoint.Stripe(5L, List.of())));
        SearchCheckpoint.save(file, snap);

        assertThrows(SearchCheckpoint.CheckpointMismatchException.class,
                () -> SearchCheckpoint.load(file, SearchCheckpoint.KIND_BEDROCK, "digest-a"));
        assertThrows(SearchCheckpoint.CheckpointMismatchException.class,
                () -> SearchCheckpoint.load(file, SearchCheckpoint.KIND_LIFTING, "digest-b"));
        assertTrue(SearchCheckpoint.load(dir.resolve("missing.json"),
                SearchCheckpoint.KIND_LIFTING, "digest-a").isEmpty());
    }

    @Test
    void digestIsStableAndOrderIndependent() {
        long[] lows = {3L, 1L, 2L};
        String first = SearchCheckpoint.liftingDigest(OBS, "1.21.4", 20, lows);
        assertEquals(first, SearchCheckpoint.liftingDigest(OBS, "1.21.4", 20, lows));
        assertNotEquals(first, SearchCheckpoint.liftingDigest(OBS, "1.21.5", 20, lows));
        assertNotEquals(first, SearchCheckpoint.liftingDigest(OBS, "1.21.4", 21, lows));
    }

    @Test
    void freshStripesAndDefaultFile() {
        List<SearchCheckpoint.Stripe> stripes = SearchCheckpoint.freshStripes(4, 123L);
        assertEquals(4, stripes.size());
        assertTrue(stripes.stream().allMatch(s -> s.cursor() == 123L && s.candidates().isEmpty()));
        Path file = SearchCheckpoint.defaultFile(SearchCheckpoint.KIND_LIFTING, "abcdef1234567890");
        assertEquals(Path.of("seedcracker-checkpoints", "lifting-abcdef123456.json"), file);
    }
}
