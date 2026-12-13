package com.seedcracker.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 代理 2.7.8 structures.json 的最小解析入口。
 *
 * <p>JSON 路径以 origin_trust 生效值为准；status != complete 时全部降级为估算，
 * 避免“有 NBT 没最终报告”时把坐标当 center 用。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record StructureReport(
        @JsonProperty("version") String version,
        @JsonProperty("status") String status,
        @JsonProperty("note") String note,
        @JsonProperty("dimensions") Map<String, List<ReportInstance>> dimensions,
        @JsonProperty("unclassified") List<ReportInstance> unclassified,
        @JsonProperty("type_trust") Map<String, String> typeTrust,
        @JsonProperty("variant_trust") Map<String, String> variantTrust,
        @JsonProperty("contract") Map<String, Object> contract
) {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static StructureReport fromJson(String json) throws Exception {
        return MAPPER.readValue(json, StructureReport.class);
    }

    /** 把报告里的实例转成 lifting 观测：center 默认可用，estimate 默认排除。 */
    public List<StructureObservation> toObservations() {
        List<StructureObservation> out = new ArrayList<>();
        boolean trustedReport = "complete".equals(status);
        if (dimensions != null) {
            for (List<ReportInstance> instances : dimensions.values()) {
                if (instances == null) continue;
                for (ReportInstance instance : instances) collect(instance, out, trustedReport);
            }
        }
        if (unclassified != null) {
            for (ReportInstance instance : unclassified) collect(instance, out, trustedReport);
        }
        return out;
    }

    private static void collect(ReportInstance instance, List<StructureObservation> out, boolean trustedReport) {
        if (instance == null) return;
        String id = instance.variant() != null ? instance.variant() : instance.type();
        String shortId = StructureIds.shortId(id);
        StructureKind kind = StructureIds.kindOf(shortId);
        OriginChunk origin = instance.originChunk();
        if (kind == null || origin == null) return;
        boolean center = trustedReport && instance.isCenter();
        out.add(new StructureObservation(kind, origin.x, origin.z,
                center ? StructureObservation.Origin.PROXY_CENTER : StructureObservation.Origin.PROXY_ESTIMATE,
                1, null, null, true));
    }

    public String status() {
        return status == null ? "" : status;
    }

    public Map<String, String> typeTrust() {
        return typeTrust == null ? Map.of() : typeTrust;
    }

    public Map<String, String> variantTrust() {
        return variantTrust == null ? Map.of() : variantTrust;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReportInstance(
            @JsonProperty("type") String type,
            @JsonProperty("name") String name,
            @JsonProperty("variant") String variant,
            @JsonProperty("confidence") String confidence,
            @JsonProperty("chunks") Integer chunks,
            @JsonProperty("bounds") List<List<Integer>> bounds,
            @JsonProperty("origin_chunk") List<Integer> originChunkRaw,
            @JsonProperty("origin_is_estimate") Boolean originIsEstimate,
            @JsonProperty("origin_accuracy") String originAccuracy,
            @JsonProperty("origin_source") String originSource,
            @JsonProperty("origin_trust") String originTrust,
            @JsonProperty("origin_candidates") Map<String, List<Integer>> originCandidates,
            @JsonProperty("wrote_nbt") Boolean wroteNbt,
            @JsonProperty("anchor_counts") Map<String, Integer> anchorCounts,
            @JsonProperty("evidence") Map<String, Object> evidence
    ) {
        public OriginChunk originChunk() {
            if (originChunkRaw == null || originChunkRaw.size() < 2) return null;
            return new OriginChunk(originChunkRaw.get(0), originChunkRaw.get(1));
        }

        /** 2.7.8 终稿：origin_trust 是生效值；旧报告缺失时回退旧字段推导。 */
        public boolean isCenter() {
            if (originTrust != null) return "center".equals(originTrust);
            String shortId = StructureIds.shortId(variant != null ? variant : type);
            boolean center = "center".equals(originAccuracy)
                    && !Boolean.TRUE.equals(originIsEstimate)
                    && !(shortId.startsWith("village_") && "anchor_centroid".equals(originSource));
            return center;
        }
    }

    public record OriginChunk(int x, int z) {}
}
