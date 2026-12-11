package com.ashtonthedev.custommobsspawner.skill;

import com.ashtonthedev.custommobsspawner.combat.ComboHandler;
import com.ashtonthedev.custommobsspawner.combat.MobPostureHandler;
import com.ashtonthedev.custommobsspawner.combat.ModEntityTypeTags;
import com.ashtonthedev.custommobsspawner.combat.PlayerParryHandler;
import com.ashtonthedev.custommobsspawner.effect.ModStatusEffects;
import com.ashtonthedev.custommobsspawner.compat.AmethystRpgManaCompat;
import com.ashtonthedev.custommobsspawner.compat.CombatAllies;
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
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Box;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.spell_engine.api.spell.SpellInfo;
import net.spell_engine.internals.SpellRegistry;
import net.spell_engine.internals.SpellHelper;
import net.spell_power.api.SpellPower;
import com.ashtonthedev.custommobsspawner.combat.SpellComboHandler;

/** Shared release snapshot and cooldown for weapon finishers. Only active casts
 * and outstanding cooldowns are tracked. All access is on the server thread. */
public final class WeaponFinishers {
    static final int COOLDOWN_TICKS = 240;
    private static final Map<UUID, Long> COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Snapshot> PENDING = new HashMap<>();
    private static final Map<UUID, Bloom> BLOOMS = new HashMap<>();
    private static final Map<UUID, Mark> MARKS = new HashMap<>();
    private static final Map<PulseKey, Pulse> PULSES = new HashMap<>();
    private static final Map<UUID, Evolution> EVOLUTIONS = new HashMap<>();
    private static final Map<UUID, Echo> ECHOES = new HashMap<>();
    private static final Map<UUID,List<MagmaBomb>> BOMBS = new HashMap<>();
    private record MagmaBomb(RegistryKey<World> dimension,Vec3d origin,Vec3d landing,long launched,long lands,double strength) {}
    private record Empowerment(long expires,long ceiling,double resonance) {}
    private static final class Evolution {
        final RegistryKey<World> dimension;
        final Map<String,Empowerment> families = new HashMap<>();
        long stampedeNext, arcaneNext, blurNext, huntNext;
        int arcaneCharges, huntHits;
        double storedForce;
        Evolution(RegistryKey<World> dimension) { this.dimension=dimension; }
    }
    private record Echo(RegistryKey<World> dimension,UUID target,Identifier spell,long executeAt,double strength,float healing) {}
    private static final Identifier LIGHTNING = new Identifier("cmobs","gem_storm_impact");
    private static final Identifier FLAME = new Identifier("cmobs","gem_flame_wave");
    private static final Identifier FROST = new Identifier("cmobs","gem_glacial_shatter");
    private record Mark(RegistryKey<World> dimension, UUID target, long expires, float bonus, float penetration) {}
    private record PulseKey(UUID owner, String family) {}
    private record Pulse(RegistryKey<World> dimension, Vec3d center, long expires, long next,
                         int interval, double radius, double strength, int targets) {}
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

    static void cancelPending(UUID player) { PENDING.remove(player); }
    static void cancel(UUID player) {
        PENDING.remove(player);
        EVOLUTIONS.remove(player);
        ECHOES.remove(player);
        BOMBS.remove(player);
        BLOOMS.remove(player);
        MARKS.remove(player);
        PULSES.keySet().removeIf(key -> key.owner().equals(player));
    }
    public static void disconnected(UUID player) { cancel(player); }
    static void clearPending() { PENDING.clear(); BLOOMS.clear(); MARKS.clear(); PULSES.clear(); EVOLUTIONS.clear(); ECHOES.clear(); BOMBS.clear(); }
    public static void stopped() { clearPending(); COOLDOWNS.clear(); }

