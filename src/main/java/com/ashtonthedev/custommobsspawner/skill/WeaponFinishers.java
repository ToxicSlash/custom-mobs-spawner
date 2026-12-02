package com.ashtonthedev.custommobsspawner.skill;

import com.ashtonthedev.custommobsspawner.combat.ComboHandler;
import com.ashtonthedev.custommobsspawner.combat.MobPostureHandler;
import com.ashtonthedev.custommobsspawner.combat.PlayerParryHandler;
import com.ashtonthedev.custommobsspawner.effect.ModStatusEffects;
import com.ashtonthedev.custommobsspawner.compat.AmethystRpgManaCompat;
import net.minecraft.registry.Registries;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;
import net.smitherz.util.GemInfusion;
import net.smitherz.util.UpgradeHelper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashMap;

/** Shared release snapshot and cooldown for weapon finishers. Only active casts
 * and outstanding cooldowns are tracked. All access is on the server thread. */
final class WeaponFinishers {
    static final int COOLDOWN_TICKS = 240;
    private static final Map<UUID, Long> COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Snapshot> PENDING = new HashMap<>();
    private static final Map<UUID, Bloom> BLOOMS = new HashMap<>();
    private record Bloom(RegistryKey<World> dimension, long expires, double healing, java.util.Set<UUID> targets, long nextHeal) {}
    record Aspect(String family, int tier, int copies) {
        double resonance() { return GemInfusion.resonance(copies); }
    }
    record Snapshot(Identifier spell, RegistryKey<World> dimension, ItemStack held, int combo, List<Aspect> aspects) {}
    private WeaponFinishers() {}

    static boolean isFinisher(Identifier spell) {
        return "cmobs".equals(spell.getNamespace()) && switch (spell.getPath()) {
            case "sword_finisher", "claymore_finisher", "dagger_finisher" -> true;
            default -> false;
        };
    }

    static boolean ready(ServerPlayerEntity player) {
        Long until = COOLDOWNS.get(player.getUuid());
        return until == null || player.getServer().getTicks() >= until;
    }

    static List<Aspect> aspects(List<GemInfusion.Identity> identities) {
        Map<String, Aspect> grouped = new LinkedHashMap<>();
        for (var id : identities) {
            if (id == null) continue;
            var old = grouped.get(id.family());
            grouped.put(id.family(), new Aspect(id.family(), old == null ? id.tier() : Math.max(old.tier(), id.tier()),
                    old == null ? 1 : Math.min(6, old.copies() + 1)));
        }
        return grouped.values().stream().filter(a -> a.tier() >= 3).toList();
    }

    static Snapshot capture(ServerPlayerEntity player, Identifier spell) {
        var ids = new ArrayList<GemInfusion.Identity>();
        UpgradeHelper.getGemStacks(player.getMainHandStack()).forEach(stack -> {
            if (!stack.isEmpty()) ids.add(GemInfusion.identity(stack));
        });
        return new Snapshot(spell, player.getWorld().getRegistryKey(), player.getMainHandStack(),
                ComboHandler.getCombo(player), aspects(ids));
    }

    static void started(ServerPlayerEntity player, Snapshot snapshot) {
        PENDING.put(player.getUuid(), snapshot);
        COOLDOWNS.put(player.getUuid(), (long) player.getServer().getTicks() + COOLDOWN_TICKS);
    }

    static boolean valid(ServerPlayerEntity player, Identifier spell) {
        Snapshot state = PENDING.get(player.getUuid());
        return state != null && state.spell().equals(spell) && player.isAlive()
                && state.dimension().equals(player.getWorld().getRegistryKey())
                && state.held() == player.getMainHandStack();
    }

    static void cancel(UUID player) { PENDING.remove(player); BLOOMS.remove(player); }
    static void clearPending() { PENDING.clear(); BLOOMS.clear(); }

