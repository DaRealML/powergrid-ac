package org.patryk3211.powergrid.circuits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.patryk3211.powergrid.circuits.components.properties.FloatProperty;
import org.patryk3211.powergrid.circuits.components.properties.PropertyEntry;

import java.util.Locale;

/**
 * The circuit editor shows a FloatProperty as text and, when the field
 * loses focus, parses that text back (TextFieldPropertyWidget.acceptInput
 * -> PropertyEntry.setValue). Whatever toString produces must therefore
 * parse back to the same value, whatever the player's locale, or a click
 * in and out of the field changes the component.
 */
public class FloatPropertyTextTest {
    // Same ranges as InductorComponent.INDUCTANCE and CapacitorComponent.CAPACITANCE.
    private static final FloatProperty INDUCTANCE = new FloatProperty("test", "inductance", 0.1f, 1e-7f, 1.0f);
    private static final FloatProperty CAPACITANCE = new FloatProperty("test", "capacitance", 0.0001f, 1e-12f, 1.0f);
    // Same range as ResistorComponent.RESISTANCE, which reaches the k and M suffixes.
    private static final FloatProperty RESISTANCE = new FloatProperty("test", "resistance", 100f, 0.1f, 100_000_000f);

    private Locale saved;

    @BeforeEach
    void saveLocale() {
        saved = Locale.getDefault();
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(saved);
    }

    private static void assertRoundTrip(FloatProperty property, float value) {
        var text = property.toString(value);
        var back = Assertions.assertDoesNotThrow(() -> property.parse(text),
                "'" + text + "' (shown for " + value + ") does not parse back");
        Assertions.assertEquals(value, back, Math.abs(value) * 1e-6f,
                "'" + text + "' parses back to " + back + ", not " + value);
    }

    @Test
    public void typedValuesSurviveUnderDecimalCommaLocale() {
        // German formats decimals with a comma, which Float.parseFloat rejects.
        Locale.setDefault(Locale.GERMANY);
        assertRoundTrip(INDUCTANCE, 0.1f);
        assertRoundTrip(INDUCTANCE, 4.7e-3f);
        assertRoundTrip(CAPACITANCE, 4.7e-9f);
        assertRoundTrip(CAPACITANCE, 22e-12f);
        assertRoundTrip(RESISTANCE, 4700f);
    }

    @Test
    public void typedValuesAreNotRounded() {
        Locale.setDefault(Locale.ROOT);
        // Four and more significant digits, as a player tuning an LC
        // resonance would type them.
        assertRoundTrip(INDUCTANCE, 1.234e-3f);
        assertRoundTrip(INDUCTANCE, 2.2045e-5f);
        assertRoundTrip(CAPACITANCE, 1.0005e-6f);
        assertRoundTrip(CAPACITANCE, 3.3333e-10f);
        assertRoundTrip(RESISTANCE, 123.456f);
        assertRoundTrip(RESISTANCE, 12_345.6f);
        assertRoundTrip(RESISTANCE, 1.23456e6f);
    }

    @Test
    public void blurWithoutEditingKeepsTheValue() {
        // What acceptInput does when the player clicks in and out of the
        // field without typing: setValue(stringValue()).
        Locale.setDefault(Locale.GERMANY);
        var entry = PropertyEntry.makeFor(INDUCTANCE, null);
        entry.set(1.234e-3f);
        entry.setValue(entry.stringValue());
        Assertions.assertEquals(1.234e-3f, entry.get(), 1.234e-9f,
                "value changed after a blur; field showed '" + INDUCTANCE.toString(1.234e-3f) + "'");
    }

    @Test
    public void anyValueIsCloseAndDisplayIsStable() {
        Locale.setDefault(Locale.GERMANY);
        // Log sweep over the whole capacitance range, values with all
        // seven float digits in use.
        for(double e = -12; e <= 0; e += 0.0137) {
            float value = (float) Math.pow(10, e);
            var text = CAPACITANCE.toString(value);
            var back = Assertions.assertDoesNotThrow(() -> CAPACITANCE.parse(text), text);
            // Six significant digits are shown, so at most 5e-6 relative.
            Assertions.assertEquals(value, back, value * 5e-6f, text);
            // Once a value has been through the field, the text must not change again.
            Assertions.assertEquals(text, CAPACITANCE.toString(back), "display drifts for " + value);
        }
    }

    @Test
    public void noNoisyDigits() {
        Locale.setDefault(Locale.GERMANY);
        // 4.7e-3f * 1e3f is not exactly 4.7f; upstream switched to a fixed
        // format so the field would not show the float noise.
        Assertions.assertEquals("4.7m", INDUCTANCE.toString(4.7e-3f));
        Assertions.assertEquals("1.234m", INDUCTANCE.toString(1.234e-3f));
        Assertions.assertEquals("100u", CAPACITANCE.toString(1e-4f));
        Assertions.assertEquals("22p", CAPACITANCE.toString(22e-12f));
        Assertions.assertEquals("100", RESISTANCE.toString(100f));
        Assertions.assertEquals("4.7k", RESISTANCE.toString(4700f));
    }
}
