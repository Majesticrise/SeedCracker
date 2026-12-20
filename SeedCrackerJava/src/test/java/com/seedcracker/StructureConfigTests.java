// Declared in com.seedcracker.core (despite the src/test/java/com/seedcracker path) to exercise
// package-private StructureConfig.loadTableFromResource / parseTable / fallback directly.
package com.seedcracker.core;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StructureConfigTests {
    private record Expected(int spacing, int separation, int salt) {}

    private static final Map<StructureKind, Expected> EXPECTED = Map.ofEntries(
            Map.entry(StructureKind.IGLOO, new Expected(32, 8, 14357618)),
            Map.entry(StructureKind.DESERT_PYRAMID, new Expected(32, 8, 14357617)),
            Map.entry(StructureKind.JUNGLE_PYRAMID, new Expected(32, 8, 14357619)),
            Map.entry(StructureKind.SWAMP_HUT, new Expected(32, 8, 14357620)),
            Map.entry(StructureKind.SHIPWRECK, new Expected(24, 4, 165745295)),
            Map.entry(StructureKind.VILLAGE, new Expected(34, 8, 10387312)),
            Map.entry(StructureKind.RUINED_PORTAL, new Expected(40, 15, 34222645)),
            Map.entry(StructureKind.OCEAN_RUIN, new Expected(20, 8, 14357621)),
            Map.entry(StructureKind.TRAIL_RUINS, new Expected(34, 8, 83469867)),
            Map.entry(StructureKind.TRIAL_CHAMBERS, new Expected(34, 12, 94251327)),
            Map.entry(StructureKind.PILLAGER_OUTPOST, new Expected(32, 8, 165745296))
    );

    @Test
    void resourceTableMatchesMigratedConstants() {
        Map<String, StructureConfig> table = StructureConfig.loadTableFromResource();
        assertNotNull(table, "structure-params.json must be on the test classpath");
        assertEquals(EXPECTED.size(), table.size());
        for (Map.Entry<StructureKind, Expected> entry : EXPECTED.entrySet()) {
            StructureConfig cfg = table.get(entry.getKey().name());
            assertNotNull(cfg, entry.getKey().name());
            assertConfig(entry.getValue(), cfg, entry.getKey().name());
        }
    }

    @Test
    void allKindsAndModernVersionsMatchMigratedConstants() {
        for (String version : new String[]{"1.21.4", "1.21.10"}) {
            for (Map.Entry<StructureKind, Expected> entry : EXPECTED.entrySet()) {
                StructureKind kind = entry.getKey();
                assertConfig(entry.getValue(), StructureConfig.forStructure(kind, version), kind + "@" + version);
            }
        }
    }

    @Test
    void fallbackMatchesMigratedConstants() {
        for (Map.Entry<StructureKind, Expected> entry : EXPECTED.entrySet()) {
            assertConfig(entry.getValue(), StructureConfig.fallback(entry.getKey()), entry.getKey().name());
        }
    }

    @Test
    void parseTableAcceptsMinimalValidTable() {
        String json = "{\"1.18+\":{\"IGLOO\":{\"spacing\":32,\"separation\":8,\"salt\":14357618}}}";
        Map<String, StructureConfig> table = StructureConfig.parseTable(json);
        assertEquals(1, table.size());
        assertConfig(EXPECTED.get(StructureKind.IGLOO), table.get("IGLOO"), "IGLOO");
    }

    @Test
    void parseTableRejectsInvalidData() {
        assertThrows(CoreException.class, () -> StructureConfig.parseTable("[]"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable("{}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(
                "{\"1.18+\":[]}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(
                "{\"1.18+\":{\"NOT_A_KIND\":{\"spacing\":32,\"separation\":8,\"salt\":1}}}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(
                "{\"1.18+\":{\"IGLOO\":{\"spacing\":8,\"separation\":8,\"salt\":14357618},"
                        + "\"VILLAGE\":{\"spacing\":34,\"separation\":8,\"salt\":10387312}}}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(
                "{\"1.18+\":{\"IGLOO\":{\"spacing\":32,\"separation\":0,\"salt\":14357618}}}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(
                "{\"1.18+\":{\"IGLOO\":{\"spacing\":32,\"separation\":8,\"salt\":\"bad\"}}}"));
        assertThrows(CoreException.class, () -> StructureConfig.parseTable("{\"1.18+\":{"));
    }

    @Test
    void parseTableRejectsDuplicateKeys() {
        String json = "{\"1.18+\":{"
                + "\"IGLOO\":{\"spacing\":32,\"separation\":8,\"salt\":14357618},"
                + "\"IGLOO\":{\"spacing\":32,\"separation\":8,\"salt\":14357618}"
                + "}}";
        assertThrows(CoreException.class, () -> StructureConfig.parseTable(json));
    }

    @Test
    void nonModernVersionStillThrows() {
        assertThrows(CoreException.class, () -> StructureConfig.forStructure(StructureKind.IGLOO, "1.17.1"));
    }

    private static void assertConfig(Expected expected, StructureConfig cfg, String label) {
        assertNotNull(cfg, label);
        assertEquals(expected.spacing(), cfg.spacing, label + " spacing");
        assertEquals(expected.separation(), cfg.separation, label + " separation");
        assertEquals(expected.salt(), cfg.salt, label + " salt");
        assertEquals(expected.spacing() - expected.separation(), cfg.offset(), label + " offset");
    }
}
