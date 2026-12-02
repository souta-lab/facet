package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for GLSL 430 explicit {@code layout(binding = N)} on sampler uniforms (R-287 Neon A §2):
 * the translator preserves the declared texture unit in {@link ModGlslTranslator.SamplerBinding#initialUnit()}
 * and {@link DirectGlProgramStore} seeds {@code samplerUnits[i]} with it at link time.
 */
final class SamplerLayoutBindingContractTest {

    @Test
    void translatorPreservesExplicitSamplerBindingUnit() {
        String vert = "#version 430\n"
                + "in vec3 pos;\n"
                + "void main() { gl_Position = vec4(pos, 1.0); }\n";
        String frag = "#version 430\n"
                + "layout(binding = 3) uniform sampler2D uAlbedo;\n"
                + "uniform sampler2D uDefault;\n"
                + "layout(binding = 7) uniform sampler2D uLight;\n"
                + "out vec4 fragColor;\n"
                + "void main() { fragColor = texture(uAlbedo, vec2(0.0)) + texture(uDefault, vec2(0.0)) + texture(uLight, vec2(0.0)); }\n";

        ModGlslTranslator.Result result = ModGlslTranslator.translate(vert, frag);
        List<ModGlslTranslator.SamplerBinding> samplers = result.samplers();
        assertEquals(3, samplers.size());

        assertEquals("uAlbedo", samplers.get(0).name());
        assertEquals(0, samplers.get(0).binding());
        assertEquals(3, samplers.get(0).initialUnit());

        assertEquals("uDefault", samplers.get(1).name());
        assertEquals(1, samplers.get(1).binding());
        assertEquals(0, samplers.get(1).initialUnit());

        assertEquals("uLight", samplers.get(2).name());
        assertEquals(2, samplers.get(2).binding());
        assertEquals(7, samplers.get(2).initialUnit());
    }

    @Test
    void programStoreSeedsSamplerUnitsFromInitialUnitAndAllowsUniform1iOverride() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        DirectGlProgramStore store = runtime.programStore;

        int vs = store.createShader(0x8B31);
        store.shaderSource(vs, "#version 430\n"
                + "in vec3 pos;\n"
                + "void main() { gl_Position = vec4(pos, 1.0); }\n");
        store.compileShader(vs);

        int fs = store.createShader(0x8B30);
        store.shaderSource(fs, "#version 430\n"
                + "layout(binding = 4) uniform sampler2D uTex;\n"
                + "out vec4 fragColor;\n"
                + "void main() { fragColor = texture(uTex, vec2(0.0)); }\n");
        store.compileShader(fs);

        int prog = store.createProgram();
        store.attachShader(prog, vs);
        store.attachShader(prog, fs);
        store.linkProgram(prog);

        DirectGlRecords.Program rec = store.programs.get(prog);
        assertTrue(rec.linked, "program should link cleanly");
        assertEquals(1, rec.samplerUnits.length);
        assertEquals(4, rec.samplerUnits[0], "layout(binding = 4) must seed samplerUnits[0] = 4");

        store.useProgram(prog);
        int loc = store.getUniformLocation(prog, "uTex");
        store.uniform1i(loc, 2);
        assertEquals(2, rec.samplerUnits[0], "explicit glUniform1i must still override initialUnit");
    }
}
