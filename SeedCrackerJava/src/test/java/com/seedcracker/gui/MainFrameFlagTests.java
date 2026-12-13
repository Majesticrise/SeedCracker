package com.seedcracker.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainFrameFlagTests {
    @Test
    void worldSeedIsUsedWhenDebugOptionOff() {
        assertTrue(MainFrame.useWorldFolderSeedForValidation(123L, false));
    }

    @Test
    void worldSeedIsIgnoredWhenDebugOptionOn() {
        assertFalse(MainFrame.useWorldFolderSeedForValidation(123L, true));
    }

    @Test
    void nullSeedNeverEntersValidation() {
        assertFalse(MainFrame.useWorldFolderSeedForValidation(null, false));
        assertFalse(MainFrame.useWorldFolderSeedForValidation(null, true));
    }
}
