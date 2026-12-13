package com.seedcracker.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CapturedWorld(
        @JsonProperty("mc_version") String mcVersion,
        @JsonProperty("seeds") List<CapturedSeedJson> seeds,
        @JsonProperty("bedrock_blocks") List<BedrockBlock> bedrockBlocks,
        @JsonProperty("structures") List<StructureInput> structures,
        @JsonProperty("pillar_seed") Integer pillarSeed
) {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static CapturedWorld fromJson(String json) throws Exception {
        return MAPPER.readValue(json, CapturedWorld.class);
    }

    public String toPrettyJson() throws Exception {
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(this);
    }

    public record CapturedSeedJson(
            @JsonProperty("value") String value,
            @JsonProperty("source") SeedSource source
    ) {
        /** Parse signed or unsigned decimal string into a raw long bit pattern. */
        public long valueAsLong() {
            String text = value == null ? "" : value.trim();
            if (text.isEmpty()) throw CoreException.invalidSeedValue(value);
            try {
                if (text.startsWith("-")) return Long.parseLong(text);
                return Long.parseUnsignedLong(text);
            } catch (NumberFormatException e) {
                throw CoreException.invalidSeedValue(value);
            }
        }
    }

    public record BedrockBlock(
            @JsonProperty("x") int x,
            @JsonProperty("y") int y,
            @JsonProperty("z") int z,
            @JsonProperty("block_type") String blockType
    ) {
        public boolean isBedrock() {
            if (blockType == null) return false;
            String value = blockType.trim();
            int colon = value.lastIndexOf(':');
            if (colon >= 0) value = value.substring(colon + 1);
            return "bedrock".equalsIgnoreCase(value);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StructureInput(
            @JsonProperty("kind") StructureKind kind,
            @JsonProperty("chunk_x") int chunkX,
            @JsonProperty("chunk_z") int chunkZ,
            @JsonProperty("origin") StructureObservation.Origin origin,
            @JsonProperty("piece_count") int pieceCount,
            @JsonProperty("bb_centroid_chunk_x") Integer bbCentroidChunkX,
            @JsonProperty("bb_centroid_chunk_z") Integer bbCentroidChunkZ
    ) {
        public StructureInput(StructureKind kind, int chunkX, int chunkZ) {
            this(kind, chunkX, chunkZ, StructureObservation.Origin.UNKNOWN, 0, null, null);
        }
    }

    public static CapturedWorld empty(String version) {
        return new CapturedWorld(version, List.of(), List.of(), List.of(), null);
    }
}
