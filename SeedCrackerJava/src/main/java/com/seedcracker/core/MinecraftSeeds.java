package com.seedcracker.core;

public final class MinecraftSeeds {
    private MinecraftSeeds() {}

    /**
     * Java Edition converts a textual seed with Long.parseLong first. If that fails, it falls
     * back to String.hashCode(), exactly as the game does for text seeds such as server.properties
     * level-seed values.
     */
    public static long fromString(String text) {
        if (text == null) return 0L;
        String value = text.trim();
        if (value.isEmpty()) return 0L;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return javaStringHashCode(value);
        }
    }

    /** Exact java.lang.String.hashCode over UTF-16 code units. */
    public static int javaStringHashCode(String value) {
        int hash = 0;
        for (int i = 0; i < value.length(); i++) {
            hash = 31 * hash + value.charAt(i);
        }
        return hash;
    }
}
