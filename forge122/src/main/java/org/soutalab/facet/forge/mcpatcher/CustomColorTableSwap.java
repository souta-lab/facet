package org.soutalab.facet.forge.mcpatcher;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.minecraft.block.material.MapColor;
import net.minecraft.item.EnumDyeColor;
import org.soutalab.facet.core.mcpatcher.CustomColors;

/**
 * Reload-time {@code map.*}/{@code dye.*} table swap (#2730, Souta's
 * option-1 ruling): pack colours are written into the vanilla
 * {@link MapColor} / {@link EnumDyeColor} tables on pack install so
 * every consumer (map items, banners, sheep, collars, shulker boxes,
 * beds, tinting, modded readers) honours them at once, and the
 * captured vanilla values are restored exactly on pack removal,
 * reload, or a failed application.
 *
 * <p>The ruling's conditions are the contract here: vanilla values
 * are captured once, before the first swap, and never re-captured,
 * so a leaked pack colour can never become the captured original;
 * application validates every entry before any table entry is
 * written, and a failed application restores the vanilla values
 * instead of leaving a half-swapped table; an entry that cannot be
 * written is named in the returned failures, never skipped silently.
 * Reload-time only: nothing here runs on a render path.</p>
 */
final class CustomColorTableSwap {

    private static Field mapColorValue;
    private static Field dyeColorValue;
    private static Field dyeComponents;
    private static boolean fieldsResolved;

    private static int[] capturedMap;
    private static int[] capturedDye;
    private static float[][] capturedDyeComponents;

    private CustomColorTableSwap() {}

    /** Applies one pack's map/dye colours; empty list means every entry landed. */
    static synchronized List<String> apply(CustomColors colors) {
        return apply(colors == null ? Map.of() : colors.mapColors(),
                colors == null ? Map.of() : colors.dyeColors());
    }

    static synchronized List<String> apply(Map<Integer, Integer> mapColors,
                                           Map<Integer, Integer> dyeColors) {
        List<String> failures = validate(mapColors, dyeColors);
        if (!failures.isEmpty()) {
            // Transactional: a failed reload restores vanilla exactly
            // rather than keeping the previous pack's colours.
            failures.addAll(restoreLocked());
            return failures;
        }
        captureOnce();
        failures.addAll(restoreLocked());
        if (!failures.isEmpty()) {
            return failures;
        }
        for (Map.Entry<Integer, Integer> e : mapColors.entrySet()) {
            try {
                mapColorValue.setInt(MapColor.COLORS[e.getKey()], e.getValue());
            } catch (ReflectiveOperationException | RuntimeException ex) {
                failures.add("map index " + e.getKey() + " (" + ex + ")");
            }
        }
        for (Map.Entry<Integer, Integer> e : dyeColors.entrySet()) {
            try {
                writeDye(EnumDyeColor.values()[e.getKey()], e.getValue());
            } catch (ReflectiveOperationException | RuntimeException ex) {
                failures.add("dye metadata " + e.getKey() + " (" + ex + ")");
            }
        }
        if (!failures.isEmpty()) {
            failures.addAll(restoreLocked());
        }
        return failures;
    }

    /** Restores the captured vanilla values; a no-op before the first swap. */
    static synchronized List<String> restore() {
        return restoreLocked();
    }

    private static List<String> validate(Map<Integer, Integer> mapColors,
                                         Map<Integer, Integer> dyeColors) {
        List<String> failures = new ArrayList<>();
        if (mapColors == null) {
            failures.add("map colours table is null");
        }
        if (dyeColors == null) {
            failures.add("dye colours table is null");
        }
        if (!failures.isEmpty()) {
            return failures;
        }
        if (!resolveFields()) {
            for (Integer index : mapColors.keySet()) {
                failures.add("map index " + index + " (colorValue field unavailable)");
            }
            for (Integer index : dyeColors.keySet()) {
                failures.add("dye metadata " + index + " (colorValue field unavailable)");
            }
            return failures;
        }
        for (Map.Entry<Integer, Integer> e : mapColors.entrySet()) {
            Integer index = e.getKey();
            if (index == null || e.getValue() == null
                    || index < 0 || index >= MapColor.COLORS.length
                    || MapColor.COLORS[index] == null
                    || MapColor.COLORS[index].colorIndex != index) {
                failures.add("map index " + index + " (no such MapColor entry)");
            }
        }
        EnumDyeColor[] dyes = EnumDyeColor.values();
        for (Map.Entry<Integer, Integer> e : dyeColors.entrySet()) {
            Integer index = e.getKey();
            if (index == null || e.getValue() == null
                    || index < 0 || index >= dyes.length
                    || dyes[index].getMetadata() != index) {
                failures.add("dye metadata " + index + " (no such EnumDyeColor entry)");
            }
        }
        return failures;
    }

