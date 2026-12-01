package net.smitherz.util;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.world.World;
import net.smitherz.SmitherzMain;
import net.smitherz.init.ConfigInit;
import net.smitherz.init.TagInit;
import net.smitherz.item.Gem;
import net.smitherz.item.Hammer;
import net.smitherz.item.Upgradeable;

public class UpgradeHelper {

    public static final String GEMS_KEY = "Gems";
    public static final Random RANDOM = new Random();

    public static void spawnItemContents(ItemEntity itemEntity, Stream<ItemStack> contents) {
        World world = itemEntity.getWorld();
        if (world.isClient()) {
            return;
        }
        contents.forEach(stack -> world.spawnEntity(new ItemEntity(world, itemEntity.getX(), itemEntity.getY(), itemEntity.getZ(), (ItemStack) stack)));
    }

    public static Stream<ItemStack> getGemStacks(ItemStack stack) {
        int gemSlots = getGemSlotSize(stack);
        if (gemSlots == 0) {
            return Stream.empty();
        }
        NbtCompound nbtCompound = stack.getNbt();
        if (nbtCompound == null) {
            return Stream.empty();
        }
        NbtList nbtList = nbtCompound.getList(GEMS_KEY, NbtElement.COMPOUND_TYPE);
        return nbtList.stream().map(NbtCompound.class::cast).map(ItemStack::fromNbt);
    }

    public static boolean addStackToUpgradeable(ItemStack upgradeable, ItemStack gemStack, @Nullable ItemStack hammer) {
        if (gemStack.isEmpty() || !(upgradeable.getItem() instanceof Upgradeable)) {
            return false;
        }
        if (!(gemStack.getItem() instanceof Gem) && !gemStack.isIn(TagInit.GEMS)) return false;
        int capacity = getGemSlotSize(upgradeable);
        if (capacity <= 0 || getGemStacks(upgradeable).count() >= capacity) return false;
        float linkChance = 0.0f;
        if (gemStack.getItem() instanceof Gem gem) {
            if (!gem.canLinkToItemStack(upgradeable)) {
                return false;
            }
            if (!ConfigInit.CONFIG.canLinkSameGem && GemInfusion.identity(gemStack) == null && upgradeable.hasNbt()) {
                if (upgradeable.getNbt().contains(GEMS_KEY)) {
                    NbtList nbtList = upgradeable.getNbt().getList(GEMS_KEY, NbtElement.COMPOUND_TYPE);
                    for (int i = 0; i < nbtList.size(); i++) {
                        if (ItemStack.fromNbt(nbtList.getCompound(i)).isOf(gemStack.getItem())) {
                            return false;
                        }
                    }
                }
            }
            linkChance = gem.getLinkChance();
        } else {
            linkChance = ConfigInit.CONFIG.defaultLinkChance;
        }
        boolean hasHammer = hammer != null && !hammer.isEmpty() && hammer.isIn(TagInit.BONUS_ITEMS);
        if (hasHammer) {
            if (hammer.getItem() instanceof Hammer hammerItem) {
                linkChance = linkChance + hammerItem.getBonusChance();
            } else {
                linkChance = linkChance + ConfigInit.CONFIG.hammerExtraChance;
            }
            hammer.decrement(1);
        }

        if (linkChance > RANDOM.nextFloat()) {
            NbtCompound nbtCompound = upgradeable.getOrCreateNbt();
            if (!nbtCompound.contains(GEMS_KEY)) {
                nbtCompound.put(GEMS_KEY, new NbtList());
            }

            NbtList nbtList = nbtCompound.getList(GEMS_KEY, NbtElement.COMPOUND_TYPE);
            ItemStack itemStack2 = gemStack.copy();
            itemStack2.setCount(1);
            NbtCompound nbtCompound3 = new NbtCompound();
            itemStack2.writeNbt(nbtCompound3);
            nbtList.add(nbtCompound3);

        } else if (!hasHammer && gemStack.getItem() instanceof Gem gem && gem.getLinkBreakChance() > 0.00001f && RANDOM.nextFloat() <= gem.getLinkBreakChance()) {
            upgradeable.decrement(1);
        }
        if (!upgradeable.isEmpty() && ConfigInit.CONFIG.linkBreakChance > 0.00001f && RANDOM.nextFloat() < ConfigInit.CONFIG.linkBreakChance) {
            upgradeable.decrement(1);
        }
        gemStack.decrement(1);
        return true;
    }

