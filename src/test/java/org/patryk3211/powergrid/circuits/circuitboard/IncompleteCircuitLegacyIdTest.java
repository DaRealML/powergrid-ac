package org.patryk3211.powergrid.circuits.circuitboard;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * An incomplete circuit saved before upstream renamed the electron tube component to the triode
 * keeps "powergrid:electron_tube" as a key of its Assembly "Missing" compound. Nothing registers
 * that id any more, so the keys must be renamed before the item reads them.
 */
public class IncompleteCircuitLegacyIdTest {
    private static CompoundTag assembly(CompoundTag missing) {
        var tag = new CompoundTag();
        tag.put("Missing", missing);
        tag.putInt("Inserted", 1);
        tag.putInt("Total", 5);
        return tag;
    }

    @Test
    public void electronTubeKeyBecomesTriode() {
        var missing = new CompoundTag();
        missing.putInt("powergrid:electron_tube", 2);
        missing.putInt("powergrid:resistor", 2);
        var tag = assembly(missing);

        IncompleteCircuitItem.remapLegacyIds(tag);

        var result = tag.getCompound("Missing");
        Assertions.assertFalse(result.contains("powergrid:electron_tube"));
        Assertions.assertEquals(2, result.getInt("powergrid:triode"));
        Assertions.assertEquals(2, result.getInt("powergrid:resistor"));
        Assertions.assertEquals(2, result.size());
        Assertions.assertEquals(1, tag.getInt("Inserted"));
        Assertions.assertEquals(5, tag.getInt("Total"));
    }

    @Test
    public void countsMergeWhenBothKeysArePresent() {
        var missing = new CompoundTag();
        missing.putInt("powergrid:electron_tube", 2);
        missing.putInt("powergrid:triode", 3);
        var tag = assembly(missing);

        IncompleteCircuitItem.remapLegacyIds(tag);

        var result = tag.getCompound("Missing");
        Assertions.assertFalse(result.contains("powergrid:electron_tube"));
        Assertions.assertEquals(5, result.getInt("powergrid:triode"));
        Assertions.assertEquals(1, result.size());
    }

    @Test
    public void currentIdsAreLeftAlone() {
        var missing = new CompoundTag();
        missing.putInt("powergrid:triode", 1);
        missing.putInt("powergrid:pentode", 4);
        var tag = assembly(missing);
        var before = tag.copy();

        IncompleteCircuitItem.remapLegacyIds(tag);

        Assertions.assertEquals(before, tag);
    }
}
