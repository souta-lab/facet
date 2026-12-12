package org.soutalab.facet.forge.terrain;

import net.minecraft.block.BlockBed;
import net.minecraft.block.BlockChest;
import net.minecraft.block.BlockEnderChest;
import net.minecraft.block.BlockShulkerBox;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.ModelBed;
import net.minecraft.client.model.ModelChest;
import net.minecraft.client.model.ModelDragonHead;
import net.minecraft.client.model.ModelHumanoidHead;
import net.minecraft.client.model.ModelLargeChest;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.model.ModelShulker;
import net.minecraft.client.model.ModelSkeletonHead;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.item.EnumDyeColor;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityBed;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.tileentity.TileEntityEnderChest;
import net.minecraft.tileentity.TileEntityShulkerBox;
import net.minecraft.tileentity.TileEntitySkull;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.soutalab.facet.core.frame.BakedGeometryStore;
import org.soutalab.facet.core.frame.StaticBlockEntityBake;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * The static block-entity bake producer (#429 section 2, PERF-BUG-HUNT C-3 /
 * q-facet-v040-0146): harvests the settled static pose of a bakeable vanilla block
 * entity into its section mesh, so the draw route can take
 * {@link StaticBlockEntityBake.Route#BAKE} and skip the per-frame TESR.
 *
 * <p>Production rule, mirroring the decision table's own safety property: a block
 * entity is baked only when this producer reproduced its <em>whole</em> vanilla draw -
 * the same model objects, the same transform chain, a texture resolvable through the
 * block atlas (the entity textures are stitched into it, see {@link StitchEvents}).
 * Anything the producer cannot reproduce exactly is a <em>decline</em>, recorded in the
 * {@link #STORE} under its signature with zero quads, and the TESR keeps drawing it:
 * <ul>
 *   <li>signs: the board is static but its text has no independent draw layer - baking
 *       the board and suppressing the TESR would erase the text;</li>
 *   <li>banners: the slate sways continuously and its texture is a runtime-composited
 *       cache texture, never an atlas sprite;</li>
 *   <li>player skulls with a profile: the skin texture arrives asynchronously;</li>
 *   <li>two-layer kinds mid-animation, dragon skulls while powered, secondary halves of
 *       a double chest (the primary's bake carries the pair, as the TESR does);</li>
 *   <li>any kind whose registered renderer is not the vanilla class (the router's
 *       compatibility guard, applied at production time as well).</li>
 * </ul>
 *
 * <p>The {@link #signature} of a block entity summarises every input its baked shape
 * depends on; producer and the driver's per-frame freshness check compute it through
 * the same function, so a change that no block update announces (the Christmas chest
 * texture window, a dragon skull gaining power, a lid starting to move) flips the
 * signature, schedules a section remesh, and the TESR covers the interval.
 */
public final class StaticBeBaker {

    private StaticBeBaker() {
    }

    /** The store the producer writes and the terrain driver attaches as its
     * {@link StaticBlockEntityBake.GeometrySource}. */
    public static final BakedGeometryStore STORE = new BakedGeometryStore();

    /** The harvest scale every vanilla TESR renders its model at. */
    private static final float MODEL_SCALE = 0.0625f;

    /** The outcome of planning one block entity: either a harvest (quads + the sprite
     * they sample) or a decline; both carry the kind key and the base signature they
     * were decided under. The decline {@code reason} is diagnostic only and is never
     * part of the signature - the freshness check compares base signatures, so a
     * standing decline must compare equal to itself or it would re-request a remesh
     * after every rebuild. A null plan means the kind is not the bake table's
     * business. */
    public record Plan(String kind, String signature, String reason,
                       List<StaticBeModelHarvest.Quad> quads, TextureAtlasSprite sprite,
                       boolean cutout) {
        Plan(String kind, String signature, String reason, List<StaticBeModelHarvest.Quad> quads,
             TextureAtlasSprite sprite) {
            this(kind, signature, reason, quads, sprite, false);
        }

        public boolean baked() {
            return quads != null && !quads.isEmpty();
        }

        static Plan decline(String kind, String signature, String reason) {
            return new Plan(kind, signature, reason, null, null);
        }
    }

    // ------------------------------------------------------------------
    // Sprite stitching: the entity textures the bake samples, registered
    // into the block atlas so the normal sprite resolution serves them.
    // ------------------------------------------------------------------

    /** The sprite names (domain {@code minecraft}, no {@code textures/} prefix, no
     * extension) of every entity texture a bake can sample. */
    public static List<String> spriteNames() {
        List<String> names = new ArrayList<>();
        names.add("entity/chest/normal");
        names.add("entity/chest/trapped");
        names.add("entity/chest/ender");
        names.add("entity/chest/normal_double");
        names.add("entity/chest/trapped_double");
        names.add("entity/chest/christmas");
        names.add("entity/chest/christmas_double");
        for (EnumDyeColor color : EnumDyeColor.values()) {
            names.add("entity/bed/" + color.getDyeColorName());
            names.add("entity/shulker/shulker_" + color.getDyeColorName());
        }
        names.add("entity/skeleton/skeleton");
        names.add("entity/skeleton/wither_skeleton");
        names.add("entity/zombie/zombie");
        names.add("entity/creeper/creeper");
        names.add("entity/enderdragon/dragon");
        names.add("entity/steve");
        return names;
    }

    /** Registers the bake's sprites on the block atlas stitch. */
    public static final class StitchEvents {
        @SubscribeEvent
        public void onStitch(TextureStitchEvent.Pre event) {
            for (String name : spriteNames()) {
                event.getMap().setTextureEntry(new EntityBakeSprite("minecraft:" + name));
            }
        }
    }

    /** Resolves one bake sprite from the block atlas, or null when it is not stitched
     * (the producer then declines rather than baking a missing-texture quad). */
    private static TextureAtlasSprite sprite(String name) {
        try {
            TextureAtlasSprite sprite = Minecraft.getMinecraft().getTextureMapBlocks()
                    .getAtlasSprite("minecraft:" + name);
            if (sprite == null || "missingno".equals(sprite.getIconName())) {
                return null;
            }
            return sprite;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Planning
    // ------------------------------------------------------------------

    /**
     * Plans one block entity for the section scan: the harvest when it can be baked,
     * a decline when the table knows its kind but it must stay on the TESR, or null
     * when the kind is not in the bake table at all.
     */
    public static Plan plan(TileEntity te, IBlockAccess world) {
        if (te == null || world == null) {
            return null;
        }
        Object renderer = null;
        try {
            renderer = net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher
                    .instance.getRenderer(te);
        } catch (Throwable ignored) {
            // No dispatcher (early scan): treat as unplannable, the TESR path is intact.
            return null;
        }
        if (renderer == null) {
            return null;
        }
        Class<?> rendererClass = renderer.getClass();
        String kind = rendererClass.getSimpleName();
        StaticBlockEntityBake.Entry entry = StaticBlockEntityBake.entryFor(kind);
        if (entry == null) {
            return null;
        }
        if (!StaticBlockEntityRouter.isVanillaRenderer(rendererClass)) {
            return Plan.decline(kind, kind + "|mod-renderer", "mod-renderer");
        }
        try {
            if (te instanceof TileEntityChest chest) {
                return planChest(chest, world, kind);
            }
            if (te instanceof TileEntityEnderChest ender) {
                return planEnderChest(ender, world, kind);
            }
            if (te instanceof TileEntityBed bed) {
                return planBed(bed, world, kind);
            }
            if (te instanceof TileEntityShulkerBox shulker) {
                return planShulker(shulker, world, kind);
            }
            if (te instanceof TileEntitySkull skull) {
                return planSkull(skull, world, kind);
            }
        } catch (Throwable failure) {
            // A producer failure must never take the block entity down with it: decline
            // under the entity's own base signature (so the freshness check stays
            // settled) and the TESR keeps drawing it.
            String base = signature(te, rendererClass);
            return Plan.decline(kind, base != null ? base : kind + "|producer-failure",
                    "producer-failure");
        }
        // Table kinds with no producer in this lane (sign, banner) and the
        // never-baked kinds: decline under their standing reason.
        return Plan.decline(kind, kind + standingDeclineReason(entry.mode(), kind),
                    "standing-decline");
    }

    private static String standingDeclineReason(StaticBlockEntityBake.Mode mode, String kind) {
        return switch (kind) {
            case "TileEntitySignRenderer" -> "|declined:text-has-no-independent-layer";
            case "TileEntityBannerRenderer" -> "|declined:sway-and-composited-texture";
            default -> "|declined:mode-" + mode.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    /**
     * The signature {@code te} would bake under now, through the same cheap inputs
     * the producer reads (never a harvest); used by the driver's per-frame freshness
     * check. Returns null when the signature is not computable for this block entity
     * (the caller then leaves the stored record alone).
     */
    public static String signature(TileEntity te, Class<?> rendererClass) {
        if (te == null || rendererClass == null) {
            return null;
        }
        String kind = rendererClass.getSimpleName();
        StaticBlockEntityBake.Entry entry = StaticBlockEntityBake.entryFor(kind);
        if (entry == null || !StaticBlockEntityRouter.isVanillaRenderer(rendererClass)) {
            return null;
        }
        IBlockAccess world = te.getWorld();
        if (world == null) {
            return null;
        }
        try {
            if (te instanceof TileEntityChest chest) {
                return chestSignature(chest, kind);
            }
            if (te instanceof TileEntityEnderChest ender) {
                return enderSignature(ender, world, kind);
            }
            if (te instanceof TileEntityBed bed) {
                return bedSignature(bed, world, kind);
            }
            if (te instanceof TileEntityShulkerBox shulker) {
                return shulkerSignature(shulker, world, kind);
            }
            if (te instanceof TileEntitySkull skull) {
                return skullSignature(skull, world, kind);
            }
        } catch (Throwable ignored) {
            return null;
        }
        return kind + standingDeclineReason(entry.mode(), kind);
    }

    private static String chestSignature(TileEntityChest te, String kind) {
        if (te.getWorld() == null) {
            return kind + "|no-world";
        }
        te.checkForAdjacentChests();
        boolean secondary = te.adjacentChestXNeg != null || te.adjacentChestZNeg != null;
        boolean doubleChest = te.adjacentChestXPos != null || te.adjacentChestZPos != null;
        EnumFacing facing = facingOf(te.getWorld(), te.getPos(), BlockChest.FACING,
                EnumFacing.NORTH);
        return kind + "|face=" + facing.name()
                + "|shape=" + (secondary ? "secondary" : doubleChest ? "double" : "single")
                + "|type=" + te.getChestType().name()
                + "|xmas=" + (isChristmas() ? 1 : 0)
                + "|anim=" + (StaticBlockEntityRouter.isAnimating(te) ? 1 : 0);
    }

    private static String enderSignature(TileEntityEnderChest te, IBlockAccess world, String kind) {
        EnumFacing facing = facingOf(world, te.getPos(), BlockEnderChest.FACING, EnumFacing.NORTH);
        return kind + "|face=" + facing.name()
                + "|anim=" + (StaticBlockEntityRouter.isAnimating(te) ? 1 : 0);
    }

    private static String bedSignature(TileEntityBed te, IBlockAccess world, String kind) {
        EnumFacing facing = facingOf(world, te.getPos(), net.minecraft.block.BlockBed.FACING,
                EnumFacing.SOUTH);
        boolean head = world.getBlockState(te.getPos()).getValue(BlockBed.PART)
                == BlockBed.EnumPartType.HEAD;
        EnumDyeColor color = te.getColor() == null ? EnumDyeColor.RED : te.getColor();
        return kind + "|face=" + facing.name()
                + "|part=" + (head ? "head" : "foot")
                + "|color=" + color.getDyeColorName();
    }

    private static String shulkerSignature(TileEntityShulkerBox te, IBlockAccess world, String kind) {
        EnumFacing facing = facingOf(world, te.getPos(), BlockShulkerBox.FACING, EnumFacing.UP);
        EnumDyeColor color = te.getColor() == null ? EnumDyeColor.PURPLE : te.getColor();
        boolean closed = te.getAnimationStatus() == TileEntityShulkerBox.AnimationStatus.CLOSED;
        return kind + "|face=" + facing.name()
                + "|color=" + color.getDyeColorName()
                + "|anim=" + (closed ? 0 : 1);
    }

    private static String skullSignature(TileEntitySkull te, IBlockAccess world, String kind) {
        int type = te.getSkullType();
        boolean powered = world instanceof World w && w.isBlockPowered(te.getPos());
        float progress = type == 5 ? te.getAnimationProgress(0.0f) : 0.0f;
        return kind + "|type=" + type
                + "|face=" + EnumFacing.byIndex(te.getBlockMetadata() & 7).getName()
                + "|rot=" + te.getSkullRotation()
                + "|profile=" + (te.getPlayerProfile() != null ? 1 : 0)
                + "|powered=" + (powered ? 1 : 0)
                + "|progress=" + Float.floatToIntBits(progress);
    }

    // ------------------------------------------------------------------
    // Chest family
    // ------------------------------------------------------------------

    private static boolean isChristmas() {
        Calendar calendar = Calendar.getInstance();
        return calendar.get(Calendar.MONTH) == Calendar.DECEMBER
                && calendar.get(Calendar.DAY_OF_MONTH) >= 24
                && calendar.get(Calendar.DAY_OF_MONTH) <= 26;
    }

    /** The TESR's metadata rotation table as a yaw for the block-state facing. */
    private static int chestYaw(EnumFacing facing) {
        return switch (facing) {
            case NORTH -> 180;
            case SOUTH -> 0;
            case WEST -> 90;
            case EAST -> -90;
            default -> 0;
        };
    }

    private static Plan planChest(TileEntityChest te, IBlockAccess world, String kind) {
        if (te.getWorld() == null) {
            return Plan.decline(kind, kind + "|no-world", "no-world");
        }
        String signature = chestSignature(te, kind);
        boolean animating = StaticBlockEntityRouter.isAnimating(te);
        boolean secondary = te.adjacentChestXNeg != null || te.adjacentChestZNeg != null;
        boolean doubleChest = te.adjacentChestXPos != null || te.adjacentChestZPos != null;
        EnumFacing facing = facingOf(world, te.getPos(), BlockChest.FACING, EnumFacing.NORTH);
        boolean christmas = isChristmas();
        if (secondary || animating) {
            return Plan.decline(kind, signature, secondary ? "secondary-half" : "animating");
        }
        String texture = christmas
                ? (doubleChest ? "entity/chest/christmas_double" : "entity/chest/christmas")
                : te.getChestType() == BlockChest.Type.TRAP
                        ? (doubleChest ? "entity/chest/trapped_double" : "entity/chest/trapped")
                        : (doubleChest ? "entity/chest/normal_double" : "entity/chest/normal");
        TextureAtlasSprite sprite = sprite(texture);
        if (sprite == null) {
            return Plan.decline(kind, signature, "no-sprite");
        }
        List<StaticBeModelHarvest.Quad> quads = harvestChestShape(doubleChest, facing,
                te.adjacentChestXPos != null, te.adjacentChestZPos != null);
        return new Plan(kind, signature, null, quads, sprite);
    }

    /** The settled-pose chest shape: the TESR's placement chain over a fresh model
     * in its closed pose. Package-private for the producer's contract tests. */
    static List<StaticBeModelHarvest.Quad> harvestChestShape(boolean doubleChest,
            EnumFacing facing, boolean shiftForXPosPair, boolean shiftForZPosPair) {
        ModelChest model = doubleChest ? new ModelLargeChest() : new ModelChest();
        model.chestLid.rotateAngleX = 0.0f;
        model.chestKnob.rotateAngleX = 0.0f;
        StaticBeModelHarvest.Mat mat = new StaticBeModelHarvest.Mat();
        mat.translate(0.0, 1.0, 1.0);
        mat.scale(1.0, -1.0, -1.0);
        mat.translate(0.5, 0.5, 0.5);
        if (facing == EnumFacing.NORTH && shiftForXPosPair) {
            mat.translate(1.0, 0.0, 0.0);
        }
        if (facing == EnumFacing.EAST && shiftForZPosPair) {
            mat.translate(0.0, 0.0, -1.0);
        }
        mat.rotateY(Math.toRadians(chestYaw(facing)));
        mat.translate(-0.5, -0.5, -0.5);
        return StaticBeModelHarvest.harvest(
                List.of(model.chestLid, model.chestKnob, model.chestBelow), mat, MODEL_SCALE);
    }

    private static Plan planEnderChest(TileEntityEnderChest te, IBlockAccess world, String kind) {
        boolean animating = StaticBlockEntityRouter.isAnimating(te);
        EnumFacing facing = facingOf(world, te.getPos(), BlockEnderChest.FACING, EnumFacing.NORTH);
        String signature = enderSignature(te, world, kind);
        if (animating) {
            return Plan.decline(kind, signature, "animating");
        }
        TextureAtlasSprite sprite = sprite("entity/chest/ender");
        if (sprite == null) {
            return Plan.decline(kind, signature, "no-sprite");
        }
        return new Plan(kind, signature, null,
                harvestChestShape(false, facing, false, false), sprite);
    }

    // ------------------------------------------------------------------
    // Bed
    // ------------------------------------------------------------------

    private static Plan planBed(TileEntityBed te, IBlockAccess world, String kind) {
        EnumFacing facing = facingOf(world, te.getPos(), net.minecraft.block.BlockBed.FACING,
                EnumFacing.SOUTH);
        boolean head = world.getBlockState(te.getPos()).getValue(BlockBed.PART)
                == BlockBed.EnumPartType.HEAD;
        EnumDyeColor color = te.getColor() == null ? EnumDyeColor.RED : te.getColor();
        String signature = bedSignature(te, world, kind);
        TextureAtlasSprite sprite = sprite("entity/bed/" + color.getDyeColorName());
        if (sprite == null) {
            return Plan.decline(kind, signature, "no-sprite");
        }
        return new Plan(kind, signature, null, harvestBedShape(facing, head), sprite);
    }

    /** One bed piece's shape under the TESR's per-facing placement (renderPiece):
     * a Z rotation by f after the X quarter-turn, with the origin pulled to the far
     * corner for the facings whose rotation would otherwise carry the piece out of
     * its cell. Package-private for the producer's contract tests. */
    static List<StaticBeModelHarvest.Quad> harvestBedShape(EnumFacing facing, boolean head) {
        double f;
        double f1;
        double f2;
        switch (facing) {
            case NORTH -> {
                f = 0.0;
                f1 = 0.0;
                f2 = 0.0;
            }
            case SOUTH -> {
                f = 180.0;
                f1 = 1.0;
                f2 = 1.0;
            }
            case WEST -> {
                f = -90.0;
                f2 = 1.0;
                f1 = 0.0;
            }
            case EAST -> {
                f = 90.0;
                f1 = 1.0;
                f2 = 0.0;
            }
            default -> {
                f = 0.0;
                f1 = 0.0;
                f2 = 0.0;
            }
        }
        ModelBed model = new ModelBed();
        model.preparePiece(head);
        StaticBeModelHarvest.Mat mat = new StaticBeModelHarvest.Mat();
        mat.translate(f1, 0.5625, f2);
        mat.rotateX(Math.toRadians(90.0));
        mat.rotateZ(Math.toRadians(f));
        List<StaticBeModelHarvest.Quad> quads = StaticBeModelHarvest.harvest(
                List.of(head ? model.headPiece : model.footPiece), mat, MODEL_SCALE);
        // The atlas leaves the joining face transparent. Preserve the inside of
        // the slab that can be seen through that face in the TESR draw.
        quads.addAll(quads.stream().map(StaticBeModelHarvest.Quad::backFace).toList());
        quads.addAll(StaticBeModelHarvest.harvest(List.of(model.legs), mat, MODEL_SCALE));
        return quads;
    }

    // ------------------------------------------------------------------
    // Shulker box
    // ------------------------------------------------------------------

    private static Plan planShulker(TileEntityShulkerBox te, IBlockAccess world, String kind) {
        EnumFacing facing = facingOf(world, te.getPos(), BlockShulkerBox.FACING, EnumFacing.UP);
        EnumDyeColor color = te.getColor() == null ? EnumDyeColor.PURPLE : te.getColor();
        boolean closed = te.getAnimationStatus() == TileEntityShulkerBox.AnimationStatus.CLOSED;
        String signature = shulkerSignature(te, world, kind);
        if (!closed) {
            return Plan.decline(kind, signature, "animating");
        }
        TextureAtlasSprite sprite = sprite("entity/shulker/shulker_" + color.getDyeColorName());
        if (sprite == null) {
            return Plan.decline(kind, signature, "no-sprite");
        }
        // The lid sleeves over the base: their side faces are coplanar across a
        // 4-unit band, and the texture's alpha there is complementary - the lid's
        // bottom rows are opaque only at the quarters, the base's top rows only
        // in the middle. The TESR composites the pair by alpha under LEQUAL;
        // baked onto the solid layer the lid's clear texels (RGB 0, alpha forced
        // full by the record conversion) win the band and paint a black
        // rectangle (q-facet-v040-0216). Like the humanoid head shells, the
        // shape needs the cutout layer so clear texels discard instead.
        return new Plan(kind, signature, null, harvestShulkerShape(facing), sprite, true);
    }

    /** The closed shulker box's shape under the TESR's per-facing placement.
     * Package-private for the producer's contract tests. */
    static List<StaticBeModelHarvest.Quad> harvestShulkerShape(EnumFacing facing) {
        ModelShulker model = new ModelShulker();
        StaticBeModelHarvest.Mat mat = new StaticBeModelHarvest.Mat();
        mat.translate(0.5, 1.5, 0.5);
        mat.scale(1.0, -1.0, -1.0);
        mat.translate(0.0, 1.0, 0.0);
        mat.scale(0.9995, 0.9995, 0.9995);
        mat.translate(0.0, -1.0, 0.0);
        switch (facing) {
            case DOWN -> {
                mat.translate(0.0, 2.0, 0.0);
                mat.rotateX(Math.toRadians(180.0));
            }
            case NORTH -> {
                mat.translate(0.0, 1.0, 1.0);
                mat.rotateX(Math.toRadians(90.0));
                mat.rotateZ(Math.toRadians(180.0));
            }
            case SOUTH -> {
                mat.translate(0.0, 1.0, -1.0);
                mat.rotateX(Math.toRadians(90.0));
            }
            case WEST -> {
                mat.translate(-1.0, 1.0, 0.0);
                mat.rotateX(Math.toRadians(90.0));
                mat.rotateZ(Math.toRadians(-90.0));
            }
            case EAST -> {
                mat.translate(1.0, 1.0, 0.0);
                mat.rotateX(Math.toRadians(90.0));
                mat.rotateZ(Math.toRadians(90.0));
            }
            default -> {
                // UP: the base chain is the whole transform.
            }
        }
        return StaticBeModelHarvest.harvest(List.of(model.base, model.lid), mat, MODEL_SCALE);
    }

    // ------------------------------------------------------------------
    // Skull
    // ------------------------------------------------------------------

    private static Plan planSkull(TileEntitySkull te, IBlockAccess world, String kind) {
        int type = te.getSkullType();
        int rotation = te.getSkullRotation();
        EnumFacing facing = EnumFacing.byIndex(te.getBlockMetadata() & 7);
        boolean profile = te.getPlayerProfile() != null;
        boolean powered = world instanceof World w && w.isBlockPowered(te.getPos());
        float progress = type == 5 ? te.getAnimationProgress(0.0f) : 0.0f;
        String signature = skullSignature(te, world, kind);
        if (type == 3 && profile) {
            return Plan.decline(kind, signature, "profile-skin-arrives-late");
        }
        if (type == 5 && powered) {
            return Plan.decline(kind, signature, "dragon-animating");
        }
        String texture = switch (type) {
            case 0 -> "entity/skeleton/skeleton";
            case 1 -> "entity/skeleton/wither_skeleton";
            case 2 -> "entity/zombie/zombie";
            case 3 -> "entity/steve";
            case 4 -> "entity/creeper/creeper";
            case 5 -> "entity/enderdragon/dragon";
            default -> null;
        };
        if (texture == null) {
            return Plan.decline(kind, signature, "unknown-type");
        }
        TextureAtlasSprite sprite = sprite(texture);
        if (sprite == null) {
            return Plan.decline(kind, signature, "no-sprite");
        }
        List<StaticBeModelHarvest.Quad> quads =
                harvestSkullShape(type, facing, rotation, progress);
        if (quads == null) {
            return Plan.decline(kind, signature, "dragon-shape");
        }
        // The zombie and player humanoid heads have a cutout layer over the base.
        return new Plan(kind, signature, null, quads, sprite, type == 2 || type == 3);
    }

    /** One skull's shape under the TESR's placement: floor skulls sit on the cell
     * centre; wall skulls are pulled toward their wall with a fixed yaw replacing
     * the TE rotation. Returns null only when the dragon head's part tree is not
     * the expected single top-level part. Package-private for the producer's
     * contract tests. */
    static List<StaticBeModelHarvest.Quad> harvestSkullShape(int type, EnumFacing facing,
                                                             int rotation, float progress) {
        StaticBeModelHarvest.Mat mat = new StaticBeModelHarvest.Mat();
        double yawDegrees = (rotation * 360.0) / 16.0;
        if (facing == EnumFacing.UP) {
            mat.translate(0.5, 0.0, 0.5);
        } else {
            switch (facing) {
                case NORTH -> mat.translate(0.5, 0.25, 0.74);
                case SOUTH -> {
                    mat.translate(0.5, 0.25, 0.26);
                    yawDegrees = 180.0;
                }
                case WEST -> {
                    mat.translate(0.74, 0.25, 0.5);
                    yawDegrees = 270.0;
                }
                case EAST -> {
                    mat.translate(0.26, 0.25, 0.5);
                    yawDegrees = 90.0;
                }
                default -> mat.translate(0.5, 0.0, 0.5);
            }
        }
        mat.scale(-1.0, -1.0, 1.0);
        if (type == 5) {
            // ModelDragonHead.render adds its own translate/scale before the head part,
            // and its jaw angle is a function of the animation progress (frozen at the
            // baked value; the powered case declined above).
            mat.translate(0.0, -0.374375, 0.0);
            mat.scale(0.75, 0.75, 0.75);
            ModelDragonHead model = new ModelDragonHead(0.0f);
            List<ModelRenderer> tops = topLevelParts(model.boxList);
            if (tops.size() != 1) {
                return null;
            }
            ModelRenderer head = tops.get(0);
            head.rotateAngleY = (float) Math.toRadians(yawDegrees);
            head.rotateAngleX = 0.0f;
            for (ModelRenderer child : head.childModels) {
                child.rotateAngleX = (float) ((Math.sin(progress * Math.PI * 0.2) + 1.0) * 0.2);
            }
            return StaticBeModelHarvest.harvest(tops, mat, MODEL_SCALE);
        }
        if (type == 2 || type == 3) {
            ModelHumanoidHead model = new ModelHumanoidHead();
            List<ModelRenderer> tops = topLevelParts(model.boxList);
            for (ModelRenderer part : tops) {
                part.rotateAngleY = (float) Math.toRadians(yawDegrees);
                part.rotateAngleX = 0.0f;
            }
            return StaticBeModelHarvest.harvest(tops, mat, MODEL_SCALE);
        }
        ModelSkeletonHead model = new ModelSkeletonHead(0, 0, 64, 32);
        model.skeletonHead.rotateAngleY = (float) Math.toRadians(yawDegrees);
        model.skeletonHead.rotateAngleX = 0.0f;
        return StaticBeModelHarvest.harvest(List.of(model.skeletonHead), mat, MODEL_SCALE);
    }

    /** The parts of a model no other part parents (children ride their parent's walk). */
    private static List<ModelRenderer> topLevelParts(List<ModelRenderer> boxList) {
        List<ModelRenderer> tops = new ArrayList<>();
        for (ModelRenderer part : boxList) {
            boolean child = false;
            for (ModelRenderer other : boxList) {
                if (other != part && other.childModels != null && other.childModels.contains(part)) {
                    child = true;
                    break;
                }
            }
            if (!child) {
                tops.add(part);
            }
        }
        return tops;
    }

    private static EnumFacing facingOf(IBlockAccess world, BlockPos pos,
                                       net.minecraft.block.properties.IProperty<EnumFacing> property,
                                       EnumFacing fallback) {
        try {
            EnumFacing facing = world.getBlockState(pos).getValue(property);
            return facing == null ? fallback : facing;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
