package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.InternalTextureFormat;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Issue-round2 reserve: {@code PackRenderTargetDirectives} registers a
 * uniform directive for {@code gdepth} so a pack declaring that uniform
 * upgrades colortex1 from RGBA to RGBA32F, but the holder's registration
 * was a TODO stub and no pass ever scanned a source for the declaration,
 * so the upgrade never happened. These pins hold the wiring through the
 * real render-target directives and the declaration scan's boundaries.
 */
class UniformDirectiveWiringContractTest {

    private static InternalTextureFormat colortex1FormatAfter(String source) {
        PackRenderTargetDirectives targets = new PackRenderTargetDirectives(Set.of(1));
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        targets.acceptDirectives(holder);
        holder.processUniformDirectives(source);
        return targets.getRenderTargetSettings().get(1).getInternalFormat();
    }

    @Test
    void declaredGdepthUniformUpgradesColortex1() {
        assertEquals(InternalTextureFormat.RGBA32F, colortex1FormatAfter("""
                #version 450
                uniform sampler2D gdepth;
                void main() {}
                """));
    }

    @Test
    void multiDeclaratorAndArrayFormsCount() {
        assertEquals(InternalTextureFormat.RGBA32F,
                colortex1FormatAfter("uniform sampler2D colortex0, gdepth;\n"));
        assertEquals(InternalTextureFormat.RGBA32F,
                colortex1FormatAfter("uniform sampler2D gdepth[2];\n"));
        assertEquals(InternalTextureFormat.RGBA32F,
                colortex1FormatAfter("layout(location = 0) uniform mediump sampler2D gdepth;\n"));
    }

    @Test
    void absentDeclarationKeepsTheDefaultFormat() {
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("uniform sampler2D colortex0;\nvoid main() {}\n"));
    }

    @Test
    void longerNameUseAndCommentDoNotCount() {
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("uniform sampler2D gdepthtex;\n"));
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("void main() { texture(gdepth, vec2(0.0)); }\n"));
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("// uniform sampler2D gdepth;\nvoid main() {}\n"));
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("/* uniform sampler2D gdepth; */\nvoid main() {}\n"));
        assertEquals(InternalTextureFormat.RGBA,
                colortex1FormatAfter("#define G uniform sampler2D gdepth;\nvoid main() {}\n"));
    }

    @Test
    void structAndUniformBlockMembersDoNotCount() {
        assertEquals(InternalTextureFormat.RGBA, colortex1FormatAfter("""
                struct S { sampler2D gdepth; };
                uniform S s;
                """));
        assertEquals(InternalTextureFormat.RGBA, colortex1FormatAfter("""
                uniform B { float gdepth; } b;
                """));
    }

    @Test
    void explicitFormatIsNotOverriddenByTheUpgrade() {
        PackRenderTargetDirectives targets = new PackRenderTargetDirectives(Set.of(1));
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        targets.acceptDirectives(holder);

        holder.processUniformDirectives("uniform sampler2D gdepth;\n");
        assertEquals(InternalTextureFormat.RGBA32F,
                targets.getRenderTargetSettings().get(1).getInternalFormat());

        // A later explicit format directive still wins over the upgrade.
        holder.processDirective(new ConstDirectiveParser.ConstDirective(
                ConstDirectiveParser.Type.INT, "colortex1Format", "RGBA16F"));
        assertEquals(InternalTextureFormat.RGBA16F,
                targets.getRenderTargetSettings().get(1).getInternalFormat());
    }

    @Test
    void registeredConsumerFiresOncePerDeclaringSource() {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        AtomicInteger seen = new AtomicInteger();
        holder.acceptUniformDirective("gdepth", seen::incrementAndGet);

        holder.processUniformDirectives("uniform sampler2D gdepth;\n");
        holder.processUniformDirectives("void main() {}\n");

        assertEquals(1, seen.get());
    }
}
