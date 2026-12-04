package org.soutalab.facet.forge.mcpatcher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTPrimitive;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import org.soutalab.facet.core.mcpatcher.CitItemView;

/**
 * Forge-side CIT adapter (q-facet-v041-0055): flattens a live
 * {@link ItemStack} into the plain-value {@link CitItemView} the pure
 * matcher consumes. NBT is flattened recursively — compounds to maps,
 * lists to lists, strings to strings, numeric tags to {@link Number}s —
 * matching the shape {@code CitMatcher}'s {@code nbt.*} walk expects.
 */
public final class ForgeCitItemView {

    private ForgeCitItemView() {}

    public static CitItemView of(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return new CitItemView("", 0, 0, 0, Map.of(), Map.of());
        }
        var registryName = stack.getItem().getRegistryName();
        String itemId = registryName == null ? "" : registryName.toString();
        Map<Integer, Integer> enchantments = new LinkedHashMap<>();
        for (Map.Entry<Enchantment, Integer> e : EnchantmentHelper.getEnchantments(stack).entrySet()) {
            int id = Enchantment.REGISTRY.getIDForObject(e.getKey());
            if (id >= 0) {
                enchantments.put(id, e.getValue());
            }
        }
        Map<String, Object> nbt = Map.of();
        NBTTagCompound tag = stack.getTagCompound();
        if (tag != null) {
            nbt = flattenCompound(tag);
        }
        return new CitItemView(itemId, stack.getItemDamage(), stack.getMaxDamage(),
                stack.getCount(), enchantments, nbt);
    }

    static Map<String, Object> flattenCompound(NBTTagCompound compound) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : compound.getKeySet()) {
            out.put(key, flatten(compound.getTag(key)));
        }
        return out;
    }

    static Object flatten(NBTBase tag) {
        if (tag instanceof NBTTagCompound compound) {
            return flattenCompound(compound);
        }
        if (tag instanceof NBTTagList list) {
            List<Object> out = new ArrayList<>(list.tagCount());
            for (int i = 0; i < list.tagCount(); i++) {
                out.add(flatten(list.get(i)));
            }
            return out;
        }
        if (tag instanceof NBTTagString string) {
            return string.getString();
        }
        if (tag instanceof NBTPrimitive primitive) {
            // Keep integral tags integral so string-form comparisons see
            // "3", not "3.0"; float/double keep their own type.
            return switch (tag.getId()) {
                case 1, 2, 3 -> (Number) primitive.getInt();
                case 4 -> (Number) primitive.getLong();
                case 5 -> (Number) primitive.getFloat();
                default -> (Number) primitive.getDouble();
            };
        }
        // Byte/int arrays and anything unrecognised: string form is the
        // only shape the matcher's value comparison can consume anyway.
        return tag.toString();
    }
}