    public static List<ItemStack> removeStackFromUpgradeable(ItemStack upgradeable, @Nullable ItemStack hammer) {
        if (!(upgradeable.getItem() instanceof Upgradeable) || getGemStacks(upgradeable).toList().isEmpty()) {
            return List.of(ItemStack.EMPTY);
        }

        ItemStack itemStack2 = upgradeable.copy();
        if (itemStack2.hasNbt() && itemStack2.getNbt().contains(GEMS_KEY)) {

            float unlinkChance = ConfigInit.CONFIG.defaultUnlinkChance;
            boolean hasHammer = hammer != null && !hammer.isEmpty() && hammer.isIn(TagInit.EXTRACTION_ITEMS);
            if (hasHammer) {
                if (hammer.getItem() instanceof Hammer hammerItem) {
                    unlinkChance += hammerItem.getBonusChance();
                } else {
                    unlinkChance += ConfigInit.CONFIG.hammerExtraChance;
                }
            }

            if (hammer != null && !hammer.isEmpty()) {
                List<ItemStack> list = new ArrayList<ItemStack>();
                NbtList nbtList = itemStack2.getNbt().copy().getList(GEMS_KEY, NbtElement.COMPOUND_TYPE);
                itemStack2.getNbt().remove(GEMS_KEY);

                ItemStack stack = ItemStack.fromNbt(nbtList.getCompound(nbtList.size() - 1));
                if (stack.getItem() instanceof Gem gem) {
                    unlinkChance = gem.getUnlinkChance() + (hasHammer ? (hammer.getItem() instanceof Hammer hammerItem ? hammerItem.getBonusChance() : ConfigInit.CONFIG.hammerExtraChance) : 0.0f);
                    if (RANDOM.nextFloat() <= unlinkChance) {
                        list.add(stack);
                    }
                } else if (unlinkChance >= RANDOM.nextFloat()) {
                    list.add(stack);
                }
                nbtList.remove(nbtList.size() - 1);
                itemStack2.getNbt().put(GEMS_KEY, nbtList);
                list.add(0, itemStack2);
                return list;
            } else {
                List<ItemStack> list = new ArrayList<ItemStack>();
                NbtList nbtList = itemStack2.getNbt().getList(GEMS_KEY, NbtElement.COMPOUND_TYPE);
                for (int i = 0; i < nbtList.size(); i++) {
                    ItemStack stack = ItemStack.fromNbt(nbtList.getCompound(i));
                    if (stack.getItem() instanceof Gem gem) {
                        unlinkChance = gem.getUnlinkChance()
                                + (hasHammer ? (hammer.getItem() instanceof Hammer hammerItem ? hammerItem.getBonusChance() : ConfigInit.CONFIG.hammerExtraChance) : 0.0f);
                        if (RANDOM.nextFloat() <= unlinkChance) {
                            list.add(stack);
                        }
                    } else if (unlinkChance >= RANDOM.nextFloat()) {
                        list.add(ItemStack.fromNbt(nbtList.getCompound(i)));
                    }
                }
                itemStack2.getNbt().remove(GEMS_KEY);
                list.add(0, itemStack2);
                return list;
            }
        }

        return List.of(ItemStack.EMPTY);

    }

