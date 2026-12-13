package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.gui.GuiMainMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Call site for the native panorama gate (#1609 step 2): evaluates
 * {@code PanoramaNativeWiring} at the head of the vanilla main menu's
 * {@code drawScreen}.
 *
 * <p>The inject never cancels and never alters the frame: on any decline or
 * skip — which, until a production Vulkan sink is bound, is every frame —
 * vanilla's draw proceeds and the capture path produces the menu exactly as
 * today. CustomMainMenu / FancyMenu / modpack menus are not the exact
 * {@code GuiMainMenu} class, so this mixin does not even apply to them; the
 * gate's identity check is a second, independent guard for the same contract.
 * {@code require = 0} keeps a mapping drift from breaking menu startup: the
 * wiring is an optimisation seat, never a load-bearing hook.
 */
@Mixin(GuiMainMenu.class)
public abstract class GuiMainMenuPanoramaMixin {

    @Inject(method = "func_73863_a", at = @At("HEAD"), require = 0)
    private void facet$panoramaNativeGate(int mouseX, int mouseY, float partialTicks,
                                          CallbackInfo info) {
        org.soutalab.facet.forge.nativecomp.PanoramaNativeWiring
                .onMainMenuDraw((net.minecraft.client.gui.GuiScreen) (Object) this);
    }

    /**
     * Takeover seat (#1609 step 3): the SRG name of renderSkybox on
     * GuiMainMenu is func_73971_c, not func_73971_a — the _a spelling was
     * the seat that silently never applied in the q-1650 acceptance leg
     * (runtime stacks in that leg show func_73863_a calling func_73971_c,
     * which calls func_73970_b / func_73968_a). When the gate decided RENDER for this
     * frame (evaluated at drawScreen HEAD, which vanilla calls before
     * renderSkybox), the native plan has taken the panorama over, so the
     * capture panorama draw is cancelled. On any other decision the vanilla
     * method runs untouched. {@code require = 0} for the same reason as the
     * gate seat: a mapping drift must never break menu startup.
     */
    @Inject(method = {"renderSkybox", "func_73971_c"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$panoramaNativeTakeover(int mouseX, int mouseY, float partialTicks,
                                              CallbackInfo info) {
        if (org.soutalab.facet.forge.nativecomp.PanoramaNativeWiring
                .shouldSuppressPanoramaCapture()) {
            info.cancel();
        }
    }
}
