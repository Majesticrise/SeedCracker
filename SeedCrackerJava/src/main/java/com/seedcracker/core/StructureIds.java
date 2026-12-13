package com.seedcracker.core;

/** 结构 ID → StructureKind 的共享映射，供 MCA 扫描与代理 JSON 报告消费。 */
public final class StructureIds {
    public static final java.util.Set<String> CENTER_ELIGIBLE_IDS = java.util.Set.of(
            "village_plains", "village_desert", "village_savanna", "village_snowy", "village_taiga",
            "ruined_portal", "ruined_portal_desert", "ruined_portal_jungle", "ruined_portal_mountain",
            "ruined_portal_ocean", "ruined_portal_swamp"
    );

    public static final java.util.Set<String> SUPPORTED_IDS = java.util.Set.of(
            "igloo", "desert_pyramid", "jungle_pyramid", "jungle_temple", "swamp_hut", "shipwreck",
            "shipwreck_beached", "village_plains", "village_desert", "village_savanna",
            "village_snowy", "village_taiga", "ruined_portal", "ruined_portal_desert",
            "ruined_portal_jungle", "ruined_portal_mountain", "ruined_portal_ocean", "ruined_portal_swamp",
            "ocean_ruin_cold", "ocean_ruin_warm", "trail_ruins", "trial_chambers"
    );

    private StructureIds() {}

    public static String shortId(String id) {
        if (id == null) return "";
        int colon = id.lastIndexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    public static StructureKind kindOf(String id) {
        String shortValue = id != null && id.indexOf(':') >= 0 ? shortId(id) : id;
        if (shortValue == null) return null;
        return switch (shortValue) {
            case "igloo" -> StructureKind.IGLOO;
            case "desert_pyramid" -> StructureKind.DESERT_PYRAMID;
            case "jungle_pyramid", "jungle_temple" -> StructureKind.JUNGLE_PYRAMID;
            case "swamp_hut" -> StructureKind.SWAMP_HUT;
            case "shipwreck", "shipwreck_beached" -> StructureKind.SHIPWRECK;
            case "village_plains", "village_desert", "village_savanna", "village_snowy", "village_taiga" -> StructureKind.VILLAGE;
            case "ruined_portal", "ruined_portal_desert", "ruined_portal_jungle", "ruined_portal_mountain",
                    "ruined_portal_ocean", "ruined_portal_swamp" -> StructureKind.RUINED_PORTAL;
            case "ocean_ruin_cold", "ocean_ruin_warm" -> StructureKind.OCEAN_RUIN;
            case "trail_ruins" -> StructureKind.TRAIL_RUINS;
            case "trial_chambers" -> StructureKind.TRIAL_CHAMBERS;
            default -> null;
        };
    }
}