    static void tick(MinecraftServer server) {
        if (server.getTicks() % 20 != 0) return;
        COOLDOWNS.entrySet().removeIf(e -> e.getValue() <= server.getTicks());
        BLOOMS.entrySet().removeIf(e -> {
            var player = server.getPlayerManager().getPlayer(e.getKey());
            return player == null || !player.isAlive() || e.getValue().expires() <= server.getTicks()
                || !e.getValue().dimension().equals(player.getWorld().getRegistryKey());
        });
        PENDING.entrySet().removeIf(e -> {
            var player = server.getPlayerManager().getPlayer(e.getKey());
            return player == null || !valid(player,e.getValue().spell());
        });
    }

    static void release(ServerPlayerEntity player, Identifier spell) {
        if (!valid(player,spell)) { cancel(player.getUuid()); return; }
        Snapshot snapshot = PENDING.remove(player.getUuid());
        if (snapshot.aspects().isEmpty()) return;
        for (Aspect aspect : snapshot.aspects()) {
            switch (aspect.family()) {
                case "ruby" -> warCry(player,snapshot.combo(),aspect.resonance());
                case "diamond" -> bulwark(player,snapshot.combo(),aspect.resonance());
                case "sapphire" -> arcaneSurge(player,snapshot.combo(),aspect.resonance());
                case "emerald" -> bloom(player,snapshot.combo(),aspect.resonance());
                case "tanzanite" -> glacialShatter(player,snapshot.combo(),aspect.resonance());
                default -> { /* Remaining families are added independently. */ }
            }
        }
    }

    private static int duration(int combo, double resonance) {
        // 3–8 seconds, always shorter than the shared twelve-second cooldown.
        return Math.min(160, Math.round((float)((60 + Math.min(15, Math.max(0,combo))*4)*resonance)));
    }

