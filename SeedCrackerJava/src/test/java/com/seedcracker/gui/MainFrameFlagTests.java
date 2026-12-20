package com.seedcracker.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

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

    private static JTable resultTableWith(String structureCell) {
        DefaultTableModel model = new DefaultTableModel(new Object[]{"世界种子", "结构种子"}, 0);
        model.addRow(new Object[]{"765906787396911863", structureCell});
        return new JTable(model);
    }

    @Test
    void correctionSeedPrefersSelectedRow() {
        JTable table = resultTableWith("42");
        table.setRowSelectionInterval(0, 0);
        assertEquals(OptionalLong.of(42L), MainFrame.correctionStructureSeed(table, 999L));
    }

    @Test
    void correctionSeedFallsBackToWorldSeed() {
        JTable table = resultTableWith("—"); // 无结构种子列
        table.setRowSelectionInterval(0, 0);
        assertEquals(OptionalLong.of(999L & ((1L << 48) - 1)),
                MainFrame.correctionStructureSeed(table, 999L));
        assertEquals(OptionalLong.empty(), MainFrame.correctionStructureSeed(null, null));
    }

    @Test
    void correctionSeedParsesSignedValue() {
        JTable table = resultTableWith("-12345");
        table.setRowSelectionInterval(0, 0);
        assertEquals(OptionalLong.of(-12345L), MainFrame.correctionStructureSeed(table, 999L));
    }
}
