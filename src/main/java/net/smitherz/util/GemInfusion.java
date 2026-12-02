package net.smitherz.util;

import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.smitherz.item.Gem;
import net.smitherz.item.attribute.GemEntityAttributeModifier;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import static net.minecraft.entity.attribute.EntityAttributeModifier.Operation.ADDITION;
import static net.minecraft.entity.attribute.EntityAttributeModifier.Operation.MULTIPLY_BASE;

/** Single source of truth for custom gem infusion, socket order and resonance.
 * Resolve optional attributes lazily, after registry initialization. */
public final class GemInfusion {
    public record Identity(String family, int tier) {}
    public record Socket(ItemStack stack, Identity identity, int rank) {
        public double weight() { return duplicateWeight(rank); }
    }
    private record Stat(String attribute, int unlock, double initial, double step,
                        EntityAttributeModifier.Operation operation) {}
    private static Stat pct(String id, int unlock, double initial) {
        return new Stat(id, unlock, initial, .02, MULTIPLY_BASE);
    }
    private static Stat flat(String id, int unlock, double initial, double step) {
        return new Stat(id, unlock, initial, step, ADDITION);
    }
    private static final Map<String, List<Stat>> STATS = Map.of(
        "ruby", List.of(pct("minecraft:generic.attack_damage",1,.08), pct("cmobs:posture_damage_multiplier",2,.04), pct("minecraft:generic.attack_speed",4,.02)),
        "sapphire", List.of(flat("extraspellattributes:reabsorption",1,6,.5), pct("@max_mana",2,.10), flat("@mana_regen",4,.25,.10)),
        "diamond", List.of(flat("minecraft:generic.armor",1,6,.5), new Stat("more_rpg_classes:damage_taken",2,-.04,-.02,MULTIPLY_BASE), flat("cmobs:posture_damage_resistance",4,.02,.02)),
        "emerald", List.of(flat("zenith_attributes:healing_received",1,.12,.02), flat("zenith_attributes:life_steal",2,.02,.01), pct("more_rpg_classes:damage_reflect_modifier",4,.04)),
        "citrine", List.of(pct("spell_power:lightning",1,.12), flat("zenith_attributes:crit_damage",2,.20,.02), flat("zenith_attributes:crit_chance",4,.02,.02)),
        "tanzanite", List.of(pct("spell_power:frost",1,.12), pct("extraspellattributes:spell_penetration",2,.06), pct("cmobs:posture_damage_multiplier",4,.02)),
        "jade", List.of(pct("ranged_weapon:damage",1,.08), flat("zenith_attributes:armor_shred",2,.04,.02), pct("zenith_attributes:draw_speed",4,.02)),
        "amethyst", List.of(pct("minecraft:generic.movement_speed",1,.08), flat("zenith_attributes:dodge_chance",2,.04,.02), flat("zenith_attributes:crit_chance",4,.02,.02)),
        "topaz", List.of(pct("spell_power:fire",1,.12), pct("spell_power:arcane",2,.10), pct("spell_power:haste",4,.02))
    );
    private static final Map<Identity, Multimap<EntityAttribute, EntityAttributeModifier>> ATTRIBUTES = new ConcurrentHashMap<>();
    private GemInfusion() {}
    public static Identity identity(String id) {
        if (!id.startsWith("smitherz:t") || id.length() < 13 || id.charAt(11) != '_') return null;
        int tier = id.charAt(10) - '0';
        String family = id.substring(12);
        return tier >= 1 && tier <= 5 && STATS.containsKey(family) ? new Identity(family,tier) : null;
    }
    public static Identity identity(ItemStack stack) {
        return stack.getItem() instanceof Gem ? identity(Registries.ITEM.getId(stack.getItem()).toString()) : null;
    }
    public static double duplicateWeight(int rank) {
        return rank < 0 || rank >= 6 ? 0 : 1.0 / (1 << rank);
    }
    public static double resonance(int count) {
        return count <= 0 ? 1 : 2 - duplicateWeight(Math.min(6, count) - 1);
    }
    // Rank highest tier first, ties by original socket index. Preserve visual slot order.
    public static List<Socket> sockets(List<ItemStack> gems) {
        List<Socket> result = new ArrayList<>(gems.size());
        Identity[] ids = new Identity[gems.size()];
        for (int i=0;i<ids.length;i++) ids[i] = identity(gems.get(i));
        for (int i=0;i<ids.length;i++) {
            Identity id = ids[i];
            int rank = 0;
            if (id != null) for (int j=0;j<ids.length;j++) {
                Identity other = ids[j];
                if (other != null && other.family().equals(id.family())
                        && (other.tier() > id.tier() || other.tier() == id.tier() && j < i)) rank++;
            }
            result.add(new Socket(gems.get(i),id,rank));
        }
        return result;
    }
    private static EntityAttribute resolve(Stat stat) {
        if (stat.attribute().startsWith("@")) {
            try {
                Class<?> type = Class.forName("com.cleannrooster.rpgmana.Rpgmana");
                String[] fields = stat.attribute().equals("@max_mana")
                    ? new String[]{"MAXMANA","MANAMAX","MAX_MANA"} : new String[]{"MANAREGEN"};
                for (String field : fields) {
                    try {
                        Object a = type.getField(field).get(null);
                        if (a instanceof EntityAttribute attribute) return attribute;
                    } catch (NoSuchFieldException ignored) {}
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {}
            return null;
        }
        return Registries.ATTRIBUTE.getOrEmpty(new Identifier(stat.attribute())).orElse(null);
    }
    public static Multimap<EntityAttribute, EntityAttributeModifier> attributes(Identity identity) {
        return ATTRIBUTES.computeIfAbsent(identity, id -> {
            var builder = ImmutableMultimap.<EntityAttribute,EntityAttributeModifier>builder();
            for (Stat stat : STATS.get(id.family())) {
                if (id.tier() < stat.unlock()) continue;
                EntityAttribute attribute = resolve(stat);
                if (attribute == null) continue;
                double value = stat.initial() + (id.tier() - stat.unlock()) * stat.step();
                builder.put(attribute, new GemEntityAttributeModifier(
                    UUID.nameUUIDFromBytes(("cmobs:infusion/"+id.family()+"/"+stat.attribute()).getBytes(StandardCharsets.UTF_8)),
                    attribute.getTranslationKey(),value,stat.operation()));
            }
            return builder.build();
        });
    }
    public static EntityAttributeModifier weightedModifier(Socket socket, EquipmentSlot slot, EntityAttribute attribute, EntityAttributeModifier modifier) {
        UUID id = UUID.nameUUIDFromBytes(("cmobs:socket/"+slot.getName()+"/"+socket.identity().family()+"/"+socket.rank()+"/"+Registries.ATTRIBUTE.getId(attribute)).getBytes(StandardCharsets.UTF_8));
        return new GemEntityAttributeModifier(id, modifier.getName(),modifier.getValue()*socket.weight(),modifier.getOperation());
    }
    public static boolean percentAddition(EntityAttribute attribute) {
        Identifier id = Registries.ATTRIBUTE.getId(attribute);
        if (id == null) return false;
        return switch(id.toString()) {
            case "zenith_attributes:healing_received","zenith_attributes:life_steal","zenith_attributes:crit_damage",
                 "zenith_attributes:crit_chance","zenith_attributes:dodge_chance","zenith_attributes:armor_shred",
                 "cmobs:posture_damage_resistance" -> true;
            default -> false;
        };
    }
    public static String passive(String family) {
        return switch(family) {
            case "ruby" -> "Bloodlust"; case "sapphire" -> "Mana Ward"; case "diamond" -> "Resolve";
            case "emerald" -> "Verdant Growth"; case "citrine" -> "Static"; case "tanzanite" -> "Soulchill";
            case "jade" -> "Focus"; case "amethyst" -> "Shadowflow"; case "topaz" -> "Kindle / Combustion";
            default -> "";
        };
    }
    public static String finisher(String family) {
        return switch(family) {
            case "ruby" -> "War Cry"; case "sapphire" -> "Arcane Surge"; case "diamond" -> "Bulwark";
            case "emerald" -> "Bloom"; case "citrine" -> "Overload"; case "tanzanite" -> "Glacial Shatter";
            case "jade" -> "Deadeye"; case "amethyst" -> "Afterimage"; case "topaz" -> "Flame Wave";
            default -> "";
        };
    }
    public static String finisher(String family,int tier) {
        if (tier>=5) return switch(family) {
            case "ruby" -> "Stampede";
            case "sapphire" -> "Arcane Overload";
            case "diamond" -> "Juggernaut";
            case "emerald" -> "Wildgrowth";
            case "jade" -> "Relentless Hunt";
            case "amethyst" -> "Blur";
            case "citrine" -> "Thunderstorm";
            case "tanzanite" -> "Avalanche";
            case "topaz" -> "Magma Eruption";
            default -> finisher(family);
        };
        return finisher(family);
    }
}