    private static void warCry(ServerPlayerEntity player, int combo, double resonance) {
        ServerWorld world = player.getServerWorld();
        int ticks = duration(combo,resonance);
        double radius = 4 + Math.min(15, Math.max(0,combo))*.10;
        // One bounded query on release, hostile or currently attacking the owner.
        var enemies = world.getEntitiesByClass(MobEntity.class, player.getBoundingBox().expand(radius),
            mob -> mob.isAlive() && (mob instanceof HostileEntity || mob.getTarget() == player)
                && !player.isTeammate(mob) && mob.squaredDistanceTo(player) <= radius*radius);
        enemies.sort(java.util.Comparator.comparingDouble(player::squaredDistanceTo));
        int count = 0;
        for (MobEntity enemy : enemies) {
            if (count++ >= 12) break;
            enemy.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS,ticks,0),player);
            MobPostureHandler.applySkillPostureDamage(enemy, (15 + Math.min(15, Math.max(0,combo))*2)*resonance,true);
        }
        world.spawnParticles(ParticleTypes.ANGRY_VILLAGER,player.getX(),player.getY()+1,player.getZ(),12,.8,.5,.8,.02);
    }

    private static void bulwark(ServerPlayerEntity player, int combo, double resonance) {
        int ticks = duration(combo,resonance);
        PlayerParryHandler.restoreSkillPosture(player,(25 + Math.min(15, Math.max(0,combo))*3)*resonance);
        int level = Math.min(2, Math.max(0, (int)((Math.min(15, Math.max(0,combo))*resonance)/10)));
        player.addStatusEffect(new StatusEffectInstance(StatusEffects.ABSORPTION,ticks,level));
        player.getServerWorld().spawnParticles(ParticleTypes.ENCHANT,player.getX(),player.getY()+1,player.getZ(),20,.6,.7,.6,.1);
    }

    private static List<MobEntity> enemies(ServerPlayerEntity player, double radius) {
        var list = player.getServerWorld().getEntitiesByClass(MobEntity.class, player.getBoundingBox().expand(radius),
            mob -> mob.isAlive() && (mob instanceof HostileEntity || mob.getTarget() == player)
                && !player.isTeammate(mob) && mob.squaredDistanceTo(player) <= radius*radius);
        list.sort(java.util.Comparator.comparingDouble(player::squaredDistanceTo));
        return list.subList(0,Math.min(12,list.size()));
    }

    private static void arcaneSurge(ServerPlayerEntity player, int combo, double resonance) {
        int ticks = duration(combo,resonance);
        if (FabricLoader.getInstance().isModLoaded("rpgmana")) {
            AmethystRpgManaCompat.restoreMana(player,(int)Math.round((10 + Math.min(15,Math.max(0,combo))*2)*resonance));
        }
        // Use the existing Mana Ward effect and its optional attribute providers.
        // Actual immediate refill of the external ward resource needs provider verification.
        player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.MANA_WARD,ticks,
            Math.min(2,Math.max(0,combo)/5)));
        player.getServerWorld().spawnParticles(ParticleTypes.ENCHANT,player.getX(),player.getY()+1,player.getZ(),18,.6,.7,.6,.08);
    }

    private static void bloom(ServerPlayerEntity player, int combo, double resonance) {
        int ticks = duration(combo,resonance);
        var targets = new java.util.HashSet<UUID>();
        for (MobEntity mob : enemies(player,4 + Math.min(15,Math.max(0,combo))*.1)) {
            // Bounded strong slow instead of forcing boss navigation or teleporting entities.
            mob.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,Math.min(80,ticks),2),player);
            targets.add(mob.getUuid());
        }
        if (!targets.isEmpty()) BLOOMS.put(player.getUuid(),new Bloom(player.getWorld().getRegistryKey(),
            (long)player.getServer().getTicks()+Math.min(80,ticks),Math.min(6,(1+Math.max(0,combo)*.15)*resonance),java.util.Set.copyOf(targets),0));
        player.getServerWorld().spawnParticles(ParticleTypes.HAPPY_VILLAGER,player.getX(),player.getY()+1,player.getZ(),18,.8,.5,.8,.04);
    }

    /** Only actual ordinary attack/impact callbacks enter here; one heal per ten ticks. */
    static void onDirectHit(ServerPlayerEntity player, LivingEntity target) {
        if (BLOOMS.isEmpty()) return;
        Bloom bloom = BLOOMS.get(player.getUuid());
        long now = player.getServer().getTicks();
        if (bloom == null || now >= bloom.expires() || now < bloom.nextHeal()
                || !bloom.dimension().equals(player.getWorld().getRegistryKey())
                || !bloom.targets().contains(target.getUuid()) || player.getHealth() >= player.getMaxHealth()) return;
        player.heal((float)bloom.healing());
        BLOOMS.put(player.getUuid(),new Bloom(bloom.dimension(),bloom.expires(),bloom.healing(),bloom.targets(),now+10));
    }

    private static void glacialShatter(ServerPlayerEntity player,int combo,double resonance) {
        int ticks = duration(combo,resonance);
        var frozen = Registries.STATUS_EFFECT.getOrEmpty(new Identifier("more_rpg_classes","frozen_solid")).orElse(null);
        for (MobEntity mob : enemies(player,4+Math.min(15,Math.max(0,combo))*.1)) {
            var chill = mob.getStatusEffect(ModStatusEffects.SOULCHILL);
            boolean isFrozen = frozen != null && mob.hasStatusEffect(frozen);
            if (chill == null && !isFrozen) continue;
            int stacks = chill == null ? 1 : chill.getAmplifier()+1;
            mob.removeStatusEffect(ModStatusEffects.SOULCHILL);
            if (isFrozen) mob.removeStatusEffect(frozen);
            float damage = (float)Math.min(30,(3+stacks*2+Math.min(15,Math.max(0,combo))*.5)*resonance);
            mob.damage(player.getDamageSources().playerAttack(player),damage);
            if (mob.isAlive()) mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.VULNERABLE,Math.min(80,ticks),0),player);
            player.getServerWorld().spawnParticles(ParticleTypes.SNOWFLAKE,mob.getX(),mob.getY()+.8,mob.getZ(),8,.4,.4,.4,.06);
        }
    }
}
