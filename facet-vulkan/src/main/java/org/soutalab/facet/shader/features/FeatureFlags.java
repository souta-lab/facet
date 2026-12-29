/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3 (no GLSM / Minecraft I18n dependency).
 */
package org.soutalab.facet.shader.features;

import java.util.List;
import java.util.function.Predicate;

public enum FeatureFlags {
    // Not engine-supported (Complementary audit INT-06): publishing this flag
    // sends every pack down its hardware-sampler branch. The spellings
    // themselves (shadowtex0HW / shadowtex1HW) do resolve - the binding-name
    // seats map them onto the shadow depth targets (ledger R-208), so a pack
    // that uses them anyway no longer loses its shadows to the 1x1 fallback.
    // Publication is still a separate step: re-enable only with a leg that
    // verifies the packs' HW branch end to end, since the original defect
    // was advertising ahead of the supply.
    SEPARATE_HARDWARE_SAMPLERS(false, caps -> true),
    PER_BUFFER_BLENDING(true, PackCompilerCapabilities::supportsBufferBlending),
    COMPUTE_SHADERS(true, PackCompilerCapabilities::supportsCompute),
    ENTITY_TRANSLUCENT(true, caps -> true),
    // Engine-supported: at_midBlock is supplied to terrain programs from the
    // mid-block column (per-corner block-centre offsets + block light emission,
    // hunt bundle L-I / C4-04). vaEmission belongs to the entity path, not this
    // flag's terrain contract.
    BLOCK_EMISSION_ATTRIBUTE(true, caps -> true),
    CUSTOM_IMAGES(true, PackCompilerCapabilities::supportsImageLoadStore),
    SSBO(true, PackCompilerCapabilities::supportsSSBO),
    HIGHER_SHADOWCOLOR(true, caps -> true),
    // Not engine-supported (INT-06): tessellation sources are held by
    // ProgramSource but no compile path consumes them, whatever the hardware
    // reports. Re-enable only with the tessellation pipeline.
    TESSELLATION_SHADERS(false, PackCompilerCapabilities::supportsTesselation),
    // Engine-supported: the reversed-culling execution form is the unified
    // shadow culling pass's safe-zone OR bypass (TerrainCullStage.shadowSectionVisible) -
    // sections within the pack's voxelDistance of the player bypass both
    // frustum tests and are never culled, the unified culling is retained
    // outside it - wired with the shadow.culling consumption
    // (PACK-TOGGLES-WIRE-FIX-2026-12-01). The INT-06 hold this
    // flag sat under named exactly this missing form.
    REVERSED_CULLING(true, caps -> true),
    CAN_DISABLE_WEATHER(true, caps -> true),
    UNKNOWN(false, caps -> false);

    private final boolean engineSupported;
    private final Predicate<PackCompilerCapabilities> hardwareRequirement;

    FeatureFlags(boolean engineSupported, Predicate<PackCompilerCapabilities> hardwareRequirement) {
        this.engineSupported = engineSupported;
        this.hardwareRequirement = hardwareRequirement;
    }

    public static String getInvalidStatus(List<FeatureFlags> invalidFeatureFlags) {
        return getInvalidStatus(invalidFeatureFlags, PackCompilerCapabilities.active());
    }

    /**
     * This flag's own support status under {@code caps}, or {@code null} when usable.
     * Engine support takes precedence: a flag the engine cannot supply on any device
     * (tessellation today) reports as engine-unsupported even when the device also
     * lacks the hardware bit, so a refusal never implies a different device would
     * run the pack. A hardware-split flag the engine does supply reports as
     * unsupported on this device, not by the engine (#2785 ruling).
     */
    public String getSupportStatus(PackCompilerCapabilities caps) {
        if (!engineSupported) {
            return "Unsupported by Facet shader engine";
        }
        if (!hardwareRequirement.test(caps)) {
            return "Unsupported on this device";
        }
        return null;
    }

    public static String getInvalidStatus(List<FeatureFlags> invalidFeatureFlags, PackCompilerCapabilities caps) {
        boolean unsupportedOnDevice = false;
        boolean unsupportedEngine = false;
        for (FeatureFlags flag : invalidFeatureFlags) {
            String status = flag.getSupportStatus(caps);
            unsupportedEngine |= "Unsupported by Facet shader engine".equals(status);
            unsupportedOnDevice |= "Unsupported on this device".equals(status);
        }

        if (unsupportedEngine) {
            if (unsupportedOnDevice) {
                return "Unsupported by Facet shader engine and unsupported on this device";
            }
            return "Unsupported by Facet shader engine";
        } else if (unsupportedOnDevice) {
            return "Unsupported on this device";
        } else {
            return null;
        }
    }

