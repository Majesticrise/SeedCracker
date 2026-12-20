package com.seedcracker.core;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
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
    private static final String TABLE_RESOURCE = "/structure-params.json";
    private static final String TABLE_RULESET = "1.18+";
    private static final ObjectMapper TABLE_MAPPER = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static volatile TableHolder tableHolder;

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

    /** Odd part of a positive offset (offset / 2^v2(offset)); 0 for non-positive input. */
    public static int oddPart(int offset) {
        if (offset <= 0) return 0;
        return offset >>> Integer.numberOfTrailingZeros(offset);
    }

    public static StructureConfig forStructure(StructureKind kind, String mcVersion) {
        if (!isModernRuleset(mcVersion)) throw CoreException.unknownVersion(mcVersion);
        TableHolder holder = tableHolder;
        if (holder == null) {
            synchronized (StructureConfig.class) {
                holder = tableHolder;
                if (holder == null) {
                    holder = new TableHolder(loadTableFromResource());
                    tableHolder = holder;
                }
            }
        }
        StructureConfig cfg = holder.table == null ? null : holder.table.get(kind.name());
        return cfg != null ? cfg : fallback(kind);
    }

    /** Load the baked-in 1.18+ table; a missing resource is reported as null so callers can fall back. */
    static Map<String, StructureConfig> loadTableFromResource() {
        try (InputStream in = StructureConfig.class.getResourceAsStream(TABLE_RESOURCE)) {
            if (in == null) return null;
            return parseTable(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new CoreException("结构参数资源读取失败：" + TABLE_RESOURCE, e);
        }
    }

    /** Parse and validate the table text; malformed or invalid data is a hard error. */
    static Map<String, StructureConfig> parseTable(String json) {
        JsonNode root;
        try (JsonParser parser = TABLE_MAPPER.getFactory().createParser(json)) {
            root = TABLE_MAPPER.readTree(parser);
        } catch (IOException e) {
            throw new CoreException("结构参数表 JSON 解析失败", e);
        }
        if (root == null || !root.isObject()) {
            throw new CoreException("结构参数表根节点必须是对象：" + TABLE_RESOURCE);
        }
        JsonNode rules = root.get(TABLE_RULESET);
        if (!(rules instanceof ObjectNode)) {
            throw new CoreException("结构参数表缺少 " + TABLE_RULESET + " 规则集对象：" + TABLE_RESOURCE);
        }
        Map<String, StructureConfig> table = new HashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = rules.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = field.getKey();
            try {
                StructureKind.valueOf(name);
            } catch (IllegalArgumentException e) {
                throw new CoreException("结构参数表包含未知结构：" + name, e);
            }
            if (table.containsKey(name)) {
                throw new CoreException("结构参数表包含重复结构：" + name);
            }
            JsonNode value = field.getValue();
            if (!(value instanceof ObjectNode entry)) {
                throw new CoreException("结构参数条目必须是对象：" + name);
            }
            int spacing = intField(entry, "spacing", name);
            int separation = intField(entry, "separation", name);
            int salt = intField(entry, "salt", name);
            if (separation <= 0 || spacing <= separation || spacing - separation <= 0) {
                throw new CoreException("结构参数必须满足 spacing > separation > 0：" + name);
            }
            table.put(name, new StructureConfig(spacing, separation, salt));
        }
        return Map.copyOf(table);
    }

    private static int intField(JsonNode entry, String field, String kindName) {
        JsonNode value = entry.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new CoreException("结构参数 " + field + " 必须是整数：" + kindName);
        }
        return value.intValue();
    }

    /** Original switch kept as the fallback when the table resource is absent or has no entry. */
    static StructureConfig fallback(StructureKind kind) {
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

    private record TableHolder(Map<String, StructureConfig> table) {}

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
