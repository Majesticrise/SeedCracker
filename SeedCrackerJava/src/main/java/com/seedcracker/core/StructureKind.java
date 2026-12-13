package com.seedcracker.core;

public enum StructureKind {
    IGLOO,
    DESERT_PYRAMID,
    JUNGLE_PYRAMID,
    SWAMP_HUT,
    SHIPWRECK,
    VILLAGE,
    RUINED_PORTAL,
    OCEAN_RUIN,
    TRAIL_RUINS,
    TRIAL_CHAMBERS,
    PILLAGER_OUTPOST;

    public String displayName() {
        return switch (this) {
            case IGLOO -> "冰屋";
            case DESERT_PYRAMID -> "沙漠神殿";
            case JUNGLE_PYRAMID -> "丛林神庙";
            case SWAMP_HUT -> "沼泽小屋";
            case SHIPWRECK -> "沉船";
            case VILLAGE -> "村庄";
            case RUINED_PORTAL -> "废弃传送门";
            case OCEAN_RUIN -> "海洋遗迹";
            case TRAIL_RUINS -> "古道遗迹";
            case TRIAL_CHAMBERS -> "试炼大厅";
            case PILLAGER_OUTPOST -> "掠夺者前哨站";
        };
    }
}