    private static boolean resolveFields() {
        if (fieldsResolved) {
            return mapColorValue != null;
        }
        fieldsResolved = true;
        // Reflection names are string literals, so the remapper never
        // rewrites them: the shipped runtime is SRG-named and the MCP
        // names alone match nothing there (the #2730 live leg refused
        // every entry as "colorValue field unavailable"). Resolve the
        // shipped SRG name first, with the MCP name as the dev/test
        // fallback, the same dual form the mixin hooks carry. SRG
        // names are mcp_stable 39's: MapColor.colorValue,
        // EnumDyeColor.colorValue, EnumDyeColor.colorComponentValues.
        mapColorValue = findField(MapColor.class, "field_76291_p", "colorValue");
        dyeColorValue = findField(EnumDyeColor.class, "field_193351_w", "colorValue");
        dyeComponents = findField(EnumDyeColor.class, "field_193352_x",
                "colorComponentValues");
        if (mapColorValue == null || dyeColorValue == null || dyeComponents == null) {
            mapColorValue = null;
            dyeColorValue = null;
            dyeComponents = null;
            return false;
        }
        return true;
    }

    /** The field under its shipped SRG name, else its MCP name, else null. */
    static Field findField(Class<?> type, String srgName, String mcpName) {
        for (String name : new String[] {srgName, mcpName}) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // Try the other naming form.
            }
        }
        return null;
    }

    private static void captureOnce() {
        if (capturedMap != null) {
            return;
        }
        capturedMap = new int[MapColor.COLORS.length];
        for (int i = 0; i < capturedMap.length; i++) {
            MapColor entry = MapColor.COLORS[i];
            capturedMap[i] = entry == null ? 0 : entry.colorValue;
        }
        EnumDyeColor[] dyes = EnumDyeColor.values();
        capturedDye = new int[dyes.length];
        capturedDyeComponents = new float[dyes.length][];
        for (int i = 0; i < dyes.length; i++) {
            capturedDye[i] = dyes[i].getColorValue();
            float[] components = dyes[i].getColorComponentValues();
            capturedDyeComponents[i] = components == null ? null : components.clone();
        }
    }

    private static List<String> restoreLocked() {
        List<String> failures = new ArrayList<>();
        if (capturedMap == null) {
            return failures;
        }
        if (!resolveFields()) {
            failures.add("vanilla map/dye restore (colorValue field unavailable)");
            return failures;
        }
        for (int i = 0; i < capturedMap.length; i++) {
            if (MapColor.COLORS[i] == null) {
                continue;
            }
            try {
                mapColorValue.setInt(MapColor.COLORS[i], capturedMap[i]);
            } catch (ReflectiveOperationException | RuntimeException e) {
                failures.add("map index " + i + " restore (" + e + ")");
            }
        }
        EnumDyeColor[] dyes = EnumDyeColor.values();
        for (int i = 0; i < capturedDye.length && i < dyes.length; i++) {
            try {
                dyeColorValue.setInt(dyes[i], capturedDye[i]);
                float[] captured = capturedDyeComponents[i];
                float[] live = (float[]) dyeComponents.get(dyes[i]);
                if (captured != null && live != null) {
                    System.arraycopy(captured, 0, live, 0,
                            Math.min(captured.length, live.length));
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                failures.add("dye metadata " + i + " restore (" + e + ")");
            }
        }
        return failures;
    }

    private static void writeDye(EnumDyeColor dye, int colour)
            throws ReflectiveOperationException {
        dyeColorValue.setInt(dye, colour);
        float[] live = (float[]) dyeComponents.get(dye);
        if (live != null && live.length >= 3) {
            live[0] = ((colour >> 16) & 0xFF) / 255.0F;
            live[1] = ((colour >> 8) & 0xFF) / 255.0F;
            live[2] = (colour & 0xFF) / 255.0F;
        }
    }
}
