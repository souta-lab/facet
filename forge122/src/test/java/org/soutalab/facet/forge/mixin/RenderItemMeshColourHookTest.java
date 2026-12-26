package org.soutalab.facet.forge.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.mixin.core.RenderItemMixin;

/**
 * A mod may change an item quad's colour while it is written (Never Enough Animations fades items
 * while a screen opens or closes). The item mesh cache must neither keep a faded plan afterwards
 * nor replay a solid one during the fade. No {@code Minecraft} can exist in this JVM, so the check
 * and the drop the HEAD handler runs on a hit are driven directly.
 */
class RenderItemMeshColourHookTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /** Emits like the game, with every vertex's alpha set the way a colour hook would. */
    private static final class HookedRenderItem extends RenderItemMixin {
        int alpha = 255;

        @Override
        public void renderQuads(BufferBuilder renderer, List<BakedQuad> quads, int color, ItemStack stack) {
            for (BakedQuad quad : quads) {
                renderer.addVertexData(emit(quad, this.alpha));
            }
        }
    }

    private static final BakedQuad QUAD = new BakedQuad(vertices(), -1, EnumFacing.UP, null, true,
            DefaultVertexFormats.ITEM);

    private static int[] vertices() {
        int[] data = new int[28];
        for (int i = 0; i < data.length; i++) {
            data[i] = i * 31 + 7;
        }
        return data;
    }

    private static int[] emit(BakedQuad quad, int alpha) {
        int[] data = quad.getVertexData().clone();
        for (int vertex = 0; vertex < 4; vertex++) {
            data[vertex * 7 + 3] = alpha << 24 | 0xFFFFFF;
        }
        return data;
    }

    private final HookedRenderItem renderItem = new HookedRenderItem();

    @Test
    void aPlanBuiltDuringAFadeIsNotUsedAfterIt() throws Exception {
        Object faded = plan(emit(QUAD, 178));
        this.renderItem.alpha = 178;
        assertTrue(stillEmits(faded), "while the fade holds, the plan is what the game would draw");
        this.renderItem.alpha = 255;
        assertFalse(stillEmits(faded), "after the fade a see-through plan must not be replayed");
    }

    @Test
    void aSolidPlanIsNotUsedDuringAFade() throws Exception {
        Object solid = plan(emit(QUAD, 255));
        assertTrue(stillEmits(solid));
        this.renderItem.alpha = 120;
        assertFalse(stillEmits(solid));
    }

    @Test
    void onlyTheFirstQuadOfALongPlanIsCompared() throws Exception {
        int[] two = new int[56];
        System.arraycopy(emit(QUAD, 255), 0, two, 0, 28);
        assertTrue(stillEmits(plan(two)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDroppedPlanLeavesBothCaches() throws Exception {
        IBakedModel model = (IBakedModel) java.lang.reflect.Proxy.newProxyInstance(
                IBakedModel.class.getClassLoader(), new Class<?>[] {IBakedModel.class}, (proxy, method, args) ->
                        method.getName().equals("hashCode") ? (Object) 1 : null);
        Object plan = plan(emit(QUAD, 178));
        Method key = method("facet$storedItemMeshKey", IBakedModel.class, int.class);
        cache("facet$untintedItemMeshes").put(model, plan);
        cache("facet$itemMeshes").put(key.invoke(this.renderItem, model, -1), plan);

        method("facet$dropPlan", IBakedModel.class, int.class).invoke(this.renderItem, model, -1);

        assertEquals(0, cache("facet$untintedItemMeshes").size());
        assertEquals(0, cache("facet$itemMeshes").size());
        assertEquals(0, cache("facet$uncacheableMeshes").size(), "the model may be cached again");
    }

    private boolean stillEmits(Object plan) throws Exception {
        return (boolean) method("facet$stillEmits", planClass(), int.class, ItemStack.class)
                .invoke(this.renderItem, plan, -1, ItemStack.EMPTY);
    }

    private static Method method(String name, Class<?>... types) throws Exception {
        Method method = RenderItemMixin.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    @SuppressWarnings("rawtypes")
    private Map cache(String name) throws Exception {
        Field field = RenderItemMixin.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Map) field.get(this.renderItem);
    }

    private static Class<?> planClass() throws ClassNotFoundException {
        return Class.forName(RenderItemMixin.class.getName() + "$Plan");
    }

    /** A one-segment plan of {@code verts}, whose model answers {@link #QUAD} on the null face only. */
    private static Object plan(int[] verts) throws Exception {
        Class<?> segmentClass = Class.forName(RenderItemMixin.class.getName() + "$Segment");
        Constructor<?> segment = segmentClass.getDeclaredConstructor(int[].class, boolean.class, int.class, int.class,
                boolean.class, boolean.class);
        segment.setAccessible(true);
        Object segments = java.lang.reflect.Array.newInstance(segmentClass, 1);
        java.lang.reflect.Array.set(segments, 0, segment.newInstance(verts, false, 0, 0, false, false));
        BakedQuad[] ends = new BakedQuad[7];
        ends[6] = QUAD;
        Constructor<?> plan = planClass().getDeclaredConstructor(segments.getClass(), boolean.class, BakedQuad[].class,
                BakedQuad[].class, int[].class, TextureAtlasSprite[].class);
        plan.setAccessible(true);
        try {
            return plan.newInstance(segments, false, ends, ends, new int[] {0, 0, 0, 0, 0, 0, 1},
                    new TextureAtlasSprite[0]);
        } catch (InvocationTargetException error) {
            throw new AssertionError(error.getCause());
        }
    }
}