    public String getHumanReadableName() {
        // Flag names are fixed ASCII constants: build the title-case form
        // in one pass over name() instead of cutting a replaced copy and
        // a lower-cased copy of it first.
        String name = name();
        StringBuilder out = new StringBuilder(name.length());
        boolean cap = true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '_') {
                cap = true;
                out.append(' ');
            } else if (cap) {
                out.append(asciiUpperCase(c));
                cap = false;
            } else {
                out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
            }
        }
        return out.toString();
    }

    public boolean isUsable() {
        return isUsable(PackCompilerCapabilities.active());
    }

    public boolean isUsable(PackCompilerCapabilities caps) {
        return engineSupported && hardwareRequirement.test(caps);
    }

    public static boolean isInvalid(String name) {
        return isInvalid(name, PackCompilerCapabilities.active());
    }

    public static boolean isInvalid(String name, PackCompilerCapabilities caps) {
        FeatureFlags flag = getValue(name);
        return flag == UNKNOWN || !flag.isUsable(caps);
    }

    public static FeatureFlags getValue(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        // Packs write the canonical upper-case spellings exactly: resolve
        // those without the folded matching below. Every other spelling
        // (lower/mixed case, the one-L alias, unknown, Unicode) falls
        // through to that matching unchanged.
        switch (value) {
            case "SEPARATE_HARDWARE_SAMPLERS" -> {
                return SEPARATE_HARDWARE_SAMPLERS;
            }
            case "PER_BUFFER_BLENDING" -> {
                return PER_BUFFER_BLENDING;
            }
            case "COMPUTE_SHADERS" -> {
                return COMPUTE_SHADERS;
            }
            case "ENTITY_TRANSLUCENT" -> {
                return ENTITY_TRANSLUCENT;
            }
            case "BLOCK_EMISSION_ATTRIBUTE" -> {
                return BLOCK_EMISSION_ATTRIBUTE;
            }
            case "CUSTOM_IMAGES" -> {
                return CUSTOM_IMAGES;
            }
            case "SSBO" -> {
                return SSBO;
            }
            case "HIGHER_SHADOWCOLOR" -> {
                return HIGHER_SHADOWCOLOR;
            }
            case "TESSELLATION_SHADERS" -> {
                return TESSELLATION_SHADERS;
            }
            case "REVERSED_CULLING" -> {
                return REVERSED_CULLING;
            }
            case "CAN_DISABLE_WEATHER" -> {
                return CAN_DISABLE_WEATHER;
            }
            case "UNKNOWN" -> {
                return UNKNOWN;
            }
            default -> {
                // Fall through to the folded lookup.
            }
        }
        // Flag names are ASCII: match ASCII case only, so a long-s or
        // dotless-i spelling reads unrecognised (UNKNOWN) instead of
        // canonicalising to a usable flag. Matching the names directly
        // needs neither the upper-case copy nor a valueOf throw/catch
        // for every lower/mixed-case, alias or unknown spelling.
        // Dispatch on the name length so only the names of that
        // length are compared, instead of scanning the whole list
        // (late-list names paid up to eleven comparisons).
        return switch (value.length()) {
            case 4 -> asciiEqualsIgnoreCase(value, "SSBO") ? SSBO : UNKNOWN;
            case 13 -> asciiEqualsIgnoreCase(value, "CUSTOM_IMAGES") ? CUSTOM_IMAGES : UNKNOWN;
            case 15 -> asciiEqualsIgnoreCase(value, "COMPUTE_SHADERS") ? COMPUTE_SHADERS : UNKNOWN;
            case 16 -> asciiEqualsIgnoreCase(value, "REVERSED_CULLING") ? REVERSED_CULLING : UNKNOWN;
            case 18 -> asciiEqualsIgnoreCase(value, "ENTITY_TRANSLUCENT") ? ENTITY_TRANSLUCENT
                    : asciiEqualsIgnoreCase(value, "HIGHER_SHADOWCOLOR") ? HIGHER_SHADOWCOLOR
                    : UNKNOWN;
            case 19 -> asciiEqualsIgnoreCase(value, "TESSELATION_SHADERS") ? TESSELLATION_SHADERS
                    : asciiEqualsIgnoreCase(value, "PER_BUFFER_BLENDING") ? PER_BUFFER_BLENDING
                    : asciiEqualsIgnoreCase(value, "CAN_DISABLE_WEATHER") ? CAN_DISABLE_WEATHER
                    : UNKNOWN;
            case 20 -> asciiEqualsIgnoreCase(value, "TESSELLATION_SHADERS")
                    ? TESSELLATION_SHADERS : UNKNOWN;
            case 24 -> asciiEqualsIgnoreCase(value, "BLOCK_EMISSION_ATTRIBUTE")
                    ? BLOCK_EMISSION_ATTRIBUTE : UNKNOWN;
            case 26 -> asciiEqualsIgnoreCase(value, "SEPARATE_HARDWARE_SAMPLERS")
                    ? SEPARATE_HARDWARE_SAMPLERS : UNKNOWN;
            default -> UNKNOWN;
        };
    }

    private static boolean asciiEqualsIgnoreCase(String value, String ascii) {
        if (value.length() != ascii.length()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (asciiUpperCase(value.charAt(i)) != ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static char asciiUpperCase(char c) {
        return c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c;
    }
}
