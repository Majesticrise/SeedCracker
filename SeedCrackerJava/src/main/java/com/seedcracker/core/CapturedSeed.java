package com.seedcracker.core;

public record CapturedSeed(long value, SeedSource source) {
    public SeedKind kind() {
        return SeedClassifier.classify(value, source);
    }

    public String signedString() {
        return Long.toString(value);
    }

    public String unsignedString() {
        return Long.toUnsignedString(value);
    }
}