    public static void setGemSlots(ItemStack itemStack) {
        if (!(itemStack.getItem() instanceof Upgradeable) || !isSocketable(itemStack)) return;
        NbtCompound nbt = itemStack.getOrCreateNbt();
        // Preserve unlocked sockets through crafting/upgrading; no automatic rarity-based extra sockets.
        if (!nbt.contains("GemSlots")) nbt.putInt("GemSlots", getDefaultGemSlotSize(itemStack));
    }

    public static int getGemSlotSize(ItemStack itemStack) {
        if (itemStack.hasNbt() && itemStack.getNbt().contains("GemSlots")) {
            int saved = itemStack.getNbt().getInt("GemSlots");
            int filled = itemStack.getNbt().getList(GEMS_KEY, NbtElement.COMPOUND_TYPE).size();
            // Never hide or discard legacy linked gems. Over-cap legacy items cannot add sockets.
            return Math.max(filled, Math.min(Math.max(0, saved), getMaxGemSlots(itemStack)));
        }
        return itemStack.getItem() instanceof Upgradeable && isSocketable(itemStack) ? getDefaultGemSlotSize(itemStack) : 0;
    }

    public static int getMaxGemSlots(ItemStack stack) {
        return Math.max(0, Math.min(ConfigInit.CONFIG.maxGemSlots, stack.isIn(TagInit.MAX_6_SOCKET) ? 6 : 5));
    }

    /** Capacity-only hook for future research/upgrade recipes. Does not charge a cost itself. */
    public static boolean unlockNextSocket(ItemStack stack) {
        if (!(stack.getItem() instanceof Upgradeable) || !isSocketable(stack)) return false;
        int current = getGemSlotSize(stack);
        if (current >= getMaxGemSlots(stack)) return false;
        stack.getOrCreateNbt().putInt("GemSlots", current + 1);
        return true;
    }

    public static boolean isSocketable(ItemStack itemStack) {
        return itemStack.isIn(TagInit.SOCKETABLE)
                || itemStack.isIn(TagInit.DEFAULT_1_SOCKET)
                || itemStack.isIn(TagInit.DEFAULT_2_SOCKET)
                || itemStack.isIn(TagInit.DEFAULT_3_SOCKET)
                || itemStack.isIn(TagInit.DEFAULT_4_SOCKET)
                || itemStack.isIn(TagInit.DEFAULT_5_SOCKET)
                || itemStack.isIn(TagInit.DEFAULT_6_SOCKET);
    }

    private static int getDefaultGemSlotSize(ItemStack itemStack) {
        if (itemStack.isIn(TagInit.DEFAULT_6_SOCKET)) {
            return Math.min(3, getMaxGemSlots(itemStack));
        }
        if (itemStack.isIn(TagInit.DEFAULT_5_SOCKET)) {
            return Math.min(3, getMaxGemSlots(itemStack));
        }
        if (itemStack.isIn(TagInit.DEFAULT_4_SOCKET)) {
            return Math.min(3, getMaxGemSlots(itemStack));
        }
        if (itemStack.isIn(TagInit.DEFAULT_3_SOCKET)) {
            return Math.min(3, getMaxGemSlots(itemStack));
        }
        if (itemStack.isIn(TagInit.DEFAULT_2_SOCKET)) {
            return Math.min(2, getMaxGemSlots(itemStack));
        }
        if (itemStack.isIn(TagInit.DEFAULT_1_SOCKET)) {
            return Math.min(1, getMaxGemSlots(itemStack));
        }
        return Math.min(1, getMaxGemSlots(itemStack));
    }

    public static int skewedRandomInt(int maxValue) {
        double exponent = 1.5; // Adjust this value to control skewness
        // Generate a random double between 0.0 (inclusive) and 1.0 (exclusive)
        double randomValue = RANDOM.nextDouble();
        // Apply the exponential function to skew the distribution
        double skewedValue = Math.pow(randomValue, exponent);
        // Map the skewed value to the desired range
        int result = (int) (skewedValue * (maxValue + 1));

        return result;
    }

}