    static void tick(MinecraftServer server) {
        if (!PULSES.isEmpty()) tickPulses(server);
        if (!ECHOES.isEmpty()) tickEchoes(server);
        if (!BOMBS.isEmpty()) tickBombs(server);
        if (server.getTicks() % 20 != 0) return;
        EVOLUTIONS.entrySet().removeIf(e -> {
            var player = server.getPlayerManager().getPlayer(e.getKey());
            if (player==null || !player.isAlive() || !e.getValue().dimension.equals(player.getWorld().getRegistryKey())) return true;
            e.getValue().families.values().removeIf(f -> f.expires()<=server.getTicks());
            return e.getValue().families.isEmpty();
        });
        MARKS.entrySet().removeIf(e -> {
            var player = server.getPlayerManager().getPlayer(e.getKey());
            return player == null || !player.isAlive() || e.getValue().expires() <= server.getTicks()
                || !e.getValue().dimension().equals(player.getWorld().getRegistryKey());
        });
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
        if (!valid(player,spell)) { cancelPending(player.getUuid()); return; }
        Snapshot snapshot = PENDING.remove(player.getUuid());
        if (snapshot.aspects().isEmpty()) return;
        for (Aspect aspect : snapshot.aspects()) {
            if (aspect.tier()>=5 && switch(aspect.family()) {
                case "ruby","sapphire","diamond","emerald","jade","amethyst" -> true;
                default -> false;
            }) empower(player,aspect,snapshot.combo());
            switch (aspect.family()) {
                case "ruby" -> warCry(player,snapshot.combo(),aspect.resonance());
                case "diamond" -> bulwark(player,snapshot.combo(),aspect.resonance());
                case "sapphire" -> arcaneSurge(player,snapshot.combo(),aspect.resonance());
                case "emerald" -> bloom(player,snapshot.combo(),aspect.resonance());
                case "tanzanite" -> glacialShatter(player,snapshot.combo(),aspect.resonance(),aspect.tier()>=5);
                case "citrine" -> overload(player,snapshot.combo(),aspect.resonance(),aspect.tier()>=5);
                case "jade" -> deadeye(player,snapshot.combo(),aspect.resonance());
                case "amethyst" -> {
                    afterimage(player,snapshot.combo(),aspect.resonance());
                    if (aspect.tier()>=5) player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.SHADOWPHASE,duration(snapshot.combo(),aspect.resonance()),0));
                }
                case "topaz" -> {
                    flameWave(player,snapshot.combo(),aspect.resonance());
                    if (aspect.tier()>=5) magmaEruption(player,snapshot.combo(),aspect.resonance());
                }
                default -> { }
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
        for (MobEntity enemy : enemies(player,radius)) {
            enemy.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS,ticks,0),player);
            enemy.addStatusEffect(new StatusEffectInstance(ModStatusEffects.WAR_CRY,ticks,Math.min(2,(int)Math.floor((resonance-1)*2))),player);
            MobPostureHandler.applySkillPostureDamage(enemy,(15 + Math.min(15,Math.max(0,combo))*2)*resonance,false);
        }
        player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.RUBY_SURGE,ticks,Math.min(2,Math.max(0,combo)/6)));
        world.spawnParticles(ParticleTypes.ANGRY_VILLAGER,player.getX(),player.getY()+1,player.getZ(),12,.8,.5,.8,.02);
    }

    private static void bulwark(ServerPlayerEntity player, int combo, double resonance) {
        int ticks = duration(combo,resonance);
        PlayerParryHandler.restoreSkillPosture(player,(25 + Math.min(15, Math.max(0,combo))*3)*resonance);
        int level = Math.min(2, Math.max(0, (int)((Math.min(15, Math.max(0,combo))*resonance)/10)));
        player.addStatusEffect(new StatusEffectInstance(StatusEffects.ABSORPTION,ticks,level));
        player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.BULWARK,ticks,level));
        player.getServerWorld().spawnParticles(ParticleTypes.ENCHANT,player.getX(),player.getY()+1,player.getZ(),20,.6,.7,.6,.1);
    }

    private static List<MobEntity> enemies(ServerPlayerEntity player, double radius) {
        return enemies(player,player.getPos(),radius,12);
    }

    private static List<MobEntity> enemies(ServerPlayerEntity player,Vec3d center,double radius,int max) {
        var list = player.getServerWorld().getEntitiesByClass(MobEntity.class,
            new Box(center.add(-radius,-radius,-radius),center.add(radius,radius,radius)),
            mob -> mob.isAlive() && (mob instanceof HostileEntity || mob.getTarget() == player)
                && !CombatAllies.allied(player,mob) && mob.getPos().squaredDistanceTo(center) <= radius*radius);
        list.sort(java.util.Comparator.comparingDouble(mob -> mob.getPos().squaredDistanceTo(center)));
        return list.subList(0,Math.min(max,list.size()));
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
        player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.ARCANE_SURGE,ticks,Math.min(2,Math.max(0,combo)/6)));
        player.getServerWorld().spawnParticles(ParticleTypes.ENCHANT,player.getX(),player.getY()+1,player.getZ(),18,.6,.7,.6,.08);
    }

    private static void bloom(ServerPlayerEntity player, int combo, double resonance) {
        int ticks = duration(combo,resonance);
        var targets = new java.util.HashSet<UUID>();
        for (MobEntity mob : enemies(player,4 + Math.min(15,Math.max(0,combo))*.1)) {
            if (!mob.getType().isIn(ModEntityTypeTags.NO_STUN)) {
                mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.ENTANGLED,Math.min(60,ticks),0),player);
                mob.getNavigation().stop();
            } else {
                // Control-immune bosses remain eligible for the healing mark but are not rooted.
                mob.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,Math.min(40,ticks),0),player);
            }
            targets.add(mob.getUuid());
        }
        if (!targets.isEmpty()) BLOOMS.put(player.getUuid(),new Bloom(player.getWorld().getRegistryKey(),
            (long)player.getServer().getTicks()+Math.min(active(player,"emerald")!=null?140:80,ticks),Math.min(6,(1+Math.max(0,combo)*.15)*resonance),java.util.Set.copyOf(targets),0));
        player.getServerWorld().spawnParticles(ParticleTypes.HAPPY_VILLAGER,player.getX(),player.getY()+1,player.getZ(),18,.8,.5,.8,.04);
    }

    /** Only actual ordinary attack/impact callbacks enter here; one heal per ten ticks. */
    static void onDirectHit(ServerPlayerEntity player, LivingEntity target) {
        if (BLOOMS.isEmpty()) return;
        Bloom bloom = BLOOMS.get(player.getUuid());
        long now = player.getServer().getTicks();
        if (bloom == null || now >= bloom.expires() || now < bloom.nextHeal()
                || !bloom.dimension().equals(player.getWorld().getRegistryKey())
                || !bloom.targets().contains(target.getUuid()) || CombatAllies.allied(player,target)) return;
        // Reserve the cooldown before healing: callbacks cannot re-enter the same proc.
        java.util.Set<UUID> marked = bloom.targets();
        if (active(player,"emerald")!=null && target instanceof MobEntity mob && marked.size()<12) {
            var spread = new java.util.HashSet<>(marked);
            for (MobEntity candidate : enemies(player,mob.getPos(),3,4)) {
                if (spread.size()>=12) break;
                if (!spread.add(candidate.getUuid())) continue;
                if (!candidate.getType().isIn(ModEntityTypeTags.NO_STUN))
                    candidate.addStatusEffect(new StatusEffectInstance(ModStatusEffects.ENTANGLED,30,0),player);
                else candidate.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,30,0),player);
                break;
            }
            marked = java.util.Set.copyOf(spread);
        }
        BLOOMS.put(player.getUuid(),new Bloom(bloom.dimension(),bloom.expires(),bloom.healing(),marked,now+10));
        healBloomAllies(player,(float)bloom.healing());
    }

    /** Heal self plus up to three injured allied players, with a shared bounded
     * ally budget. Recheck team membership on each heal, not at cast time. */
    public static void healBloomAllies(ServerPlayerEntity player,float amount) {
        if (!Float.isFinite(amount) || amount<=0 || !player.isAlive()) return;
        healRecipient(player,amount,active(player,"emerald")!=null);
        var allies = player.getServerWorld().getEntitiesByClass(ServerPlayerEntity.class,
            player.getBoundingBox().expand(8),other -> other != player && other.isAlive()
                && other.squaredDistanceTo(player)<=64 && (other.getHealth()<other.getMaxHealth() || (active(player,"emerald")!=null && other.getAbsorptionAmount()<4))
                && CombatAllies.allied(player,other));
        allies.sort(java.util.Comparator.comparingDouble(other -> other.getHealth()/other.getMaxHealth()));
        int remaining = Math.min(3,allies.size());
        float budget = amount;
        for (int n=0;n<Math.min(3,allies.size());n++) {
            var ally = allies.get(n);
            float capacity = ally.getMaxHealth()-ally.getHealth() + (active(player,"emerald")!=null ? Math.max(0,4-ally.getAbsorptionAmount()) : 0);
            float share = Math.min(capacity,budget/remaining--);
            if (share<=0) continue;
            healRecipient(ally,share,active(player,"emerald")!=null);
            budget -= share;
            ally.getServerWorld().spawnParticles(ParticleTypes.HAPPY_VILLAGER,
                ally.getX(),ally.getY()+.8,ally.getZ(),3,.25,.3,.25,.02);
        }
    }

    private static void glacialShatter(ServerPlayerEntity player,int combo,double resonance,boolean evolved) {
        int ticks = duration(combo,resonance);
        var frozen = Registries.STATUS_EFFECT.getOrEmpty(new Identifier("more_rpg_classes","frozen_solid")).orElse(null);
        var candidates = enemies(player,4+Math.min(15,Math.max(0,combo))*.1);
        var shattered = new ArrayList<MobEntity>();
        for (MobEntity mob : candidates) {
            var chill = mob.getStatusEffect(ModStatusEffects.SOULCHILL);
            boolean isFrozen = frozen != null && mob.hasStatusEffect(frozen);
            if (chill == null && !isFrozen) continue;
            int stacks = chill == null ? 1 : chill.getAmplifier()+1;
            mob.removeStatusEffect(ModStatusEffects.SOULCHILL);
            if (isFrozen) mob.removeStatusEffect(frozen);
            boolean immune = mob.getType().isIn(ModEntityTypeTags.NO_STUN);
            spellImpact(player,mob,FROST,Math.min(3,(.65+stacks*.2+Math.min(15,Math.max(0,combo))*.045)*resonance));
            if (mob.isAlive()) {
                mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.VULNERABLE,Math.min(80,ticks),0),player);
                if (isFrozen && !immune) {
                    CustomSkillRegistry.cancelFor(mob);
                    CustomSkillRegistry.applyGlobalCooldown(mob,20);
                    mob.getNavigation().stop();
                }
            }
            shattered.add(mob);
            player.getServerWorld().spawnParticles(ParticleTypes.SNOWFLAKE,mob.getX(),mob.getY()+.8,mob.getZ(),8,.4,.4,.4,.06);
        }
        if (!evolved || shattered.isEmpty()) return;
        // Avalanche propagates once to nearby survivors, never recursively re-shattering in the same cast.
        for (MobEntity target : candidates) {
            if (!target.isAlive() || shattered.contains(target)) continue;
            if (shattered.stream().noneMatch(source -> source.squaredDistanceTo(target)<=16)) continue;
            target.addStatusEffect(new StatusEffectInstance(ModStatusEffects.SOULCHILL,Math.min(100,ticks),2),player);
            if (frozen != null && !target.getType().isIn(ModEntityTypeTags.NO_STUN))
                target.addStatusEffect(new StatusEffectInstance(frozen,30,0),player);
            else target.addStatusEffect(new StatusEffectInstance(ModStatusEffects.VULNERABLE,Math.min(60,ticks),0),player);
        }
    }

    private static void overload(ServerPlayerEntity player,int combo,double resonance,boolean evolved) {
        int steps = Math.min(15,Math.max(0,combo));
        long now = player.getServer().getTicks();
        // Same family cannot run two separate storms; Tier V replaces the Tier III pulse.
        PULSES.remove(new PulseKey(player.getUuid(),evolved?"citrine":"thunderstorm"));
        PULSES.put(new PulseKey(player.getUuid(),evolved?"thunderstorm":"citrine"),
            new Pulse(player.getWorld().getRegistryKey(),null,
                now+duration(combo,resonance),now,evolved?Math.max(10,18-steps/3-(int)((resonance-1)*3)):20,
                Math.min(9,4+steps*.1+(evolved?1.5:0)+(resonance-1)),
                Math.min(1.8,(.65+steps*.035)*(1+(resonance-1)*.25)),
                Math.min(evolved?8:6,2+(int)Math.floor((1+steps/6.0)*resonance)+(evolved?2:0))));
    }

    private static void magmaEruption(ServerPlayerEntity player,int combo,double resonance) {
        int steps = Math.min(15,Math.max(0,combo));
        long now = player.getServer().getTicks();
        PULSES.put(new PulseKey(player.getUuid(),"topaz"),new Pulse(player.getWorld().getRegistryKey(),null,
            now+duration(combo,resonance),now,20,Math.min(8,5+steps*.12),
            Math.min(2,(.75+steps*.045)*resonance),Math.min(5,2+(int)Math.floor(steps/6.0*resonance))));
    }

    private static void afterimage(ServerPlayerEntity player,int combo,double resonance) {
        int steps = Math.min(15,Math.max(0,combo));
        long now = player.getServer().getTicks();
        PULSES.put(new PulseKey(player.getUuid(),"amethyst"),new Pulse(player.getWorld().getRegistryKey(),player.getPos(),
            now+Math.min(100,duration(combo,resonance)),now,10,
            Math.min(4,2+steps*.08*resonance),
            Math.min(15,player.getAttributeValue(EntityAttributes.GENERIC_ATTACK_DAMAGE)*(.30+steps*.02)*resonance),6));
    }

    private static void tickPulses(MinecraftServer server) {
        long now = server.getTicks();
        var iterator = PULSES.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Pulse pulse = entry.getValue();
            if (now >= pulse.expires()) { iterator.remove(); continue; }
            if (now < pulse.next()) continue;
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(entry.getKey().owner());
            if (player == null || !player.isAlive() || !pulse.dimension().equals(player.getWorld().getRegistryKey())) {
                iterator.remove(); continue;
            }
            Vec3d center = pulse.center() == null ? player.getPos() : pulse.center();
            var world = player.getServerWorld();
            // Do not request unloaded chunks for stationary effects.
            if (!world.isChunkLoaded(net.minecraft.util.math.BlockPos.ofFloored(center))) {
                iterator.remove(); continue;
            }
            SpellComboHandler.beginComboGainSuppression();
            try {
                var targets = enemies(player,center,pulse.radius(),pulse.targets());
                if (entry.getKey().family().equals("citrine")) {
                    radialOverload(player,pulse,targets);
                } else if (entry.getKey().family().equals("thunderstorm")) {
                    thunderstorm(player,pulse,targets);
                } else if (entry.getKey().family().equals("topaz")) {
                    launchBombs(player,pulse,targets,now);
                } else {
                    world.spawnParticles(ParticleTypes.SWEEP_ATTACK,center.x,center.y+.9,center.z,4,pulse.radius()*.4,.15,pulse.radius()*.4,0);
                    for (MobEntity mob : targets) mob.damage(player.getDamageSources().playerAttack(player),(float)pulse.strength());
                }
            } finally { SpellComboHandler.endComboGainSuppression(); }
            entry.setValue(new Pulse(pulse.dimension(),pulse.center(),pulse.expires(),now+pulse.interval(),pulse.interval(),pulse.radius(),pulse.strength(),pulse.targets()));
        }
    }



    /** A lightweight ballistic visual, fixed landing location and delayed area impact.
     * No extra entity registration, item drops, vanilla explosions or forced chunk loads. */
    private static void launchBombs(ServerPlayerEntity player,Pulse pulse,List<MobEntity> targets,long now) {
        if(targets.isEmpty()) return;
        var bombs=BOMBS.computeIfAbsent(player.getUuid(),id->new ArrayList<>());
        Vec3d origin=player.getPos().add(0,1,0);
        int count=0;
        for(MobEntity mob:targets) {
            if(count>=Math.min(3,pulse.targets()) || bombs.size()>=6) break;
            if(!mob.isAlive()) continue;
            Vec3d landing=mob.getPos().add(0,.3,0);
            if(!player.getServerWorld().isChunkLoaded(net.minecraft.util.math.BlockPos.ofFloored(landing))) continue;
            bombs.add(new MagmaBomb(player.getWorld().getRegistryKey(),origin,landing,now,now+12,pulse.strength()));
            count++;
        }
        if(bombs.isEmpty()) BOMBS.remove(player.getUuid());
    }

    private static void tickBombs(MinecraftServer server) {
        long now=server.getTicks();
        if(now%3!=0) return;
        // Remove/advance records before performing damage callbacks.
        var due=new ArrayList<Map.Entry<ServerPlayerEntity,MagmaBomb>>();
        var iterator=BOMBS.entrySet().iterator();
        while(iterator.hasNext()) {
            var entry=iterator.next();
            var player=server.getPlayerManager().getPlayer(entry.getKey());
            if(player==null || !player.isAlive()){iterator.remove();continue;}
            var world=player.getServerWorld();
            var bombs=entry.getValue().iterator();
            while(bombs.hasNext()) {
                MagmaBomb bomb=bombs.next();
                if(!bomb.dimension().equals(world.getRegistryKey())
                    || !world.isChunkLoaded(net.minecraft.util.math.BlockPos.ofFloored(bomb.landing()))) {
                    bombs.remove();continue;
                }
                if(now>=bomb.lands()) {
                    due.add(Map.entry(player,bomb));bombs.remove();continue;
                }
                double t=Math.max(0,Math.min(1,(now-bomb.launched())/12.0));
                Vec3d pos=bomb.origin().lerp(bomb.landing(),t).add(0,8*t*(1-t),0);
                if(world.isChunkLoaded(net.minecraft.util.math.BlockPos.ofFloored(pos)))
                    world.spawnParticles(ParticleTypes.FLAME,pos.x,pos.y,pos.z,4,.1,.1,.1,.015);
            }
            if(entry.getValue().isEmpty()) iterator.remove();
        }
        for(var hit:due) {
            var player=hit.getKey();
            var bomb=hit.getValue();
            if(!player.isAlive() || !bomb.dimension().equals(player.getWorld().getRegistryKey())) continue;
            var world=player.getServerWorld();
            Vec3d at=bomb.landing();
            world.spawnParticles(ParticleTypes.LAVA,at.x,at.y,at.z,8,.45,.25,.45,.04);
            world.spawnParticles(ParticleTypes.FLAME,at.x,at.y,at.z,12,.55,.35,.55,.07);
            boolean damaged=false;
            SpellComboHandler.beginComboGainSuppression();
            try {
                for(MobEntity mob:enemies(player,at,2.25,4)) {
                    if(!mob.isAlive()) continue;
                    damaged |= spellImpact(player,mob,FLAME,bomb.strength());
                    if(mob.isAlive()) mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.COMBUSTION,40,2),player);
                }
            } finally {SpellComboHandler.endComboGainSuppression();}
            if(damaged) {
                var kindle=player.getStatusEffect(ModStatusEffects.KINDLE);
                int amp=kindle==null?0:Math.min(3,kindle.getAmplifier()+1);
                player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.KINDLE,80,amp));
            }
        }
    }

    /** Tier III: a radial shock pulse, not the passive's target-to-target beam. */
    private static void radialOverload(ServerPlayerEntity player,Pulse pulse,List<MobEntity> targets) {
        ServerWorld world=player.getServerWorld();
        Vec3d center=player.getPos();
        // Two concentric rings, a bounded number of particle packets per pulse.
        for (int i=0;i<12;i++) {
            double angle=i*Math.PI/6;
            double radius=(i%2==0 ? .48 : .95)*pulse.radius();
            world.spawnParticles(ParticleTypes.ELECTRIC_SPARK,center.x+Math.cos(angle)*radius,
                center.y+.45,center.z+Math.sin(angle)*radius,2,.15,.1,.15,.06);
        }
        for (MobEntity mob:targets) {
            if (!mob.isAlive()) continue;
            spellImpact(player,mob,LIGHTNING,pulse.strength());
            if (mob.isAlive()) mob.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,25,0),player);
        }
        world.playSound(null,player.getX(),player.getY(),player.getZ(),net.minecraft.sound.SoundEvents.BLOCK_AMETHYST_BLOCK_CHIME,
            net.minecraft.sound.SoundCategory.PLAYERS,.4f,.65f);
    }

    /** Tier V: mobile smoke cloud and vertical spell lightning. No vanilla lightning
     * entities, ignition, mob conversion, extra strikes, or global sky flashes. */
    private static void thunderstorm(ServerPlayerEntity player,Pulse pulse,List<MobEntity> targets) {
        ServerWorld world=player.getServerWorld();
        Vec3d center=player.getPos();
        // Emit even with no hostile targets: the storm visibly follows its owner.
        world.spawnParticles(ParticleTypes.LARGE_SMOKE,center.x,center.y+1.1,center.z,9,.9,.55,.9,.025);
        world.spawnParticles(ParticleTypes.SMOKE,center.x,center.y+.65,center.z,10,1.25,.45,1.25,.025);
        world.spawnParticles(ParticleTypes.ELECTRIC_SPARK,center.x,center.y+1.15,center.z,5,1.1,.55,1.1,.04);

        // The existing target budget includes both vertical strikes and chain hits.
        // At most one strike per target per pulse, with chains restricted to local neighbours.
        int primaryLimit=Math.min(4,Math.max(1,(pulse.targets()+1)/2));
        var hit=new java.util.HashSet<UUID>();
        int primary=0;
        for (MobEntity mob:targets) {
            if (primary>=primaryLimit || hit.size()>=pulse.targets()) break;
            if (!mob.isAlive() || !hit.add(mob.getUuid())) continue;
            primary++;
            Vec3d at=mob.getPos().add(0,mob.getHeight()*.55,0);
            // Jagged bright particle bolt from above. Spell Engine owns the actual damage.
            Vec3d top=at.add(0,Math.min(5,3+pulse.radius()*.2),0);
            for(int i=0;i<=6;i++) {
                Vec3d pos=top.lerp(at,i/6.0);
                double jitter=(i==0||i==6)?0:.14;
                world.spawnParticles(ParticleTypes.ELECTRIC_SPARK,pos.x,pos.y,pos.z,3,jitter,.09,jitter,.015);
            }
            world.spawnParticles(ParticleTypes.FLASH,at.x,at.y,at.z,1,0,0,0,0);
            spellImpact(player,mob,LIGHTNING,pulse.strength());
            if(mob.isAlive()) mob.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,25,0),player);
            if(hit.size()>=pulse.targets()) continue;
            MobEntity chain=null;
            double best=3.5*3.5;
            for(MobEntity other:targets) {
                if(!other.isAlive() || hit.contains(other.getUuid())) continue;
                double distance=mob.squaredDistanceTo(other);
                if(distance<best){best=distance;chain=other;}
            }
            if(chain!=null && hit.add(chain.getUuid())) {
                Vec3d end=chain.getPos().add(0,chain.getHeight()*.55,0);
                for(int i=1;i<=4;i++) {
                    Vec3d pos=at.lerp(end,i/4.0);
                    world.spawnParticles(ParticleTypes.ELECTRIC_SPARK,pos.x,pos.y,pos.z,2,.05,.05,.05,.02);
                }
                spellImpact(player,chain,LIGHTNING,pulse.strength()*.65);
                if(chain.isAlive()) chain.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS,25,0),player);
            }
        }
        if(primary>0) world.playSound(null,player.getX(),player.getY(),player.getZ(),
            net.minecraft.sound.SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT,net.minecraft.sound.SoundCategory.PLAYERS,.35f,1.15f);
    }

    private static void deadeye(ServerPlayerEntity player,int combo,double resonance) {
        int steps = Math.min(15,Math.max(0,combo));
        Vec3d look = player.getRotationVec(1).normalize();
        Vec3d eye = player.getEyePos();
        // Priority target must be in front, visible and hostile.
        MobEntity best = null;
        double bestDot = .78;
        for (MobEntity mob : enemies(player,16)) {
            double dot = mob.getEyePos().subtract(eye).normalize().dotProduct(look);
            if (dot > bestDot && player.canSee(mob)) { best = mob; bestDot = dot; }
        }
        if (best == null) return;
        MARKS.put(player.getUuid(),new Mark(player.getWorld().getRegistryKey(),best.getUuid(),
            (long)player.getServer().getTicks()+duration(combo,resonance),
            (float)Math.min(.65,(.12+steps*.015)*resonance),(float)Math.min(.45,(.10+steps*.01)*resonance)));
        player.getServerWorld().spawnParticles(ParticleTypes.CRIT,best.getX(),best.getY()+best.getHeight(),best.getZ(),12,.35,.25,.35,.05);
    }

    /** Modify the real arrow damage, without a second damage event or global vulnerability. */
    private static Mark activeMark(LivingEntity target,DamageSource source) {
        if (MARKS.isEmpty() || target.getWorld().isClient() || SpellComboHandler.isComboGainSuppressed()
            || !(source.getSource() instanceof PersistentProjectileEntity projectile)
            || !(projectile.getOwner() instanceof ServerPlayerEntity owner)) return null;
        Mark mark = MARKS.get(owner.getUuid());
        if (mark == null || !owner.isAlive() || owner.getServer().getTicks() >= mark.expires()
            || !mark.dimension().equals(target.getWorld().getRegistryKey()) || !mark.dimension().equals(owner.getWorld().getRegistryKey())
            || !target.getUuid().equals(mark.target()) || CombatAllies.allied(owner,target)) return null;
        return mark;
    }

    public static float rangedMarkDamage(LivingEntity target,DamageSource source,float amount) {
        if (amount<=0) return amount;
        Mark mark = activeMark(target,source);
        if (mark==null) return amount;
        var owner = (ServerPlayerEntity)((PersistentProjectileEntity)source.getSource()).getOwner();
        Evolution state = active(owner,"jade");
        return amount*(1+mark.bonus()+(state==null?0f:Math.min(.25f,state.huntHits*.05f)));
    }

    /** Per-hit armor reduction, never a global target armor debuff. */
    public static float rangedMarkArmor(LivingEntity target,DamageSource source,float armor) {
        if (armor<=0) return armor;
        Mark mark = activeMark(target,source);
        if (mark==null) return armor;
        var owner = (ServerPlayerEntity)((PersistentProjectileEntity)source.getSource()).getOwner();
        Evolution state = active(owner,"jade");
        return armor*(1-Math.min(.70f,mark.penetration()+(state==null?0f:state.huntHits*.04f)));
    }

    private static void flameWave(ServerPlayerEntity player,int combo,double resonance) {
        int steps = Math.min(15,Math.max(0,combo));
        Vec3d forward = Vec3d.fromPolar(0,player.getYaw());
        for (MobEntity mob : enemies(player,Math.min(8,5+steps*.15))) {
            Vec3d offset = mob.getPos().subtract(player.getPos());
            if (offset.horizontalLengthSquared()>.01 && new Vec3d(offset.x,0,offset.z).normalize().dotProduct(forward)<.35) continue;
            var existing = mob.getStatusEffect(ModStatusEffects.COMBUSTION);
            if (existing != null) {
                ModStatusEffects.detonateCombustion(mob);
                if (mob.isAlive()) spellImpact(player,mob,FLAME,Math.min(2.5,(1+existing.getAmplifier()*.35)*resonance));
            } else {
                spellImpact(player,mob,FLAME,.55+steps*.025);
            }
            if (mob.isAlive()) mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.COMBUSTION,40,Math.min(2,steps/6)),player);
            player.getServerWorld().spawnParticles(ParticleTypes.FLAME,mob.getX(),mob.getY()+.8,mob.getZ(),10,.4,.5,.4,.05);
        }
    }

    private static boolean spellImpact(ServerPlayerEntity player,MobEntity mob,Identifier id,double multiplier) {
        var spell = SpellRegistry.getSpell(id);
        if (spell == null) return false;
        var power = SpellPower.getSpellPower(spell.school,player);
        var scaled = new SpellPower.Result(power.school(),Math.max(1,power.baseValue())*multiplier,power.criticalChance(),power.criticalDamage());
        // Spell Engine's second argument is damage falloff, not distance in blocks.
        // Targets and strength are already bounded by the finisher; zero nullifies all impact damage.
        var context = new SpellHelper.ImpactContext(1,1,mob.getPos(),scaled,SpellHelper.impactTargetingMode(spell));
        return SpellHelper.performImpacts(player.getServerWorld(),player,mob,player,new SpellInfo(spell,id),context,false);
    }

    private static void empower(ServerPlayerEntity player,Aspect aspect,int combo) {
        long now=player.getServer().getTicks();
        Evolution state=EVOLUTIONS.computeIfAbsent(player.getUuid(),id->new Evolution(player.getWorld().getRegistryKey()));
        if (!state.dimension.equals(player.getWorld().getRegistryKey())) {
            state=new Evolution(player.getWorld().getRegistryKey());
            EVOLUTIONS.put(player.getUuid(),state);
        }
        state.families.put(aspect.family(),new Empowerment(now+duration(combo,aspect.resonance()),now+180,aspect.resonance()));
    }

    private static Evolution active(ServerPlayerEntity player,String family) {
        if (EVOLUTIONS.isEmpty()) return null;
        var state=EVOLUTIONS.get(player.getUuid());
        if (state==null || !player.isAlive() || !state.dimension.equals(player.getWorld().getRegistryKey())) return null;
        var effect=state.families.get(family);
        return effect!=null && effect.expires()>player.getServer().getTicks() ? state : null;
    }

    /** Accepted ordinary melee strike only. No callbacks from secondary damage. */
    public static void onMeleeHit(ServerPlayerEntity player,LivingEntity target) {
        if (SpellComboHandler.isComboGainSuppressed() || !(target instanceof MobEntity mob)
            || CombatAllies.allied(player,mob)) return;
        // Consume only after the primary damage call actually succeeded, even on a killing blow.
        Evolution diamond=active(player,"diamond");
        if (diamond!=null && diamond.storedForce>0) {
            double force=diamond.storedForce;
            diamond.storedForce=0;
            if (mob.isAlive()) MobPostureHandler.applySkillPostureDamage(mob,force*2,false);
        }
        if (!mob.isAlive()) return;
        long now=player.getServer().getTicks();
        Evolution ruby=active(player,"ruby");
        if (ruby!=null && now>=ruby.stampedeNext) {
            ruby.stampedeNext=now+10;
            Empowerment effect=ruby.families.get("ruby");
            SpellComboHandler.beginComboGainSuppression();
            try {
                boolean broken=MobPostureHandler.applySkillPostureDamage(mob,12*effect.resonance(),false);
                mob.addStatusEffect(new StatusEffectInstance(ModStatusEffects.WAR_CRY,40,0),player);
                for (MobEntity nearby : enemies(player,mob.getPos(),2.5,4)) {
                    if (nearby==mob) continue;
                    MobPostureHandler.applySkillPostureDamage(nearby,6*effect.resonance(),false);
                    if (broken) nearby.addStatusEffect(new StatusEffectInstance(ModStatusEffects.WAR_CRY,40,0),player);
                }
                if (broken) {
                    long until=Math.min(effect.ceiling(),effect.expires()+20);
                    ruby.families.put("ruby",new Empowerment(until,effect.ceiling(),effect.resonance()));
                    player.addStatusEffect(new StatusEffectInstance(ModStatusEffects.RUBY_SURGE,(int)Math.max(1,until-now),1));
                }
            } finally { SpellComboHandler.endComboGainSuppression(); }
        }
    }

    public static float juggernautDamage(LivingEntity target,DamageSource source,float amount) {
        if (EVOLUTIONS.isEmpty() || !(target instanceof MobEntity) || !target.isAlive()
            || !(source.getAttacker() instanceof ServerPlayerEntity player)
            || !Float.isFinite(amount) || amount<=0 || SpellComboHandler.isComboGainSuppressed()
            || CombatAllies.allied(player,target)) return amount;
        var state=active(player,"diamond");
        return state==null ? amount : amount+(float)state.storedForce;
    }

    /** Store prevented damage only from accepted blocks and parries. */
    public static void onDefended(ServerPlayerEntity player,DamageSource source,float prevented,boolean parry) {
        var state=active(player,"diamond");
        if (state==null || !(source.getAttacker() instanceof LivingEntity attacker)
            || CombatAllies.allied(player,attacker) || SpellComboHandler.isComboGainSuppressed()
            || !Float.isFinite(prevented) || prevented<=0) return;
        double resonance=state.families.get("diamond").resonance();
        state.storedForce=Math.min(40,state.storedForce+Math.min(20,prevented)*(parry?.75:.35)*resonance);
    }

    /** Charge on separated successful offensive spell impacts, not each AoE victim. */
    static void onSpellImpact(ServerPlayerEntity player,LivingEntity target,SpellInfo info) {
        var state=active(player,"sapphire");
        if (state==null || !player.hasStatusEffect(ModStatusEffects.MANA_WARD)
            || !(target instanceof MobEntity) || !target.isAlive() || CombatAllies.allied(player,target)
            || info==null || isFinisher(info.id()) || !damageOnly(info)) return;
        long now=player.getServer().getTicks();
        if (now<state.arcaneNext) return;
        state.arcaneNext=now+20;
        if (state.arcaneCharges<3) { state.arcaneCharges++; return; }
        state.arcaneCharges=0;
        ECHOES.put(player.getUuid(),new Echo(player.getWorld().getRegistryKey(),target.getUuid(),info.id(),now+1,
            Math.min(.8,.35*state.families.get("sapphire").resonance()),0));
    }

    public static boolean trackHealing(ServerPlayerEntity player,LivingEntity target,SpellInfo info) {
        if (active(player,"sapphire")==null || !player.hasStatusEffect(ModStatusEffects.MANA_WARD)
            || SpellComboHandler.isComboGainSuppressed() || !(target instanceof ServerPlayerEntity)
            || !CombatAllies.allied(player,target) || target.getHealth()>=target.getMaxHealth() || info==null) return false;
        var spell=info.spell();
        if(spell==null || spell.impact==null || spell.impact.length==0 || spell.impact.length>4) return false;
        for(var impact:spell.impact)
            if(impact==null || impact.action==null || impact.action.type==null || !impact.action.type.name().equals("HEAL")
                || impact.action.apply_to_caster) return false;
        return true;
    }

    public static void onEffectiveSpellHeal(ServerPlayerEntity player,LivingEntity target,SpellInfo info,float actual) {
        var state=active(player,"sapphire");
        if(state==null || !player.hasStatusEffect(ModStatusEffects.MANA_WARD) || actual<=0
            || !Float.isFinite(actual) || SpellComboHandler.isComboGainSuppressed() || !CombatAllies.allied(player,target)) return;
        long now=player.getServer().getTicks();
        if(now<state.arcaneNext) return;
        state.arcaneNext=now+20;
        if(state.arcaneCharges<3){state.arcaneCharges++;return;}
        state.arcaneCharges=0;
        ECHOES.put(player.getUuid(),new Echo(player.getWorld().getRegistryKey(),target.getUuid(),info.id(),now+1,0,
            Math.min(12,actual*(float)Math.min(.8,.35*state.families.get("sapphire").resonance()))));
    }

    private static boolean damageOnly(SpellInfo info) {
        var spell=info.spell();
        if (spell==null || spell.impact==null || spell.impact.length==0 || spell.impact.length>4) return false;
        for (var impact : spell.impact) {
            if (impact==null || impact.action==null || impact.action.damage==null
                || impact.action.type==null || !impact.action.type.name().equals("DAMAGE")
                || impact.action.apply_to_caster) return false;
        }
        return true;
    }

    private static void tickEchoes(MinecraftServer server) {
        var iterator=ECHOES.entrySet().iterator();
        while(iterator.hasNext()) {
            var entry=iterator.next();
            Echo echo=entry.getValue();
            if (server.getTicks()<echo.executeAt()) continue;
            iterator.remove();
            var player=server.getPlayerManager().getPlayer(entry.getKey());
            if (player==null || !player.isAlive() || !echo.dimension().equals(player.getWorld().getRegistryKey())) continue;
            var target=player.getServerWorld().getEntity(echo.target());
            if(echo.healing()>0) {
                if(target instanceof ServerPlayerEntity ally && ally.isAlive() && ally.squaredDistanceTo(player)<=1024
                    && CombatAllies.allied(player,ally)) {
                    float missing=ally.getMaxHealth()-ally.getHealth();
                    if(missing>0) {
                        SpellComboHandler.beginComboGainSuppression();
                        try { ally.heal(Math.min(echo.healing(),missing)); }
                        finally { SpellComboHandler.endComboGainSuppression(); }
                    }
                }
                continue;
            }
            var spell=SpellRegistry.getSpell(echo.spell());
            if (!(target instanceof MobEntity mob) || !mob.isAlive() || CombatAllies.allied(player,mob)
                || mob.squaredDistanceTo(player)>1024 || spell==null || !damageOnly(new SpellInfo(spell,echo.spell()))) continue;
            SpellComboHandler.beginComboGainSuppression();
            try { spellImpact(player,mob,echo.spell(),echo.strength()); }
            finally { SpellComboHandler.endComboGainSuppression(); }
        }
    }

    private static void healRecipient(ServerPlayerEntity recipient,float amount,boolean overflow) {
        float missing=Math.max(0,recipient.getMaxHealth()-recipient.getHealth());
        if (missing>0) recipient.heal(Math.min(missing,amount));
        if (overflow && amount>missing && recipient.getAbsorptionAmount()<4
            && !recipient.hasStatusEffect(StatusEffects.ABSORPTION)) {
            // Short-lived vanilla absorption, never overwrite stronger absorption or stack indefinitely.
            recipient.addStatusEffect(new StatusEffectInstance(StatusEffects.ABSORPTION,60,0));
            recipient.setAbsorptionAmount(Math.min(4,amount-missing));
        }
    }

    public static void onRangedAccepted(ServerPlayerEntity player,LivingEntity target) {
        Evolution state=active(player,"jade");
        Mark mark=MARKS.get(player.getUuid());
        long now=player.getServer().getTicks();
        if (state==null || mark==null || now>=mark.expires() || now<state.huntNext
            || !mark.dimension().equals(target.getWorld().getRegistryKey())
            || !mark.dimension().equals(player.getWorld().getRegistryKey())
            || !mark.target().equals(target.getUuid()) || !target.isAlive()
            || CombatAllies.allied(player,target) || SpellComboHandler.isComboGainSuppressed()) return;
        state.huntNext=now+5;
        state.huntHits=Math.min(5,state.huntHits+1);
    }

    public static void onRangedMiss(ServerPlayerEntity player) {
        Evolution state=active(player,"jade");
        if (state!=null) state.huntHits=Math.max(0,state.huntHits-2);
    }

    public static void onKilled(ServerPlayerEntity player,LivingEntity target,DamageSource source) {
        Evolution state=active(player,"jade");
        Mark mark=MARKS.get(player.getUuid());
        if (state==null || mark==null || !mark.target().equals(target.getUuid())
            || !(source.getSource() instanceof PersistentProjectileEntity projectile)
            || projectile.getOwner()!=player || !mark.dimension().equals(target.getWorld().getRegistryKey())
            || !mark.dimension().equals(player.getWorld().getRegistryKey()) || CombatAllies.allied(player,target)
            || SpellComboHandler.isComboGainSuppressed() || mark.expires()<=player.getServer().getTicks()) return;
        MARKS.remove(player.getUuid());
        state.huntHits/=2;
        for (MobEntity next : enemies(player,target.getPos(),8,8)) {
            if (next==target || !player.canSee(next)) continue;
            MARKS.put(player.getUuid(),new Mark(mark.dimension(),next.getUuid(),mark.expires(),mark.bonus(),mark.penetration()));
            break;
        }
    }

    /** Successful existing CMobs dodge movement; leave one short afterimage at origin. */
    static void onDodge(ServerPlayerEntity player,Vec3d origin) {
        Evolution state=active(player,"amethyst");
        long now=player.getServer().getTicks();
        if (state==null || now<state.blurNext || SpellComboHandler.isComboGainSuppressed()) return;
        state.blurNext=now+30;
        double resonance=state.families.get("amethyst").resonance();
        PULSES.put(new PulseKey(player.getUuid(),"blur"),new Pulse(player.getWorld().getRegistryKey(),origin,
            Math.min(now+40,state.families.get("amethyst").expires()),now,10,2.5,
            Math.min(10,player.getAttributeValue(EntityAttributes.GENERIC_ATTACK_DAMAGE)*.3*resonance),4));
        ComboHandler.refreshExisting(player);
    }
}
