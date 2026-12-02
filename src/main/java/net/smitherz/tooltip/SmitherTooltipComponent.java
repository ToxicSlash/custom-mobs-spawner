package net.smitherz.tooltip;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.common.collect.Lists;
import com.google.common.collect.Multimap;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.tooltip.TooltipComponent;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.collection.DefaultedList;
import net.smitherz.init.ConfigInit;
import net.smitherz.item.Gem;

@Environment(EnvType.CLIENT)
public class SmitherTooltipComponent implements TooltipComponent {

    public static final Identifier TEXTURE = new Identifier("smitherz:textures/gui/gem_slots.png");
    private static final int SLOT_ROW_HEIGHT = 18;
    private static final int TEXT_ROW_Y = 22;
    private static final int TEXT_ROW_HEIGHT = 10;
    private static final int DETAIL_TEXT_START_Y = 33;
    private static final int DETAIL_TEXT_HEIGHT = 9;
    private final DefaultedList<ItemStack> inventory;
    private final int gemSlotSize;

    public SmitherTooltipComponent(SmitherTooltipData data) {
        this.inventory = data.getInventory();
        this.gemSlotSize = data.getGemSlotSize();
    }

    @Override
    public int getHeight() {
        if (InputUtil.isKeyPressed(MinecraftClient.getInstance().getWindow().getHandle(), 340)) {
            return DETAIL_TEXT_START_Y + getTooltipText().size() * DETAIL_TEXT_HEIGHT;
        } else if (!ConfigInit.CONFIG.showHoldShiftInfo) {
            return SLOT_ROW_HEIGHT;
        }
        return TEXT_ROW_Y + TEXT_ROW_HEIGHT;
    }

    @Override
    public int getWidth(TextRenderer textRenderer) {
        if (InputUtil.isKeyPressed(MinecraftClient.getInstance().getWindow().getHandle(), 340)) {
            int minTextWidth = 0;
            List<Text> list = getTooltipText();
            for (int i = 0; i < list.size(); i++) {
                if (minTextWidth < textRenderer.getWidth(list.get(i)) + 12) {
                    minTextWidth = textRenderer.getWidth(list.get(i)) + 12;
                }
            }
            return Math.max(this.gemSlotSize * 18, minTextWidth);
        }
        return this.gemSlotSize * 18;
    }

    @Override
    public void drawItems(TextRenderer textRenderer, int x, int y, DrawContext context) {
        boolean shiftKeyPressed = InputUtil.isKeyPressed(MinecraftClient.getInstance().getWindow().getHandle(), 340);
        if (ConfigInit.CONFIG.showHoldShiftInfo && !shiftKeyPressed) {
            context.drawTexture(TEXTURE, x, y + 20, 0, 18, 9, 10, 128, 128);
            context.drawText(textRenderer, Text.translatable("item.modifiers.shift"), x + 12, y + 22, 0, true);
        }
        if (shiftKeyPressed) {
            context.drawTexture(TEXTURE, x, y + 20, 0, 18, 9, 10, 128, 128);
            context.drawText(textRenderer, Text.translatable("item.modifiers.pressed_shift"), x + 12, y + 22, 0, true);

            List<Text> list = getTooltipText();
            if (!list.isEmpty()) {
                int o = 33;
                for (int i = 0; i < list.size(); i++) {
                    context.drawText(textRenderer, list.get(i), x + 12, y + o, 0, true);
                    o += 9;
                }
            }
        }
        if (this.gemSlotSize > 0) {
            for (int i = 0; i < this.gemSlotSize; i++) {
                this.drawSlot(x + i * 18, y, i, context, textRenderer);
            }
        }

    }

    private List<Text> details;
    private List<Text> getTooltipText() {
        if (details != null) return details;
        List<Text> list = new ArrayList<>();
        for (var socket : net.smitherz.util.GemInfusion.sockets(inventory)) {
            ItemStack stack = socket.stack();
            if (stack.isEmpty()) continue;
            var identity = socket.identity();
            if (identity != null) {
                String family = identity.family();
                list.add(Text.literal(Character.toUpperCase(family.charAt(0)) + family.substring(1) + " (Tier " + identity.tier() + ")" + (socket.rank() > 0 ? " - Duplicate" : "")).formatted(Formatting.GOLD));
                for (var entry : net.smitherz.util.GemInfusion.attributes(identity).entries()) {
                    list.add(attributeLine(entry.getKey(),entry.getValue(),socket.weight()));
                }
                if (socket.rank() == 0) {
                    list.add(Text.literal("  " + net.smitherz.util.GemInfusion.passive(family) + " (Passive)").formatted(Formatting.YELLOW));
                    if (identity.tier() >= 3) list.add(Text.literal("  " + net.smitherz.util.GemInfusion.finisher(family,identity.tier()) + " (Finisher)").formatted(Formatting.GOLD));
                } else {
                    list.add(Text.literal("  +" + ItemStack.MODIFIER_FORMAT.format(socket.weight()*100) + "% resonance").formatted(Formatting.GREEN));
                }
            } else {
                list.add(stack.getName().copy().formatted(Formatting.GOLD));
                var modifiers = stack.getItem() instanceof Gem gem ? gem.getGemAttributeModifiers() : stack.getAttributeModifiers(EquipmentSlot.MAINHAND);
                for (var entry : modifiers.entries()) list.add(attributeLine(entry.getKey(),entry.getValue(),1));
            }
        }
        details = List.copyOf(list);
        return details;
    }

    private static Text attributeLine(EntityAttribute attribute, EntityAttributeModifier modifier, double weight) {
        double value = modifier.getValue()*weight;
        boolean percent = modifier.getOperation() != EntityAttributeModifier.Operation.ADDITION
            || net.smitherz.util.GemInfusion.percentAddition(attribute);
        String amount = (value >= 0 ? "+" : "") + ItemStack.MODIFIER_FORMAT.format(percent ? value*100 : value) + (percent ? "%" : "");
        return Text.literal("  " + amount + " ").append(Text.translatable(attribute.getTranslationKey())).formatted(value >= 0 ? Formatting.BLUE : Formatting.RED);
    }

    private void drawSlot(int x, int y, int index, DrawContext context, TextRenderer textRenderer) {
        context.drawTexture(TEXTURE, x, y, 0, 0, 18, 18, 128, 128);
        if (this.inventory.size() > index) {
            ItemStack itemStack = this.inventory.get(index);

            context.drawItem(itemStack, x + 1, y + 1, index);
            context.drawItemInSlot(textRenderer, itemStack, x + 1, y + 1);
        }
    }

}
