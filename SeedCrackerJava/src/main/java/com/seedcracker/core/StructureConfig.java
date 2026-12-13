package com.seedcracker.core;

import java.util.Set;

public final class StructureConfig {
    /** 已验证过的现代版本；未列出但 >= 1.18 的补丁版本按同一规则集处理并给出提示。 */
    private static final Set<String> VERIFIED_MODERN_VERSIONS = Set.of(
            "1.18", "1.18.1", "1.18.2",
            "1.19", "1.19.1", "1.19.2", "1.19.3", "1.19.4",
            "1.20", "1.20.1", "1.20.2", "1.20.4", "1.20.6",
            "1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.21.5",
            "1.21.6", "1.21.7", "1.21.8", "1.21.9", "1.21.10", "1.21.11"
    );

    private static final int MODERN_FIRST_MINOR = 18;

    public final int spacing;
    public final int separation;
    public final int salt;

    public StructureConfig(int spacing, int separation, int salt) {
        this.spacing = spacing;
        this.separation = separation;
        this.salt = salt;
    }

    public int offset() { return spacing - separation; }

    /**
     * Low-stage lifting factor bits. This shortcut is valid only for non-power-of-two offsets
     * with a trailing factor 2^k: Java's nextInt(bound) then uses bits % bound, whose low k bits
     * depend only on the low seed bits. Power-of-two bounds use the high-bit branch instead and
     * must stay neutral in the low stage.
     */
    public static int lowStageFactorBits(int offset) {
        if (offset <= 0 || (offset & (offset - 1)) == 0) return 0;
        return Integer.numberOfTrailingZeros(offset);
    }

    public static StructureConfig forStructure(StructureKind kind, String mcVersion) {
        if (!isModernRuleset(mcVersion)) throw CoreException.unknownVersion(mcVersion);
        return switch (kind) {
            case IGLOO -> new StructureConfig(32, 8, 14357618);
            case DESERT_PYRAMID -> new StructureConfig(32, 8, 14357617);
            case JUNGLE_PYRAMID -> new StructureConfig(32, 8, 14357619);
            case SWAMP_HUT -> new StructureConfig(32, 8, 14357620);
            case SHIPWRECK -> new StructureConfig(24, 4, 165745295);
            case VILLAGE -> new StructureConfig(34, 8, 10387312);
            case RUINED_PORTAL -> new StructureConfig(40, 15, 34222645);
            case OCEAN_RUIN -> new StructureConfig(20, 8, 14357621);
            case TRAIL_RUINS -> new StructureConfig(34, 8, 83469867);
            case TRIAL_CHAMBERS -> new StructureConfig(34, 12, 94251327);
            case PILLAGER_OUTPOST -> new StructureConfig(32, 8, 165745296);
        };
    }

    /**
     * 现代结构规则集判定：版本号形如 1.&lt;minor&gt;[.&lt;patch&gt;]，minor &gt;= 18。
     * 不再依赖硬编码白名单，新增补丁版本无需改代码。
     */
    public static boolean isModernRuleset(String mcVersion) {
        int minor = minorVersion(mcVersion);
        return minor >= MODERN_FIRST_MINOR;
    }

    /** 未在已验证列表里的现代版本会返回提示文本，供 GUI 显示；其余情况返回空串。 */
    public static String rulesetNote(String mcVersion) {
        String version = mcVersion == null ? "" : mcVersion.trim();
        if (version.isEmpty() || !isModernRuleset(version)) return "";
        if (VERIFIED_MODERN_VERSIONS.contains(version)) return "";
        return "版本 " + version + " 未在已验证列表中，已按 1.18+ 结构规则集处理";
    }

    private static int minorVersion(String mcVersion) {
        String version = mcVersion == null ? "" : mcVersion.trim();
        if (version.isEmpty()) return -1;
        String[] parts = version.split("\\.");
        if (parts.length < 2 || !"1".equals(parts[0])) return -1;
        try {
            String minorText = parts[1];
            for (int i = 0; i < minorText.length(); i++) {
                if (!Character.isDigit(minorText.charAt(i))) {
                    minorText = minorText.substring(0, i);
                    break;
                }
            }
            if (minorText.isEmpty()) return -1;
            return Integer.parseInt(minorText);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
