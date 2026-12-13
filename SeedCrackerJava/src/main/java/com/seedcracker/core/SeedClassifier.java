package com.seedcracker.core;

public final class SeedClassifier {
    private SeedClassifier() {}

    /** Classification is source-based only; the numeric value is never inspected. */
    public static SeedKind classify(long ignoredValue, SeedSource source) {
        if (source == null) return SeedKind.UNKNOWN;
        return switch (source) {
            case LOGIN_PACKET, RESPAWN_PACKET -> SeedKind.HASHED_SEED;
            case WORLD_FOLDER -> SeedKind.RAW_WORLD_SEED;
            case BEDROCK_CRACKER, STRUCTURE_CRACKER -> SeedKind.STRUCTURE_SEED_48;
            case USER_INPUT, UNKNOWN -> SeedKind.UNKNOWN;
        };
    }
}
