package ci.cmobs;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.registry.Registries;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.util.Identifier;
import net.minecraft.util.Hand;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ScreenHandlerContext;
import java.util.List;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.command.CommandManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;

public final class PostureServerProbe implements ModInitializer {
    private static final String PREFIX = "com.ashtonthedev.custommobsspawner.";
    private static Class<?> handler;
    private static Object config;
    // Test-only diagnostic: sample the server tick body, excluding pacing.
    private static final long[] AI_TICK_SAMPLES = new long[200];
    private static int aiSampleIndex = -1;
    private static long aiTickStarted;
    private static void registerAiProfile() {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.START_SERVER_TICK.register(server -> {
            if (aiSampleIndex >= 0) aiTickStarted=System.nanoTime();
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if(aiSampleIndex<0 || aiTickStarted==0) return;
            AI_TICK_SAMPLES[aiSampleIndex++]=System.nanoTime()-aiTickStarted;
            aiTickStarted=0;
            if(aiSampleIndex!=AI_TICK_SAMPLES.length) return;
            aiSampleIndex=-1;
            java.util.Arrays.sort(AI_TICK_SAMPLES);
            double mean=java.util.Arrays.stream(AI_TICK_SAMPLES).average().orElseThrow()/1e6;
            double median=(AI_TICK_SAMPLES[99]+AI_TICK_SAMPLES[100])/2e6;
            System.out.println("CMOBS_AI_PROFILE_TIMING "+AI_TICK_SAMPLES.length+" "+mean+" "+median+" "
                +AI_TICK_SAMPLES[189]/1e6+" "+AI_TICK_SAMPLES[199]/1e6);
        });
    }
    private static Object getField(Class<?> owner, String name, Object object) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
    }
    private static void configure(String field, Object value) throws Exception {
        Field f = config.getClass().getField(field);
        f.set(config, value);
    }
    private static double number(String name, UUID id) throws Exception {
        Object value = ((Map<?,?>)getField(handler, name, null)).get(id);
        return value == null ? 0 : ((Number)value).doubleValue();
    }
    private static boolean contains(String name, UUID id) throws Exception {
        return ((Map<?,?>)getField(handler, name, null)).containsKey(id);
    }
    @Override public void onInitialize() {
        if (Boolean.getBoolean("cmobs.ci.external")) registerExternalProbe();
        if (System.getProperty("cmobs.ci.posture") == null) return;
        if (Boolean.getBoolean("cmobs.ci.aiProfile")) registerAiProfile();
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                handler = Class.forName(PREFIX + "combat.PlayerParryHandler");
                config = Class.forName(PREFIX + "config.CustomMobsSpawnerConfig").getMethod("get").invoke(null);
                // Only this disposable fixture: hold states long enough for two clients to capture them.
                configure("playerPostureRegenDelayTicks", 1200);
                configure("playerStaggerTicks", 1800);
                configure("showSelfOverheadPostureDebugBar", true);
                System.out.println("CMOBS_POSTURE_SERVER_READY");
            } catch (Exception e) { throw new IllegalStateException(e); }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> System.out.println("CMOBS_POSTURE_SERVER_STOPPED"));
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) ->
            dispatcher.register(CommandManager.literal("cmobs_ci_skill").requires(source -> source.hasPermissionLevel(4))
                .then(CommandManager.argument("player", EntityArgumentType.player())
                    .then(CommandManager.argument("target", EntityArgumentType.entity())
                        .then(CommandManager.argument("action", StringArgumentType.word())
                            .executes(context -> skill(EntityArgumentType.getPlayer(context, "player"),
                                    EntityArgumentType.getEntity(context, "target"),
                                    StringArgumentType.getString(context, "action"))))))));
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) ->
            dispatcher.register(CommandManager.literal("cmobs_ci_posture").requires(source -> source.hasPermissionLevel(4))
                .then(CommandManager.argument("target", EntityArgumentType.player())
                    .then(CommandManager.argument("action", StringArgumentType.word())
                        .executes(context -> execute(EntityArgumentType.getPlayer(context, "target"),
                                  StringArgumentType.getString(context, "action")))))));
    }
    // Dedicated fixture only: this is not a production command or API.
    private static void registerExternalProbe() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) ->
            dispatcher.register(CommandManager.literal("cmobs_ci_external").requires(source -> source.hasPermissionLevel(4))
                .then(CommandManager.literal("create").executes(context ->
                    externalCreate(context.getSource().getWorld(), net.minecraft.util.math.BlockPos.ofFloored(context.getSource().getPosition()))))
                .then(CommandManager.argument("target", EntityArgumentType.entity())
                    .then(CommandManager.argument("action", StringArgumentType.word()).executes(context ->
                        externalInspect(EntityArgumentType.getEntity(context,"target"), StringArgumentType.getString(context,"action")))))));
    }

    private static int externalCreate(net.minecraft.server.world.ServerWorld world, net.minecraft.util.math.BlockPos pos) {
        LivingEntity mob = null;
        try {
            Class<?> mobs = Class.forName(PREFIX + "data.CustomMobRegistry");
            Class<?> skills = Class.forName(PREFIX + "skill.CustomSkillRegistry");
            Method create = mobs.getMethod("create", Identifier.class, net.minecraft.server.world.ServerWorld.class,
                    net.minecraft.util.math.BlockPos.class, float.class);
            Method attach = skills.getMethod("tryAttachSkill", LivingEntity.class, Identifier.class);
            Method defined = skills.getMethod("isSkillDefined", Identifier.class);
            Identifier mobId = new Identifier("cmobs_ext","guard");
            Identifier skillId = new Identifier("cmobs_ext","pulse");
            Identifier missing = new Identifier("cmobs_ext","missing");
            Identifier collisionA = new Identifier("cmobs_ext","a-b");
            Identifier collisionB = new Identifier("cmobs_ext","a_b");
            Object result = create.invoke(null,mobId,world,pos,0f);
            if (!(result instanceof LivingEntity created)) throw new IllegalStateException("External creation failed");
            mob = created;
            verifyExternalIdentity(mob);
            var before = java.util.Set.copyOf(mob.getCommandTags());
            if (!(boolean)defined.invoke(null,skillId) || (boolean)defined.invoke(null,missing)
                    || !(boolean)defined.invoke(null,collisionA) || !(boolean)defined.invoke(null,collisionB))
                throw new IllegalStateException("External definition lookup mismatch");
            for (Identifier bad : List.of(missing, collisionA, collisionB)) {
                if ((boolean)attach.invoke(null,mob,bad) || !before.equals(mob.getCommandTags()))
                    throw new IllegalStateException("Invalid attachment changed tags: "+bad);
            }
            LivingEntity full = (LivingEntity)create.invoke(null,mobId,world,pos,0f);
            if (full == null) throw new IllegalStateException("Capacity control creation failed");
            for (int i=0;i<1024;i++) full.addCommandTag("cmobs_ci_capacity_"+i);
            var fullBefore = java.util.Set.copyOf(full.getCommandTags());
            if (fullBefore.size()!=1024 || (boolean)attach.invoke(null,full,skillId)
                    || !fullBefore.equals(full.getCommandTags()))
                throw new IllegalStateException("Full command-tag capacity accepted attachment");
            mob.setHealth(40); // Eligible now: attachment must not execute even when conditions pass.
            if (!(boolean)attach.invoke(null,mob,skillId) || !(boolean)attach.invoke(null,mob,skillId)
                    || mob.getCommandTags().size()!=before.size()+1
                    || !mob.getCommandTags().contains("custom_skill_cmobs_ext_pulse")
                    || mob.hasStatusEffect(StatusEffects.GLOWING))
                throw new IllegalStateException("Attachment was not idempotent or executed immediately");
            mob.setHealth(mob.getMaxHealth());
            verifyExternalIdentity(mob);
            if (!world.spawnNewEntityAndPassengers(mob)) throw new IllegalStateException("External spawn rejected");
            Method post = mobs.getMethod("applyPostSpawn", Entity.class);
            post.invoke(null,mob);
            verifyExternalIdentity(mob);
            var postTags = java.util.Set.copyOf(mob.getCommandTags());
            post.invoke(null,mob);
            verifyExternalIdentity(mob);
            if (!postTags.equals(mob.getCommandTags()) || world.getEntity(mob.getUuid()) != mob)
                throw new IllegalStateException("Post-spawn repeated or changed identity");
            if (!mob.getCommandTags().contains("cmobs_spawn_integrations_applied"))
                throw new IllegalStateException("External post-spawn missing");
            System.out.println("CMOBS_EXTERNAL_CREATE_OK "+mob.getUuid());
            return 1;
        } catch (Exception e) {
            if (mob != null) mob.discard();
            System.out.println("CMOBS_EXTERNAL_FAILURE "+e);
            throw new IllegalStateException(e);
        }
    }

    private static void verifyExternalIdentity(LivingEntity mob) {
        if (!Registries.ENTITY_TYPE.getId(mob.getType()).equals(new Identifier("minecraft","husk"))
                || mob.getCustomName()==null || !mob.getCustomName().getString().equals("External Guard")
                || !mob.getCommandTags().contains("custom_mob_cmobs_ext_guard")
                || !mob.getCommandTags().contains("checked")
                || !mob.getEquippedStack(EquipmentSlot.HEAD).isOf(Items.IRON_HELMET)
                || !mob.getMainHandStack().isOf(Items.IRON_SWORD)
                || mob.getAttributeBaseValue(EntityAttributes.GENERIC_MAX_HEALTH)!=100
                || mob.getAttributeBaseValue(EntityAttributes.GENERIC_ATTACK_DAMAGE)!=7)
            throw new IllegalStateException("External guard identity, equipment or base attributes changed");
    }

    private static int externalInspect(Entity target, String action) {
        if (!(target instanceof LivingEntity mob)) throw new IllegalArgumentException("Expected living target");
        verifyExternalIdentity(mob);
        switch(action) {
            case "arm" -> mob.setHealth(40);
            case "disarm" -> { mob.setHealth(mob.getMaxHealth()); mob.removeStatusEffect(StatusEffects.GLOWING); }
            case "snapshot" -> { }
            default -> throw new IllegalArgumentException("Unknown external probe action");
        }
        var effect=mob.getStatusEffect(StatusEffects.GLOWING);
        System.out.println("CMOBS_EXTERNAL_STATE "+mob.getUuid()+" "+(effect==null?-1:effect.getAmplifier())+" "
                +mob.getCommandTags().contains("custom_skill_cmobs_ext_pulse")+" "
                +mob.getCommandTags().contains("cmobs_spawn_integrations_applied")+" "
                +mob.getCommandTags().stream().filter(tag -> tag.startsWith("custom_skill_cmobs_ext_")).count()+" "
                +mob.getWorld().getTime()+" "+(effect==null?0:effect.getDuration()));
        return 1;
    }

    // Invoke the pinned provider's real seven-argument native impact method.
    // Reflection keeps the test-only probe independent of optional compile jars.
    private static boolean arcaneImpact(ServerPlayerEntity player,LivingEntity target,boolean healing) throws Exception {
        Class<?> registry=Class.forName("net.spell_engine.internals.SpellRegistry");
        Class<?> spellType=Class.forName("net.spell_engine.api.spell.Spell");
        Class<?> infoType=Class.forName("net.spell_engine.api.spell.SpellInfo");
        Class<?> helper=Class.forName("net.spell_engine.internals.SpellHelper");
        Class<?> contextType=Class.forName("net.spell_engine.internals.SpellHelper$ImpactContext");
        Class<?> powerType=Class.forName("net.spell_power.api.SpellPower");
        Class<?> resultType=Class.forName("net.spell_power.api.SpellPower$Result");
        Identifier id=new Identifier("cmobs_ci_mp",healing?"arcane_heal":"arcane_damage");
        Object spell=registry.getMethod("getSpell",Identifier.class).invoke(null,id);
        if(spell==null) throw new IllegalStateException("Missing native fixture spell "+id);
        Object school=spellType.getField("school").get(spell);
        Object power=powerType.getMethod("getSpellPower",school.getClass(),LivingEntity.class).invoke(null,school,player);
        double base=((Number)resultType.getMethod("baseValue").invoke(power)).doubleValue();
        // Ensure a measurable original heal/damage without relying on worn gear.
        Object controlled=resultType.getConstructor(school.getClass(),double.class,double.class,double.class)
            .newInstance(school,Math.max(6,base),0.0,1.0);
        Object mode=helper.getMethod("impactTargetingMode",spellType).invoke(null,spell);
        Object ctx=contextType.getConstructor(float.class,float.class,net.minecraft.util.math.Vec3d.class,resultType,mode.getClass())
            .newInstance(1f,1f,target.getPos(),controlled,mode);
        Object info=infoType.getConstructor(spellType,Identifier.class).newInstance(spell,id);
        return (boolean)helper.getMethod("performImpacts",net.minecraft.world.World.class,LivingEntity.class,
            Entity.class,Entity.class,infoType,contextType,boolean.class)
            .invoke(null,player.getWorld(),player,target,player,info,ctx,false);
    }

    private static int skill(ServerPlayerEntity player, Entity target, String action) {
        if (!(target instanceof LivingEntity living)) throw new IllegalArgumentException("Living fixture target required");
        try {
            Class<?> registry = Class.forName(PREFIX + "skill.CustomSkillRegistry");
            switch (action) {
                case "melee" -> {
                    float before = living.getHealth();
                    player.attack(living);
                    if (!(living.getHealth() < before)) throw new IllegalStateException("Melee caused no damage");
                }
                case "rejectedmelee" -> {
                    int before = player.hasStatusEffect(StatusEffects.SPEED)
                            ? player.getStatusEffect(StatusEffects.SPEED).getAmplifier() : -1;
                    float hp = living.getHealth();
                    boolean wasInvulnerable = living.isInvulnerable();
                    try {
                        living.setInvulnerable(true);
                        player.attack(living);
                        int after = player.hasStatusEffect(StatusEffects.SPEED)
                                ? player.getStatusEffect(StatusEffects.SPEED).getAmplifier() : -1;
                        if (living.getHealth() != hp || before != after)
                            throw new IllegalStateException("Rejected hit triggered damage or attack skill: " + before + " -> " + after);
                    } finally {
                        living.setInvulnerable(wasInvulnerable);
                    }
                    System.out.println("CMOBS_REJECTED_MELEE_NO_PROC_OK");
                }
                case "ranged" -> {
                    ArrowEntity arrow = new ArrowEntity(player.getWorld(), player);
                    if (!living.damage(player.getWorld().getDamageSources().arrow(arrow, player), 4))
                        throw new IllegalStateException("Arrow damage rejected");
                }
                case "miss" -> registry.getMethod("queueFailedPlayerAttack", ServerPlayerEntity.class).invoke(null, player);
                case "success" -> {
                    registry.getMethod("queueFailedPlayerAttack", ServerPlayerEntity.class).invoke(null, player);
                    registry.getMethod("markSuccessfulPlayerAttack", ServerPlayerEntity.class).invoke(null, player);
                }
                case "spell" -> registry.getMethod("runSpellCast", ServerPlayerEntity.class, Identifier.class, List.class)
                        .invoke(null, player, new Identifier("cmobs_ci_mp", "spell_test"), List.of(living));
                case "wrongspell" -> registry.getMethod("runSpellCast", ServerPlayerEntity.class, Identifier.class, List.class)
                        .invoke(null, player, new Identifier("cmobs_ci_mp", "wrong_spell"), List.of(living));
                case "combogatesetup" -> {
                    var released=net.minecraft.registry.tag.TagKey.of(net.minecraft.registry.RegistryKeys.ITEM,
                            new Identifier("cmobs","release_combo_weapons"));
                    // Select a real installed MCDW weapon outside the reviewed
                    // release family tags rather than inventing an item id.
                    var item=Registries.ITEM.stream().filter(candidate -> {
                        Identifier id=Registries.ITEM.getId(candidate);
                        return id.getNamespace().equals("mcdw")
                            && (candidate instanceof net.minecraft.item.SwordItem || candidate instanceof net.minecraft.item.AxeItem)
                            && !new ItemStack(candidate).isIn(released);
                    }).findFirst().orElseThrow(()->new IllegalStateException("No installed unsupported MCDW weapon"));
                    player.setStackInHand(Hand.MAIN_HAND,new ItemStack(item));
                    System.out.println("CMOBS_COMBO_GATE_MCDW "+Registries.ITEM.getId(item));
                }
                case "combogatehit" -> {
                    var held=player.getMainHandStack();
                    var released=net.minecraft.registry.tag.TagKey.of(net.minecraft.registry.RegistryKeys.ITEM,
                            new Identifier("cmobs","release_combo_weapons"));
                    boolean enabled=held.isIn(released);
                    Class<?> effects=Class.forName(PREFIX+"effect.ModStatusEffects");
                    effects.getMethod("clearWeaponComboStatusEffects",LivingEntity.class).invoke(null,player);
                    player.removeStatusEffect(StatusEffects.HASTE);
                    // Non-combo effects remain legal, both pre-existing native
                    // effects and a control emitted by the exact same skill action path.
                    player.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE,100,0));
                    float before=living.getHealth();
                    player.attack(living);
                    boolean flow=player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","flow")));
                    boolean precision=player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","precision")));
                    boolean momentum=player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","momentum")));
                    boolean elusion=player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","elusion")));
                    if(living.getHealth()>=before || !player.hasStatusEffect(StatusEffects.HASTE)
                            || !player.hasStatusEffect(StatusEffects.RESISTANCE)
                            || (enabled ? !precision : (flow||precision||momentum||elusion)))
                        throw new IllegalStateException("Combo gate damage/effect mismatch "+Registries.ITEM.getId(held.getItem())
                            +" enabled="+enabled+" damage="+(before-living.getHealth())+" effects="+flow+"/"+precision+"/"+momentum+"/"+elusion);
                    System.out.println("CMOBS_COMBO_GATE_"+(enabled?"ENABLED":"DISABLED")+"_OK "
                        +Registries.ITEM.getId(held.getItem())+" "+(before-living.getHealth()));
                }
                case "weaponhit", "weaponrelease", "weaponreleased", "weaponswap" -> {
                    ItemStack held=player.getMainHandStack();
                    Identifier itemId=Registries.ITEM.getId(held.getItem());
                    String family, effectId;
                    int threshold;
                    if (held.isIn(net.minecraft.registry.tag.TagKey.of(net.minecraft.registry.RegistryKeys.ITEM,new Identifier("cmobs","knives")))) {
                        family="dagger";effectId="precision";threshold=5;
                    } else if (held.isIn(net.minecraft.registry.tag.TagKey.of(net.minecraft.registry.RegistryKeys.ITEM,new Identifier("cmobs","claymores")))) {
                        family="claymore";effectId="momentum";threshold=3;
                    } else if (held.isIn(net.minecraft.registry.tag.TagKey.of(net.minecraft.registry.RegistryKeys.ITEM,new Identifier("cmobs","swords")))) {
                        family="sword";effectId="flow";threshold=5;
                    } else throw new IllegalStateException("Weapon missing family tag: "+itemId);
                    Identifier spell=new Identifier("cmobs",family+"_finisher");
                    StatusEffect effect=Registries.STATUS_EFFECT.get(new Identifier("cmobs",effectId));
                    Class<?> combo=Class.forName(PREFIX+"combat.ComboHandler");
                    Method get=combo.getMethod("getCombo",ServerPlayerEntity.class);
                    Method ready=registry.getMethod("canAttemptSpellCast",ServerPlayerEntity.class,Identifier.class);
                    if(action.equals("weaponhit")) {
                        int before=(int)get.invoke(null,player);
                        var previous=player.getStatusEffect(effect);
                        int stacks=previous==null?0:previous.getAmplifier()+1;
                        float hp=living.getHealth();
                        player.attack(living);
                        if(living.getHealth()>=hp) throw new IllegalStateException("Representative weapon did not deal damage "+itemId);
                        int after=(int)get.invoke(null,player);
                        var current=player.getStatusEffect(effect);
                        if(after!=before+1 || current==null || current.getAmplifier()+1!=Math.min(10,stacks+1))
                            throw new IllegalStateException("Weapon combo/passive mismatch "+itemId+" "+before+" -> "+after);
                        System.out.println("CMOBS_WEAPON_HIT_OK "+itemId+" "+after+" "+(current.getAmplifier()+1));
                    } else if(action.equals("weaponrelease")) {
                        var current=player.getStatusEffect(effect);
                        if(current==null || current.getAmplifier()+1<threshold || !(boolean)ready.invoke(null,player,spell))
                            throw new IllegalStateException("Weapon finisher unavailable after real hits "+itemId);
                        Class<?> spellRegistry=Class.forName("net.spell_engine.internals.SpellRegistry");
                        Object container=spellRegistry.getMethod("containerForItem",Identifier.class).invoke(null,itemId);
                        if(container==null || !((List<?>)container.getClass().getField("spell_ids").get(container)).contains(spell.toString()))
                            throw new IllegalStateException("Missing finisher spell container "+itemId);
                        Class<?> helper=Class.forName("net.spell_engine.internals.SpellHelper");
                        Class<?> actionClass=Class.forName("net.spell_engine.internals.casting.SpellCast$Action");
                        Object release=java.util.Arrays.stream(actionClass.getEnumConstants()).filter(v->v.toString().equals("RELEASE")).findFirst().orElseThrow();
                        helper.getMethod("performSpell",net.minecraft.world.World.class,PlayerEntity.class,Identifier.class,List.class,actionClass,float.class)
                            .invoke(null,player.getWorld(),player,spell,List.of(player),release,1f);
                        if((int)get.invoke(null,player)!=0) throw new IllegalStateException("Weapon finisher did not consume combo "+itemId);
                        if((boolean)ready.invoke(null,player,spell)) throw new IllegalStateException("Weapon finisher shared cooldown not applied "+itemId);
                        System.out.println("CMOBS_WEAPON_RELEASE_OK "+itemId);
                    } else if(action.equals("weaponreleased")) {
                        Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                        if(((Map<?,?>)getField(finishers,"PENDING",null)).containsKey(player.getUuid())
                            || (int)get.invoke(null,player)!=0)
                            throw new IllegalStateException("Weapon finisher pending or regenerated combo "+itemId);
                        if(family.equals("dagger") && !player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","elusion"))))
                            throw new IllegalStateException("Dagger finisher body missing Elusion");
                        System.out.println("CMOBS_WEAPON_COMPLETED_OK "+itemId);
                    } else {
                        if((int)get.invoke(null,player)!=0 || player.hasStatusEffect(effect))
                            throw new IllegalStateException("Same-item stack swap retained combo or passive "+itemId);
                        System.out.println("CMOBS_WEAPON_SWAP_OK "+itemId);
                    }
                }
                case "combohit" -> {
                    Class<?> combo = Class.forName(PREFIX + "combat.ComboHandler");
                    Method get = combo.getMethod("getCombo", ServerPlayerEntity.class);
                    int before = (int)get.invoke(null, player);
                    float hp = living.getHealth();
                    player.attack(living);
                    if (!(living.getHealth() < hp)) throw new IllegalStateException("Combo fixture melee caused no damage");
                    // Simulate a duplicate callback for the same tick; it must not grant another combo.
                    combo.getMethod("recordDamageSuccess", LivingEntity.class, DamageSource.class)
                            .invoke(null, living, player.getWorld().getDamageSources().playerAttack(player));
                    int after = (int)get.invoke(null, player);
                    if (after != before + 1) throw new IllegalStateException("Combo gain not exactly one: " + before + " -> " + after);
                    System.out.println("CMOBS_COMBO_STATE " + after);
                }
                case "combosnapshot" -> {
                    Class<?> combo = Class.forName(PREFIX + "combat.ComboHandler");
                    System.out.println("CMOBS_COMBO_STATE " + combo.getMethod("getCombo", ServerPlayerEntity.class).invoke(null, player));
                }
                case "mana" -> {
                    Class<?> api = Class.forName("com.cleannrooster.rpgmana.api.ManaInterface");
                    Class<?> compat = Class.forName(PREFIX + "compat.AmethystRpgManaCompat");
                    Method get = api.getMethod("getMana");
                    Method max = api.getMethod("getMaxMana");
                    Method spend = api.getMethod("spendMana", double.class);
                    double maximum = ((Number)max.invoke(player)).doubleValue();
                    double initial = ((Number)get.invoke(player)).doubleValue();
                    EntityAttribute manaAttribute = Registries.ATTRIBUTE.get(new Identifier("rpgmana", "mana"));
                    EntityAttribute regenAttribute = Registries.ATTRIBUTE.get(new Identifier("rpgmana", "manaregen"));
                    EntityAttributeInstance manaBase = player.getAttributeInstance(manaAttribute);
                    EntityAttributeInstance regenBase = player.getAttributeInstance(regenAttribute);
                    System.out.println("CMOBS_MANA_BASE max=" + maximum + " initial=" + initial
                            + " base=" + (manaBase == null ? "missing" : manaBase.getBaseValue())
                            + " regen=" + (regenBase == null ? "missing" : regenBase.getBaseValue()));
                    if (manaBase == null || regenBase == null || Math.abs(manaBase.getBaseValue() - 80) > .01
                            || Math.abs(regenBase.getBaseValue() - 1) > .01 || maximum < 30)
                        throw new IllegalStateException("Unexpected fresh player mana attributes");
                    double startMana = 30;
                    spend.invoke(player, startMana - initial);
                    double actualStart = ((Number)get.invoke(player)).doubleValue();
                    if (Math.abs(actualStart - startMana) > .01)
                        throw new IllegalStateException("Mana setup failed: expected " + startMana + " got " + actualStart);
                    Class<?> ctx = Class.forName(PREFIX + "compat.AmethystRpgManaCompat$ItemCostContext");
                    Object context = ctx.getConstructor(net.minecraft.world.World.class, LivingEntity.class)
                            .newInstance(player.getWorld(), player);
                    Method check = compat.getMethod("checkManaCost", int.class, ctx);
                    if (!(boolean)check.invoke(null, 60, context) || (boolean)check.invoke(null, 61, context))
                        throw new IllegalStateException("Mana affordability mismatch at " + actualStart + " (cost 60 vs 61)");
                    compat.getMethod("spendMana", int.class, LivingEntity.class).invoke(null, 10, player);
                    double remaining = ((Number)get.invoke(player)).doubleValue();
                    if (Math.abs(remaining - (startMana - 10)) > .01) throw new IllegalStateException("Wrong mana spend " + remaining);
                    compat.getMethod("restoreMana", PlayerEntity.class, int.class).invoke(null, player, 1000);
                    double restored = ((Number)get.invoke(player)).doubleValue();
                    if (Math.abs(restored - maximum) > .01) throw new IllegalStateException("Restore exceeds/fails max mana " + restored);
                    Class<?> overcharge = Class.forName(PREFIX + "compat.RpgManaOverchargeCompat");
                    double cap = ((Number)overcharge.getMethod("getOverchargeMaxMana", PlayerEntity.class, api).invoke(null, player, player)).doubleValue();
                    compat.getMethod("restoreMana", PlayerEntity.class, int.class, boolean.class).invoke(null, player, 1000, true);
                    double charged = ((Number)get.invoke(player)).doubleValue();
                    if (Math.abs(charged - cap) > .01) throw new IllegalStateException("Overcharge cap mismatch " + charged + " expected " + cap);
                    spend.invoke(player, initial - charged);
                    System.out.println("CMOBS_MANA_COMPAT_OK " + startMana + " " + remaining + " " + restored + " " + charged);
                }
                case "gems" -> {
                    Class<?> upgrades = Class.forName("net.smitherz.util.UpgradeHelper");
                    Method add = upgrades.getMethod("addStackToUpgradeable", ItemStack.class, ItemStack.class, ItemStack.class);
                    Method gems = upgrades.getMethod("getGemStacks", ItemStack.class);
                    Method remove = upgrades.getMethod("removeStackFromUpgradeable", ItemStack.class, ItemStack.class);
                    ItemStack weapon = new ItemStack(Items.IRON_SWORD);
                    weapon.getOrCreateNbt().putInt("GemSlots", 1);
                    ItemStack ruby = new ItemStack(Registries.ITEM.get(new Identifier("smitherz", "t1_ruby")), 3);
                    ItemStack diamond = new ItemStack(Registries.ITEM.get(new Identifier("smitherz", "t1_diamond")), 2);
                    if (ruby.isEmpty() || diamond.isEmpty()) throw new IllegalStateException("Gem items missing");
                    Object smitherConfig = Class.forName("net.smitherz.init.ConfigInit").getField("CONFIG").get(null);
                    Field breakChance = smitherConfig.getClass().getField("linkBreakChance");
                    float originalChance = breakChance.getFloat(smitherConfig);
                    try {
                        breakChance.setFloat(smitherConfig, 0);
                        if (!(boolean)add.invoke(null, weapon, ruby, ItemStack.EMPTY) || ruby.getCount() != 2)
                            throw new IllegalStateException("Socket did not consume exactly one gem");
                        List<?> linked = ((java.util.stream.Stream<?>)gems.invoke(null, weapon)).toList();
                        if (linked.size() != 1 || ((ItemStack)linked.get(0)).getCount() != 1)
                            throw new IllegalStateException("Socket duplicated stacked gems");
                        if ((boolean)add.invoke(null, weapon, diamond, ItemStack.EMPTY) || diamond.getCount() != 2)
                            throw new IllegalStateException("Full socket accepted another gem");
                        weapon.getOrCreateNbt().putInt("GemSlots", 2);
                        ItemStack duplicate = weapon.copy();
                        ItemStack duplicateRuby = ruby.copy();
                        if (!(boolean)add.invoke(null, duplicate, duplicateRuby, ItemStack.EMPTY)
                                || ((java.util.stream.Stream<?>)gems.invoke(null, duplicate)).count() != 2
                                || duplicateRuby.getCount() != 1)
                            throw new IllegalStateException("Custom gem duplicate failed");
                        System.out.println("CMOBS_CUSTOM_GEM_DUPLICATE_OK");
                        ItemStack roundtrip = ItemStack.fromNbt(weapon.writeNbt(new NbtCompound()));
                        if (((java.util.stream.Stream<?>)gems.invoke(null, roundtrip)).count() != 1)
                            throw new IllegalStateException("Socket NBT roundtrip lost gem");
                        List<?> extracted = (List<?>)remove.invoke(null, roundtrip, ItemStack.EMPTY);
                        if (extracted.size() != 2 || !((ItemStack)extracted.get(1)).isOf(ruby.getItem())
                                || ((ItemStack)extracted.get(1)).getCount() != 1
                                || ((java.util.stream.Stream<?>)gems.invoke(null, (ItemStack)extracted.get(0))).count() != 0)
                            throw new IllegalStateException("Extraction did not return one gem and empty socket");
                        // A hammer extracts exactly the last gem; a no-hammer
                        // extraction clears all compound entries, without changing the input.
                        if (!(boolean)add.invoke(null, weapon, diamond, ItemStack.EMPTY) || diamond.getCount() != 1)
                            throw new IllegalStateException("Second socket failed");
                        ItemStack hammer = new ItemStack(Registries.ITEM.get(new Identifier("smitherz", "extraction_hammer_1")));
                        List<?> single = (List<?>)remove.invoke(null, weapon, hammer);
                        if (single.size() != 2 || !((ItemStack)single.get(1)).isOf(diamond.getItem())
                                || ((java.util.stream.Stream<?>)gems.invoke(null, (ItemStack)single.get(0))).count() != 1
                                || ((java.util.stream.Stream<?>)gems.invoke(null, weapon)).count() != 2)
                            throw new IllegalStateException("Single extraction changed input or removed wrong gem");
                        // Exercise real grinder result take callback with an inventory-backed player.
                        int prior = player.getInventory().count(ruby.getItem());
                        ScreenHandler grinder = (ScreenHandler)Class.forName("net.smitherz.screen.GrinderScreenHandler")
                                .getConstructor(int.class, PlayerInventory.class, ScreenHandlerContext.class)
                                .newInstance(81, player.getInventory(), ScreenHandlerContext.EMPTY);
                        grinder.getSlot(0).setStack(roundtrip);
                        ItemStack result = grinder.getSlot(2).takeStack(1);
                        if (result.isEmpty()) throw new IllegalStateException("Grinder output missing");
                        grinder.getSlot(2).onTakeItem(player, result);
                        if (player.getInventory().count(ruby.getItem()) != prior + 1)
                            throw new IllegalStateException("Grinder callback lost extracted gem");
                        System.out.println("CMOBS_SMITHERZ_SOCKET_EXTRACTION_OK");
                        // Real attribute modifiers from the actual tier-one ruby.
                        ItemStack plain = new ItemStack(Items.IRON_SWORD);
                        double rubyBonus = roundtrip.getAttributeModifiers(EquipmentSlot.MAINHAND)
                                .get(EntityAttributes.GENERIC_ATTACK_DAMAGE).stream()
                                .filter(mod -> mod.getOperation() == net.minecraft.entity.attribute.EntityAttributeModifier.Operation.MULTIPLY_BASE)
                                .mapToDouble(net.minecraft.entity.attribute.EntityAttributeModifier::getValue).sum();
                        double plainBonus = plain.getAttributeModifiers(EquipmentSlot.MAINHAND)
                                .get(EntityAttributes.GENERIC_ATTACK_DAMAGE).stream()
                                .filter(mod -> mod.getOperation() == net.minecraft.entity.attribute.EntityAttributeModifier.Operation.MULTIPLY_BASE)
                                .mapToDouble(net.minecraft.entity.attribute.EntityAttributeModifier::getValue).sum();
                        if (Math.abs(rubyBonus - plainBonus - .08) > .0001)
                            throw new IllegalStateException("Ruby attack modifier mismatch: " + rubyBonus + " vs " + plainBonus);
                        System.out.println("CMOBS_SMITHERZ_RUBY_ATTRIBUTE_OK");
                        player.setStackInHand(Hand.MAIN_HAND, roundtrip);
                        StatusEffect bloodlust = Registries.STATUS_EFFECT.get(new Identifier("cmobs", "bloodlust"));
                        if (bloodlust == null) throw new IllegalStateException("Bloodlust missing");
                        player.addStatusEffect(new StatusEffectInstance(bloodlust, 200, 0));
                        ((Map<UUID, Double>)getField(handler, "POSTURE_DAMAGE", null)).put(player.getUuid(), 10.0);
                        registry.getMethod("runAttack", LivingEntity.class, Entity.class).invoke(null, player, living);
                        double after = number("POSTURE_DAMAGE", player.getUuid());
                        if (Math.abs(after - 5) > .01) throw new IllegalStateException("Ruby bloodlust posture heal expected 5, got " + after);
                        player.removeStatusEffect(bloodlust);
                        player.setStackInHand(Hand.MAIN_HAND, plain);
                        System.out.println("CMOBS_SMITHERZ_RUBY_SKILL_OK");
                    } finally {
                        breakChance.setFloat(smitherConfig, originalChance);
                    }
                }
                case "gemmatrix", "gemmatrix5" -> {
                    int gemTier = action.equals("gemmatrix5") ? 5 : 1;
                    // Exercise production player skills at a guaranteed proc
                    // threshold using normal combo scaling, not modified JSON.
                    Class<?> upgrades = Class.forName("net.smitherz.util.UpgradeHelper");
                    Method add = upgrades.getMethod("addStackToUpgradeable", ItemStack.class, ItemStack.class, ItemStack.class);
                    Class<?> comboClass = Class.forName(PREFIX + "combat.ComboHandler");
                    Method reset = comboClass.getMethod("reset", ServerPlayerEntity.class);
                    Method increment = comboClass.getMethod("increment", ServerPlayerEntity.class, int.class);
                    Method attack = registry.getMethod("runAttack", LivingEntity.class, Entity.class);
                    Method ranged = registry.getMethod("runRangedHit", ServerPlayerEntity.class, LivingEntity.class);
                    Object smitherConfig = Class.forName("net.smitherz.init.ConfigInit").getField("CONFIG").get(null);
                    Field breakChance = smitherConfig.getClass().getField("linkBreakChance");
                    float originalChance = breakChance.getFloat(smitherConfig);
                    String[][] cases = {
                        {"ruby", "bloodlust"}, {"sapphire", "mana_ward"},
                        {"diamond", "resolve"}, {"emerald", "verdant_growth"},
                        {"citrine", "static"}, {"amethyst", "shadowflow"},
                        {"topaz", "kindle", "combustion"}, {"tanzanite", "", "soulchill"},
                        {"jade", "focus"}
                    };
                    ItemStack original = player.getMainHandStack();
                    try {
                        breakChance.setFloat(smitherConfig, 0);
                        for (String[] entry : cases) {
                            String type = entry[0];
                            StatusEffect selfEffect = entry[1].isEmpty() ? null : Registries.STATUS_EFFECT.get(new Identifier("cmobs", entry[1]));
                            StatusEffect targetEffect = entry.length == 3 ? Registries.STATUS_EFFECT.get(new Identifier("cmobs", entry[2])) : null;
                            if ((!entry[1].isEmpty() && selfEffect == null) || (entry.length == 3 && targetEffect == null))
                                throw new IllegalStateException("Missing registered effect for " + type);
                            if (selfEffect != null) player.removeStatusEffect(selfEffect);
                            if (targetEffect != null) living.removeStatusEffect(targetEffect);
                            reset.invoke(null, player);
                            increment.invoke(null, player, 100);
                            boolean bow = type.equals("jade");
                            ItemStack test = new ItemStack(bow ? Items.BOW : Items.IRON_SWORD);
                            test.getOrCreateNbt().putInt("GemSlots", 1);
                            player.setStackInHand(Hand.MAIN_HAND, test);
                            if (bow) ranged.invoke(null, player, living); else attack.invoke(null, player, living);
                            if ((selfEffect != null && player.hasStatusEffect(selfEffect))
                                    || (targetEffect != null && living.hasStatusEffect(targetEffect)))
                                throw new IllegalStateException("Unsocketed weapon triggered " + type);
                            ItemStack gem = new ItemStack(Registries.ITEM.get(new Identifier("smitherz", "t" + gemTier + "_" + type)));
                            if (gem.isEmpty() || !(boolean)add.invoke(null, test, gem, ItemStack.EMPTY))
                                throw new IllegalStateException("Could not socket " + type);
                            if (bow) ranged.invoke(null, player, living); else attack.invoke(null, player, living);
                            if ((selfEffect != null && !player.hasStatusEffect(selfEffect))
                                    || (targetEffect != null && !living.hasStatusEffect(targetEffect)))
                                throw new IllegalStateException("Socketed gem skill did not activate: " + type);
                            if (selfEffect != null) player.removeStatusEffect(selfEffect);
                            if (targetEffect != null) living.removeStatusEffect(targetEffect);
                            System.out.println("CMOBS_GEM_TIER" + gemTier + "_OK " + type);
                        }
                        System.out.println("CMOBS_GEM_TIER" + gemTier + "_MATRIX_OK");
                    } finally {
                        player.setStackInHand(Hand.MAIN_HAND, original);
                        reset.invoke(null, player);
                        breakChance.setFloat(smitherConfig, originalChance);
                    }
                }
                case "gemtierattributes" -> {
                    ItemStack test = new ItemStack(Items.IRON_SWORD);
                    test.getOrCreateNbt().putInt("GemSlots", 3);
                    net.minecraft.nbt.NbtList sockets = new net.minecraft.nbt.NbtList();
                    test.getOrCreateNbt().put("Gems", sockets);
                    sockets.add(new ItemStack(Registries.ITEM.get(new Identifier("smitherz","t1_ruby"))).writeNbt(new NbtCompound()));
                    double tierOne = test.getAttributeModifiers(EquipmentSlot.MAINHAND).get(EntityAttributes.GENERIC_ATTACK_DAMAGE).stream()
                            .filter(m -> m.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE).mapToDouble(EntityAttributeModifier::getValue).sum();
                    if (Math.abs(tierOne-.08) > .0001) throw new IllegalStateException("Tier I Ruby " + tierOne);
                    sockets.add(new ItemStack(Registries.ITEM.get(new Identifier("smitherz","t5_ruby"))).writeNbt(new NbtCompound()));
                    double two = test.getAttributeModifiers(EquipmentSlot.MAINHAND).get(EntityAttributes.GENERIC_ATTACK_DAMAGE).stream()
                            .filter(m -> m.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE).mapToDouble(EntityAttributeModifier::getValue).sum();
                    if (Math.abs(two-.20) > .0001) throw new IllegalStateException("Highest-tier primary and half-weight duplicate: "+two);
                    EntityAttribute posture = Registries.ATTRIBUTE.get(new Identifier("cmobs","posture_damage_multiplier"));
                    double postureBonus = test.getAttributeModifiers(EquipmentSlot.MAINHAND).get(posture).stream()
                            .filter(m -> m.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE).mapToDouble(EntityAttributeModifier::getValue).sum();
                    if (Math.abs(postureBonus-.10) > .0001) throw new IllegalStateException("Tier II cumulative posture bonus " + postureBonus);
                    double speed = test.getAttributeModifiers(EquipmentSlot.MAINHAND).get(EntityAttributes.GENERIC_ATTACK_SPEED).stream()
                            .filter(m -> m.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE).mapToDouble(EntityAttributeModifier::getValue).sum();
                    if (Math.abs(speed-.04) > .0001) throw new IllegalStateException("Tier IV cumulative speed " + speed);
                    sockets.add(new ItemStack(Registries.ITEM.get(new Identifier("smitherz","t2_ruby"))).writeNbt(new NbtCompound()));
                    double three = test.getAttributeModifiers(EquipmentSlot.MAINHAND).get(EntityAttributes.GENERIC_ATTACK_DAMAGE).stream()
                            .filter(m -> m.getOperation() == EntityAttributeModifier.Operation.MULTIPLY_BASE).mapToDouble(EntityAttributeModifier::getValue).sum();
                    if (Math.abs(three-.23) > .0001) throw new IllegalStateException("Third gem diminished rank " + three);
                    Class<?> helper = Class.forName("net.smitherz.util.UpgradeHelper");
                    Method max = helper.getMethod("getMaxGemSlots",ItemStack.class);
                    Method unlock = helper.getMethod("unlockNextSocket",ItemStack.class);
                    if ((int)max.invoke(null,test) != 5) throw new IllegalStateException("Default socket ceiling");
                    if (!(boolean)unlock.invoke(null,test) || !(boolean)unlock.invoke(null,test) || (boolean)unlock.invoke(null,test))
                        throw new IllegalStateException("Socket capacity enforcement");
                    System.out.println("CMOBS_GEM_TIER2_ATTRIBUTES_OK");
                }
                case "shadowphase" -> {
                    Class<?> upgrades = Class.forName("net.smitherz.util.UpgradeHelper");
                    Class<?> combo = Class.forName(PREFIX + "combat.ComboHandler");
                    ItemStack original = player.getMainHandStack();
                    ItemStack weapon = new ItemStack(Items.IRON_SWORD);
                    weapon.getOrCreateNbt().putInt("GemSlots", 1);
                    ItemStack gem = new ItemStack(Registries.ITEM.get(new Identifier("smitherz", "t1_amethyst")));
                    StatusEffect flow = Registries.STATUS_EFFECT.get(new Identifier("cmobs", "shadowflow"));
                    StatusEffect phase = Registries.STATUS_EFFECT.get(new Identifier("cmobs", "shadowphase"));
                    Object cfg = Class.forName("net.smitherz.init.ConfigInit").getField("CONFIG").get(null);
                    Field breakChance = cfg.getClass().getField("linkBreakChance");
                    float oldChance = breakChance.getFloat(cfg);
                    try {
                        breakChance.setFloat(cfg, 0);
                        if (!(boolean)upgrades.getMethod("addStackToUpgradeable", ItemStack.class, ItemStack.class, ItemStack.class)
                                .invoke(null, weapon, gem, ItemStack.EMPTY) || weapon.isEmpty())
                            throw new IllegalStateException("Amethyst socket failed");
                        player.setStackInHand(Hand.MAIN_HAND, weapon);
                        player.removeStatusEffect(flow);
                        player.removeStatusEffect(phase);
                        player.addStatusEffect(new StatusEffectInstance(flow, 100, 8));
                        combo.getMethod("increment", ServerPlayerEntity.class, int.class).invoke(null, player, 100);
                        registry.getMethod("runAttack", LivingEntity.class, Entity.class).invoke(null, player, living);
                        if (player.hasStatusEffect(flow) || !player.hasStatusEffect(phase))
                            throw new IllegalStateException("Shadowflow IX did not convert to Shadowphase");
                        System.out.println("CMOBS_GEM_SHADOWPHASE_TRANSITION_OK");
                    } finally {
                        player.removeStatusEffect(flow);
                        player.removeStatusEffect(phase);
                        player.setStackInHand(Hand.MAIN_HAND, original);
                        combo.getMethod("reset", ServerPlayerEntity.class).invoke(null, player);
                        breakChance.setFloat(cfg, oldChance);
                    }
                }
                case "ftbcreate", "ftbinvite", "ftbjoin", "ftbleave", "ftbally", "ftbunally" -> {
                    if (!(living instanceof ServerPlayerEntity peer)) throw new IllegalStateException("Expected second player");
                    String pkg = "dev.ftb.mods.ftbteams.api.";
                    Class<?> api = Class.forName(pkg+"FTBTeamsAPI");
                    Class<?> access = Class.forName(pkg+"FTBTeamsAPI$API");
                    Class<?> manager = Class.forName(pkg+"TeamManager");
                    Class<?> team = Class.forName(pkg+"Team");
                    Object mgr = access.getMethod("getManager").invoke(api.getMethod("api").invoke(null));
                    if (action.equals("ftbcreate")) {
                        // Public API; exercise the real party creation path rather
                        // than relying on an execute-as console command response.
                        Object created = manager.getMethod("createPartyTeam", ServerPlayerEntity.class,
                                String.class, String.class, Class.forName("dev.ftb.mods.ftblibrary.icon.Color4I"))
                                .invoke(mgr, player, "CMobsCI", "Disposable CI party", null);
                        if (!(boolean)team.getMethod("isPartyTeam").invoke(created))
                            throw new IllegalStateException("FTB create returned non-party");
                    } else {
                        String peerName = peer.getGameProfile().getName();
                        String command;
                        if (action.equals("ftbjoin")) {
                            Object ownerTeam = ((java.util.Optional<?>)manager.getMethod("getTeamForPlayerID",java.util.UUID.class)
                                    .invoke(mgr,peer.getUuid())).orElseThrow();
                            // TeamArgument resolves the short name, not a raw UUID.
                            command = "ftbteams party join "+team.getMethod("getShortName").invoke(ownerTeam);
                        } else {
                            command = switch (action) {
                                case "ftbinvite" -> "ftbteams party invite "+peerName;
                                case "ftbleave" -> "ftbteams party leave";
                                case "ftbally" -> "ftbteams party allies add "+peerName;
                                default -> "ftbteams party allies remove "+peerName;
                            };
                        }
                        int result = player.getServer().getCommandManager().getDispatcher().execute(command,player.getCommandSource());
                        if (result <= 0) throw new IllegalStateException("FTB command returned "+result+": "+command);
                    }
                    System.out.println("CMOBS_FTB_ACTION_OK "+action+" "+player.getGameProfile().getName());
                }
                case "integrationapi" -> {
                    Class<?> mobs = Class.forName(PREFIX + "data.CustomMobRegistry");
                    var world = player.getServerWorld();
                    Identifier mobId = new Identifier("cmobs_ci_mp", "skill_target");
                    Identifier skillId = new Identifier("cmobs_ci_mp", "melee");
                    Identifier missing = new Identifier("cmobs_ci_mp", "missing_skill");
                    var defined = registry.getMethod("isSkillDefined", Identifier.class);
                    var attach = registry.getMethod("tryAttachSkill", LivingEntity.class, Identifier.class);
                    if (!(boolean)defined.invoke(null, skillId) || (boolean)defined.invoke(null, missing))
                        throw new IllegalStateException("External skill definition lookup mismatch");
                    Entity created = (Entity)mobs.getMethod("create", Identifier.class,
                            net.minecraft.server.world.ServerWorld.class, net.minecraft.util.math.BlockPos.class, float.class)
                            .invoke(null,mobId,world,player.getBlockPos().add(0,0,2),0f);
                    if (!(created instanceof LivingEntity mob)) throw new IllegalStateException("Custom creation failed");
                    try {
                        var before = java.util.Set.copyOf(mob.getCommandTags());
                        if ((boolean)attach.invoke(null,mob,missing) || !before.equals(mob.getCommandTags()))
                            throw new IllegalStateException("Missing skill mutated entity");
                        if (!(boolean)attach.invoke(null,mob,skillId) || !(boolean)attach.invoke(null,mob,skillId)
                                || !mob.getCommandTags().contains("custom_skill_cmobs_ci_mp_melee")
                                || mob.getCommandTags().size() != before.size()+1)
                            throw new IllegalStateException("External attachment not idempotent");
                        if (!world.spawnNewEntityAndPassengers(mob)) throw new IllegalStateException("External spawn rejected");
                        mobs.getMethod("applyPostSpawn",Entity.class).invoke(null,mob);
                        mobs.getMethod("applyPostSpawn",Entity.class).invoke(null,mob);
                        if (!mob.getCommandTags().contains("cmobs_spawn_integrations_applied"))
                            throw new IllegalStateException("Post-spawn integration missing");
                        System.out.println("CMOBS_EXTERNAL_API_OK");
                    } finally { mob.discard(); }
                }
                case "ftbspell" -> {
                    Class<?> helper=Class.forName("net.spell_engine.utils.TargetHelper");
                    Class<?> intent=Class.forName("net.spell_engine.utils.TargetHelper$Intent");
                    Class<?> mode=Class.forName("net.spell_engine.utils.TargetHelper$TargetingMode");
                    Method relationMethod=helper.getMethod("getRelation",LivingEntity.class,Entity.class);
                    Object relation=relationMethod.invoke(null,player,living);
                    Object self=relationMethod.invoke(null,player,player);
                    Method allowed=helper.getMethod("actionAllowed",mode,intent,LivingEntity.class,Entity.class);
                    StringBuilder result=new StringBuilder("CMOBS_FTB_SPELL ").append(((Enum<?>)relation).name())
                            .append(" ").append(((Enum<?>)self).name());
                    for(String m:List.of("DIRECT","AREA"))
                        for(String i:List.of("HELPFUL","HARMFUL"))
                            result.append(" ").append(allowed.invoke(null,mode.getMethod("valueOf",String.class).invoke(null,m),
                                    intent.getMethod("valueOf",String.class).invoke(null,i),player,living));
                    System.out.println(result);
                }
                case "ftbstate" -> {
                    if (!(living instanceof ServerPlayerEntity peer)) throw new IllegalStateException("Expected second player");
                    String pkg = "dev.ftb.mods.ftbteams.api.";
                    Class<?> api = Class.forName(pkg+"FTBTeamsAPI");
                    Class<?> access = Class.forName(pkg+"FTBTeamsAPI$API");
                    Class<?> manager = Class.forName(pkg+"TeamManager");
                    Class<?> team = Class.forName(pkg+"Team");
                    Object mgr = access.getMethod("getManager").invoke(api.getMethod("api").invoke(null));
                    Method find = manager.getMethod("getTeamForPlayerID",java.util.UUID.class);
                    Object own = ((java.util.Optional<?>)find.invoke(mgr,player.getUuid())).orElseThrow();
                    Object theirs = ((java.util.Optional<?>)find.invoke(mgr,peer.getUuid())).orElseThrow();
                    Object id = team.getMethod("getId").invoke(own);
                    boolean same = id.equals(team.getMethod("getId").invoke(theirs));
                    boolean party = (boolean)team.getMethod("isPartyTeam").invoke(own);
                    Object rank = team.getMethod("getRankForPlayer",java.util.UUID.class).invoke(own,peer.getUuid());
                    if (!(rank instanceof Enum<?> value)) throw new IllegalStateException("Expected FTB rank enum");
                    System.out.println("CMOBS_FTB_STATE "+same+" "+party+" "+value.name()+" "+player.isTeammate(peer)+" "+id);
                }
                case "bloomteam" -> {
                    if (!(living instanceof ServerPlayerEntity ally)) throw new IllegalStateException("Expected second player");
                    if (player.squaredDistanceTo(ally)>64) throw new IllegalStateException("Players too far for Bloom probe");
                    Class<?> finishers = Class.forName(PREFIX+"skill.WeaponFinishers");
                    Method heal = finishers.getMethod("healBloomAllies",ServerPlayerEntity.class,float.class);
                    player.setHealth(player.getMaxHealth());
                    float original = ally.getHealth();
                    try {
                        ally.setHealth(Math.max(1,ally.getMaxHealth()-8));
                        float before = ally.getHealth();
                        Class<?> relation = Class.forName(PREFIX+"compat.CombatAllies");
                        boolean allied = (boolean)relation.getMethod("allied",LivingEntity.class,LivingEntity.class).invoke(null,player,ally);
                        heal.invoke(null,player,4f);
                        if (allied ? ally.getHealth()<=before : ally.getHealth()!=before)
                            throw new IllegalStateException("Bloom team policy mismatch");
                        System.out.println("CMOBS_BLOOM_TEAM_"+(allied?"ALLY":"NEUTRAL")+"_OK");
                    } finally { ally.setHealth(original); }
                }
                case "evolvedstorm", "evolvedmagma", "evolvedfrost", "evolvedradial", "evolveddiamond", "evolvedgrowth", "evolvedhunt", "evolvedblur", "evolvedarcane" -> {
                    String family = switch(action) {
                        case "evolvedstorm", "evolvedradial" -> "citrine";
                        case "evolvedmagma" -> "topaz";
                        case "evolveddiamond" -> "diamond";
                        case "evolvedgrowth" -> "emerald";
                        case "evolvedhunt" -> "jade";
                        case "evolvedblur" -> "amethyst";
                        case "evolvedarcane" -> "sapphire";
                        default -> "tanzanite";
                    };
                    int tier = action.equals("evolvedradial") ? 3 : 5;
                    Class<?> helper = Class.forName("net.spell_engine.internals.SpellHelper");
                    Class<?> actionClass = Class.forName("net.spell_engine.internals.casting.SpellCast$Action");
                    Object release = java.util.Arrays.stream(actionClass.getEnumConstants())
                            .filter(value -> value.toString().equals("RELEASE")).findFirst().orElseThrow();
                    Identifier id = new Identifier("cmobs","sword_finisher");
                    var sword = new ItemStack(Items.IRON_SWORD);
                    var sockets = new net.minecraft.nbt.NbtList();
                    for(String socketFamily:action.equals("evolvedgrowth")?List.of("emerald","ruby"):List.of(family)) {
                        var gem = Registries.ITEM.get(new Identifier("smitherz","t"+tier+"_"+socketFamily));
                        if(gem==Items.AIR) throw new IllegalStateException("Missing installed gem "+socketFamily);
                        sockets.add(new ItemStack(gem).writeNbt(new NbtCompound()));
                    }
                    sword.getOrCreateNbt().putInt("GemSlots",sockets.size());
                    sword.getOrCreateNbt().put("Gems",sockets);
                    player.setStackInHand(Hand.MAIN_HAND,sword);
                    Class<?> combo = Class.forName(PREFIX+"combat.ComboHandler");
                    combo.getMethod("reset",ServerPlayerEntity.class).invoke(null,player);
                    StatusEffect flow = Registries.STATUS_EFFECT.get(new Identifier("cmobs","flow"));
                    player.addStatusEffect(new StatusEffectInstance(flow,200,4));
                    combo.getMethod("increment",ServerPlayerEntity.class,int.class).invoke(null,player,8);
                    if(!(boolean)registry.getMethod("canAttemptSpellCast",ServerPlayerEntity.class,Identifier.class).invoke(null,player,id))
                        throw new IllegalStateException("Expected eligible real finisher "+family);
                    if(action.equals("evolvedfrost")) {
                        living.addStatusEffect(new StatusEffectInstance(Registries.STATUS_EFFECT.get(
                            new Identifier("cmobs","soulchill")),200,2),player);
                    }
                    helper.getMethod("performSpell",net.minecraft.world.World.class,PlayerEntity.class,
                        Identifier.class,List.class,actionClass,float.class)
                        .invoke(null,player.getWorld(),player,id,List.of(player),release,1f);
                    if((int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player)!=0 || player.hasStatusEffect(flow))
                        throw new IllegalStateException("Actual finisher did not spend combo/Flow");
                    System.out.println("CMOBS_EVOLVED_RELEASE "+action+" "+player.getServer().getTicks());
                }
                case "huntshot", "huntmiss", "huntkill" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    Object state=((Map<?,?>)getField(finishers,"EVOLUTIONS",null)).get(player.getUuid());
                    Object mark=((Map<?,?>)getField(finishers,"MARKS",null)).get(player.getUuid());
                    if(state==null || mark==null || !living.getUuid().equals(getField(mark.getClass(),"target",mark)))
                        throw new IllegalStateException("Hunt has no expected live mark");
                    int before=((Number)getField(state.getClass(),"huntHits",state)).intValue();
                    Class<?> combo=Class.forName(PREFIX+"combat.ComboHandler");
                    Method miss=combo.getMethod("recordProjectileMiss",net.minecraft.entity.projectile.ProjectileEntity.class);
                    ArrowEntity arrow=new ArrowEntity(player.getWorld(),player);
                    if(action.equals("huntmiss")) {
                        miss.invoke(null,arrow);
                        int once=((Number)getField(state.getClass(),"huntHits",state)).intValue();
                        miss.invoke(null,arrow);
                        int twice=((Number)getField(state.getClass(),"huntHits",state)).intValue();
                        if(before<2 || once!=before-2 || twice!=once)
                            throw new IllegalStateException("Duplicate miss or incorrect penalty: "+before+" "+once+" "+twice);
                        System.out.println("CMOBS_HUNT_MISS_ONCE_OK "+before+" "+once);
                    } else {
                        // Use actual arrow DamageSource through LivingEntity.damage.
                        // This is a server damage/callback witness, not an input/flight simulation.
                        if(!player.getMainHandStack().isOf(Items.STICK))
                            player.setStackInHand(Hand.MAIN_HAND,new ItemStack(Items.STICK));
                        if(action.equals("huntkill")) living.setHealth(1);
                        float hp=living.getHealth();
                        boolean applied=living.damage(player.getDamageSources().arrow(arrow,player),4);
                        int after=((Number)getField(state.getClass(),"huntHits",state)).intValue();
                        if(!applied || living.getHealth()>=hp)
                            throw new IllegalStateException("Marked arrow damage rejected");
                        if(action.equals("huntshot")) {
                            if(after!=Math.min(5,before+1)) throw new IllegalStateException("Arrow after swap did not build Hunt: "+before+"->"+after);
                            miss.invoke(null,arrow);
                            if(((Number)getField(state.getClass(),"huntHits",state)).intValue()!=after)
                                throw new IllegalStateException("Accepted projectile recorded false miss");
                            System.out.println("CMOBS_HUNT_SHOT_OK "+after+" "+(hp-living.getHealth())+" "+player.getServer().getTicks());
                        } else {
                            Object moved=((Map<?,?>)getField(finishers,"MARKS",null)).get(player.getUuid());
                            if(living.isAlive() || moved==null || living.getUuid().equals(getField(moved.getClass(),"target",moved))
                                || !getField(mark.getClass(),"expires",mark).equals(getField(moved.getClass(),"expires",moved))
                                || after!=before/2) throw new IllegalStateException("Hunt kill transfer failed: "+before+" "+after);
                            System.out.println("CMOBS_HUNT_TRANSFER_OK "+after+" "+getField(moved.getClass(),"target",moved));
                        }
                    }
                    arrow.discard();
                }
                case "blurdodge" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    Class<?> combo=Class.forName(PREFIX+"combat.ComboHandler");
                    combo.getMethod("increment",ServerPlayerEntity.class,int.class).invoke(null,player,1);
                    int before=(int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player);
                    var origin=player.getPos();
                    var actionData=new com.google.gson.JsonObject();
                    actionData.addProperty("distance",1.5);
                    Method dodge=registry.getDeclaredMethod("dodge",net.minecraft.server.world.ServerWorld.class,
                        LivingEntity.class,DamageSource.class,com.google.gson.JsonObject.class);
                    dodge.setAccessible(true);
                    dodge.invoke(null,player.getServerWorld(),player,player.getDamageSources().mobAttack(living),actionData);
                    var pulses=(Map<?,?>)getField(finishers,"PULSES",null);
                    Object blur=null;
                    for(var entry:pulses.entrySet()) {
                        Object key=entry.getKey();
                        if(player.getUuid().equals(getField(key.getClass(),"owner",key))
                            && "blur".equals(getField(key.getClass(),"family",key))) blur=entry.getValue();
                    }
                    if(player.getPos().squaredDistanceTo(origin)<1 || blur==null
                        || !origin.equals(getField(blur.getClass(),"center",blur))
                        || (int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player)!=before)
                        throw new IllegalStateException("Blur did not leave origin pulse/retain combo on actual dodge");
                    System.out.println("CMOBS_BLUR_DODGE_OK "+before+" "+player.getPos().distanceTo(origin));
                }
                case "combustionimpact" -> {
                    Class<?> effects=Class.forName(PREFIX+"effect.ModStatusEffects");
                    Class<?> combo=Class.forName(PREFIX+"combat.ComboHandler");
                    StatusEffect combustion=Registries.STATUS_EFFECT.get(new Identifier("cmobs","combustion"));
                    var peers=player.getServerWorld().getEntitiesByClass(LivingEntity.class,living.getBoundingBox().expand(4),
                        e->e.getCommandTags().contains("cmobs_ci_evolved_nearby") && e.isAlive());
                    var controls=player.getServerWorld().getEntitiesByClass(LivingEntity.class,living.getBoundingBox().expand(4),
                        e->e.getCommandTags().contains("cmobs_ci_evolved_friendly") && e.isAlive());
                    if(peers.size()!=1 || controls.size()!=1) throw new IllegalStateException("Missing combustion controls");
                    LivingEntity peer=peers.get(0), control=controls.get(0);
                    float before=living.getHealth(),near=peer.getHealth(),friendly=control.getHealth();
                    int count=(int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player);
                    if(!living.addStatusEffect(new StatusEffectInstance(combustion,100,1),player))
                        throw new IllegalStateException("Could not apply attributed combustion");
                    boolean consumed=(boolean)effects.getMethod("detonateCombustion",LivingEntity.class).invoke(null,living);
                    if(!consumed || living.hasStatusEffect(combustion) || living.getHealth()>=before
                        || peer.getHealth()>=near || control.getHealth()!=friendly
                        || (int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player)!=count)
                        throw new IllegalStateException("Combustion actual detonation witness: "+before+"->"+living.getHealth()
                            +" near "+near+"->"+peer.getHealth()+" control "+friendly+"->"+control.getHealth());
                    System.out.println("CMOBS_COMBUSTION_ACTUAL_IMPACT_OK "+living.getHealth()+" "+peer.getHealth()+" "+control.getHealth());
                }
                case "arcaneinjure" -> {
                    if(!(living instanceof ServerPlayerEntity)) throw new IllegalStateException("Expected allied player");
                    living.setHealth(5);
                    System.out.println("CMOBS_ARCANE_INJURED_OK");
                }
                case "arcanedamage", "arcaneheal", "arcanefull", "arcanestate" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    Object state=((Map<?,?>)getField(finishers,"EVOLUTIONS",null)).get(player.getUuid());
                    if(state==null) throw new IllegalStateException("Missing active Arcane evolution");
                    var echoes=(Map<?,?>)getField(finishers,"ECHOES",null);
                    Class<?> combo=Class.forName(PREFIX+"combat.ComboHandler");
                    if(!action.equals("arcanestate")) {
                        boolean healing=!action.equals("arcanedamage");
                        int before=((Number)getField(state.getClass(),"arcaneCharges",state)).intValue();
                        if(action.equals("arcanefull")) living.setHealth(living.getMaxHealth());
                        float hp=living.getHealth();
                        boolean accepted=arcaneImpact(player,living,healing);
                        float delta=healing?living.getHealth()-hp:hp-living.getHealth();
                        if(action.equals("arcanefull")) {
                            if(delta!=0 || before!=((Number)getField(state.getClass(),"arcaneCharges",state)).intValue()
                                || echoes.containsKey(player.getUuid())) throw new IllegalStateException("Full-health heal charged Arcane");
                            System.out.println("CMOBS_ARCANE_FULL_HEALTH_CONTROL_OK");
                        } else {
                            if(!accepted || !(delta>0)) throw new IllegalStateException("Native spell did not change health: "+accepted+" "+delta);
                            System.out.println("CMOBS_ARCANE_NATIVE_IMPACT_OK "+delta);
                        }
                    }
                    System.out.println("CMOBS_ARCANE_STATE "+((Number)getField(state.getClass(),"arcaneCharges",state)).intValue()
                        +" "+echoes.containsKey(player.getUuid())+" "+living.getHealth()+" "
                        +combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player)+" "+player.getServer().getTicks());
                }
                case "aiprofilestart" -> {
                    if(!Boolean.getBoolean("cmobs.ci.aiProfile") || aiSampleIndex>=0)
                        throw new IllegalStateException("AI profile sampler unavailable/busy");
                    aiTickStarted=0;
                    aiSampleIndex=0;
                    System.out.println("CMOBS_AI_PROFILE_STARTED");
                }
                case "aiprofilepopulation" -> {
                    // Test-only loaded-world population, not a radius-limited
                    // selector that could mistake a wandering mob for a loss.
                    var mobs=new java.util.ArrayList<net.minecraft.entity.mob.MobEntity>();
                    for(Entity entity:player.getServerWorld().iterateEntities()) {
                        if(entity instanceof net.minecraft.entity.mob.MobEntity mob
                            && mob.isAlive() && !mob.isAiDisabled()
                            && mob.getCommandTags().contains("cmobs_ci_active_ai")) mobs.add(mob);
                    }
                    long engaged=mobs.stream().filter(mob->mob.getTarget()==player).count();
                    long timed=mobs.stream().filter(mob->mob.hasStatusEffect(StatusEffects.GLOWING)).count();
                    System.out.println("CMOBS_AI_PROFILE_POPULATION "+mobs.size()+" "+engaged+" "+timed+" "+player.getServer().getTicks());
                }
                case "aiactive" -> {
                    if(!(living instanceof net.minecraft.entity.mob.MobEntity mob))
                        throw new IllegalStateException("Expected real AI mob");
                    if(mob.isAiDisabled() || !mob.isAlive())
                        throw new IllegalStateException("AI fixture disabled or dead");
                    System.out.println("CMOBS_AI_STATE "+mob.getUuid()+" "+(mob.getTarget()==player)+" "
                        +mob.hasStatusEffect(StatusEffects.GLOWING)+" "+mob.distanceTo(player)+" "+player.getServer().getTicks());
                }
                case "evolvedclock" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    var states=(Map<?,?>)getField(finishers,"EVOLUTIONS",null);
                    Object state=states.get(player.getUuid());
                    double force=state==null ? 0 : ((Number)getField(state.getClass(),"storedForce",state)).doubleValue();
                    System.out.println("CMOBS_EVOLVED_CLOCK "+player.getServer().getTicks()+" "
                        +player.getAttackCooldownProgress(.5f)+" "+force);
                }
                case "evolveddefend", "evolvedreject", "evolvedattack" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    var states=(Map<?,?>)getField(finishers,"EVOLUTIONS",null);
                    Object state=states.get(player.getUuid());
                    if(state==null) throw new IllegalStateException("Missing active Juggernaut");
                    double before=((Number)getField(state.getClass(),"storedForce",state)).doubleValue();
                    float hp=living.getHealth();
                    if(action.equals("evolveddefend")) {
                        player.setStackInHand(Hand.OFF_HAND,new ItemStack(Items.SHIELD));
                        player.setCurrentHand(Hand.OFF_HAND);
                        handler.getMethod("armParryBlock",PlayerEntity.class,ItemStack.class)
                            .invoke(null,player,player.getOffHandStack());
                        float playerHp=player.getHealth();
                        float absorption=player.getAbsorptionAmount();
                        try {
                            boolean applied=player.damage(player.getDamageSources().mobAttack(living),12);
                            // Releasing the shield normally consumes the parry counter.
                            // Observe it while the shield is still active.
                            boolean counter=contains("PARRY_COUNTER_WINDOWS",player.getUuid());
                            double after=((Number)getField(state.getClass(),"storedForce",state)).doubleValue();
                            if(applied || player.getHealth()!=playerHp || player.getAbsorptionAmount()!=absorption
                                || !counter || !(after>before && after<=40))
                                throw new IllegalStateException("Real parry witness: applied="+applied
                                    +" health="+playerHp+"->"+player.getHealth()+" absorption="+absorption+"->"+player.getAbsorptionAmount()
                                    +" counter="+counter+" force="+before+"->"+after);
                            System.out.println("CMOBS_JUGGERNAUT_DEFENCE_OK "+before+" "+after);
                        } finally { player.stopUsingItem(); }
                    } else {
                        if(before<=0 || player.getAttackCooldownProgress(.5f)<.99f)
                            throw new IllegalStateException("Expected charged, ready primary attack");
                        if(action.equals("evolvedreject")) {
                            boolean invulnerable=living.isInvulnerable();
                            try {
                                living.setInvulnerable(true);
                                player.attack(living);
                            } finally {living.setInvulnerable(invulnerable);}
                            double after=((Number)getField(state.getClass(),"storedForce",state)).doubleValue();
                            if(living.getHealth()!=hp || after!=before)
                                throw new IllegalStateException("Rejected primary consumed charge or damaged target");
                            System.out.println("CMOBS_JUGGERNAUT_REJECT_OK "+after);
                        } else {
                            // Observe native melee health loss; do not invoke the finisher's
                            // damage modifier or onMeleeHit manually as in the older probe.
                            player.attack(living);
                            double after=((Number)getField(state.getClass(),"storedForce",state)).doubleValue();
                            if(!(living.getHealth()<hp) || after!=0)
                                throw new IllegalStateException("Accepted primary did not damage and consume charge");
                            System.out.println("CMOBS_JUGGERNAUT_PRIMARY_OK "+(hp-living.getHealth())+" "+before+" "+after);
                        }
                    }
                }
                case "evolvedgrowthhit" -> {
                    StatusEffect entangled=Registries.STATUS_EFFECT.get(new Identifier("cmobs","entangled"));
                    var nearby=player.getServerWorld().getEntitiesByClass(LivingEntity.class,living.getBoundingBox().expand(3),
                        entity->entity.getCommandTags().contains("cmobs_ci_evolved_nearby") && entity.isAlive());
                    if(nearby.size()!=1 || !living.hasStatusEffect(entangled) || nearby.get(0).hasStatusEffect(entangled))
                        throw new IllegalStateException("Expected marked primary and fresh unmarked nearby mob");
                    LivingEntity peer=nearby.get(0);
                    Class<?> posture=Class.forName(PREFIX+"combat.MobPostureHandler");
                    Map<?,?> damage=(Map<?,?>)getField(posture,"POSTURE_DAMAGE",null);
                    Map<?,?> stagger=(Map<?,?>)getField(posture,"STAGGER_WINDOWS",null);
                    if(damage.containsKey(peer.getUuid()) || stagger.containsKey(peer.getUuid()))
                        throw new IllegalStateException("Fresh splash control already has posture state");
                    player.removeStatusEffect(StatusEffects.ABSORPTION);
                    player.setAbsorptionAmount(0);
                    player.setHealth(player.getMaxHealth()-1);
                    float before=player.getHealth(), hp=living.getHealth();
                    player.attack(living);
                    Number splash=(Number)damage.get(peer.getUuid());
                    if(living.getHealth()>=hp || player.getHealth()<=before || player.getAbsorptionAmount()<=0
                        || !peer.hasStatusEffect(entangled))
                        throw new IllegalStateException("Wildgrowth hit/heal/overflow/spread missing: "+living.getHealth()
                            +" "+player.getHealth()+" "+player.getAbsorptionAmount()+" "+peer.hasStatusEffect(entangled));
                    if((splash==null || splash.doubleValue()<=0) && !stagger.containsKey(peer.getUuid()))
                        throw new IllegalStateException("Stampede did not apply nearby posture damage");
                    System.out.println("CMOBS_WILDGROWTH_STAMPEDE_OK "+player.getHealth()+" "+player.getAbsorptionAmount()+" "+splash);
                }
                case "evolvedsnapshot" -> {
                    Class<?> finishers=Class.forName(PREFIX+"skill.WeaponFinishers");
                    var pulses=(Map<?,?>)getField(finishers,"PULSES",null);
                    var bombs=(Map<?,?>)getField(finishers,"BOMBS",null);
                    Object pending=bombs.get(player.getUuid());
                    int bombCount=pending instanceof List<?> list ? list.size():0;
                    boolean storm=false,radial=false,topaz=false;
                    for(Object key:pulses.keySet()) {
                        if(!player.getUuid().equals(getField(key.getClass(),"owner",key))) continue;
                        String family=(String)getField(key.getClass(),"family",key);
                        storm |= family.equals("thunderstorm");
                        radial |= family.equals("citrine");
                        topaz |= family.equals("topaz");
                    }
                    int combo=(int)Class.forName(PREFIX+"combat.ComboHandler")
                        .getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player);
                    System.out.println("CMOBS_EVOLVED_STATE "+living.getUuid()+" "+living.getHealth()+" "
                        +living.hasStatusEffect(StatusEffects.SLOWNESS)+" "
                        +living.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","combustion")))+" "
                        +living.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","soulchill")))+" "
                        +living.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","vulnerable")))+" "
                        +player.hasStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","kindle")))+" "
                        +storm+" "+radial+" "+topaz+" "+bombCount+" "+combo+" "+player.getServer().getTicks());
                }
                case "realrelease" -> {
                    Class<?> helper = Class.forName("net.spell_engine.internals.SpellHelper");
                    Class<?> actionClass = Class.forName("net.spell_engine.internals.casting.SpellCast$Action");
                    Object release = java.util.Arrays.stream(actionClass.getEnumConstants())
                            .filter(value -> value.toString().equals("RELEASE")).findFirst().orElseThrow();
                    Identifier id = new Identifier("cmobs", "sword_finisher");
                    Method cast = helper.getMethod("performSpell", net.minecraft.world.World.class, PlayerEntity.class,
                            Identifier.class, List.class, actionClass, float.class);
                    Class<?> combo = Class.forName(PREFIX + "combat.ComboHandler");
                    Method can = registry.getMethod("canAttemptSpellCast", ServerPlayerEntity.class, Identifier.class);
                    Method reset = combo.getMethod("reset",ServerPlayerEntity.class);
                    Method count = combo.getMethod("getCombo",ServerPlayerEntity.class);
                    StatusEffect flow = Registries.STATUS_EFFECT.get(new Identifier("cmobs","flow"));
                    ItemStack sword = player.getMainHandStack();
                    if (!sword.isOf(Items.IRON_SWORD)) throw new IllegalStateException("Expected held iron sword");
                    var sockets = new net.minecraft.nbt.NbtList();
                    for (String family : List.of("diamond","sapphire","citrine","amethyst","ruby"))
                        sockets.add(new ItemStack(Registries.ITEM.get(new Identifier("smitherz","t5_"+family))).writeNbt(new NbtCompound()));
                    sword.getOrCreateNbt().putInt("GemSlots",5);
                    sword.getOrCreateNbt().put("Gems",sockets);
                    player.removeStatusEffect(flow);
                    player.removeStatusEffect(StatusEffects.ABSORPTION);
                    reset.invoke(null,player);
                    if ((boolean)can.invoke(null,player,id)) throw new IllegalStateException("Finisher accepted without Flow/combo");
                    player.addStatusEffect(new StatusEffectInstance(flow,1200,4));
                    if ((boolean)can.invoke(null,player,id)) throw new IllegalStateException("Finisher accepted without combo");
                    combo.getMethod("increment",ServerPlayerEntity.class,int.class).invoke(null,player,8);
                    if (!(boolean)can.invoke(null,player,id)) throw new IllegalStateException("Finisher rejected with Flow V and combo 8");
                    cast.invoke(null,player.getWorld(),player,id,List.of(player),release,1.0F);
                    if ((int)count.invoke(null,player) != 0 || player.hasStatusEffect(flow))
                        throw new IllegalStateException("Production finisher did not consume combo and Flow");
                    System.out.println("CMOBS_SPELL_ENGINE_RELEASE_API_OK");
                }
                case "finisherreleasecheck" -> {
                    if (!player.hasStatusEffect(StatusEffects.ABSORPTION) || player.getAbsorptionAmount() <= 0)
                        throw new IllegalStateException("Delayed Diamond Bulwark did not release");
                    StatusEffect bulwark = Registries.STATUS_EFFECT.get(new Identifier("cmobs","bulwark"));
                    StatusEffect rubySurge = Registries.STATUS_EFFECT.get(new Identifier("cmobs","ruby_surge"));
                    if (!player.hasStatusEffect(bulwark) || !player.hasStatusEffect(rubySurge))
                        throw new IllegalStateException("Ruby/Diamond advanced effects missing");
                    player.removeStatusEffect(bulwark);
                    player.removeStatusEffect(rubySurge);
                    StatusEffect surge = Registries.STATUS_EFFECT.get(new Identifier("cmobs","arcane_surge"));
                    StatusEffect ward = Registries.STATUS_EFFECT.get(new Identifier("cmobs","mana_ward"));
                    if (!player.hasStatusEffect(surge) || !player.hasStatusEffect(ward))
                        throw new IllegalStateException("Sapphire did not release");
                    Class<?> finishers = Class.forName(PREFIX+"skill.WeaponFinishers");
                    var pulses = (Map<?,?>)getField(finishers,"PULSES",null);
                    var evolutions = (Map<?,?>)getField(finishers,"EVOLUTIONS",null);
                    Object evolved = evolutions.get(player.getUuid());
                    if (evolved == null || ((Map<?,?>)getField(evolved.getClass(),"families",evolved)).size()!=4)
                        throw new IllegalStateException("Tier V family release state missing");
                    if (pulses.size()!=2) throw new IllegalStateException("Expected one Citrine and one Amethyst pulse: "+pulses.size());
                    boolean thunderstorm=false,overload=false;
                    for (Object key:pulses.keySet()) {
                        String family=(String)getField(key.getClass(),"family",key);
                        thunderstorm |= family.equals("thunderstorm");
                        overload |= family.equals("citrine");
                    }
                    if(!thunderstorm || overload) throw new IllegalStateException("Tier V Citrine must replace radial overload with thunderstorm");
                    System.out.println("CMOBS_THUNDERSTORM_RELEASE_OK");
                    // Exercise the stored-force path with real server entities, while retaining the same release fixture.
                    if (living instanceof net.minecraft.entity.mob.MobEntity) {
                        var incoming=player.getDamageSources().mobAttack(living);
                        finishers.getMethod("onDefended",ServerPlayerEntity.class,net.minecraft.entity.damage.DamageSource.class,float.class,boolean.class)
                            .invoke(null,player,incoming,12f,true);
                        double stored=((Number)getField(evolved.getClass(),"storedForce",evolved)).doubleValue();
                        if(stored<=0 || stored>40) throw new IllegalStateException("Juggernaut charge not bounded");
                        var attack=player.getDamageSources().playerAttack(player);
                        float boosted=(float)finishers.getMethod("juggernautDamage",LivingEntity.class,net.minecraft.entity.damage.DamageSource.class,float.class)
                            .invoke(null,living,attack,5f);
                        if(boosted<=5) throw new IllegalStateException("Juggernaut primary damage not increased");
                        finishers.getMethod("onMeleeHit",ServerPlayerEntity.class,LivingEntity.class).invoke(null,player,living);
                        if(((Number)getField(evolved.getClass(),"storedForce",evolved)).doubleValue()!=0)
                            throw new IllegalStateException("Juggernaut charge not consumed");
                    }
                    player.removeStatusEffect(surge);
                    player.removeStatusEffect(ward);
                    Class<?> combo = Class.forName(PREFIX+"combat.ComboHandler");
                    if ((int)combo.getMethod("getCombo",ServerPlayerEntity.class).invoke(null,player) != 0)
                        throw new IllegalStateException("Finisher regenerated combo");
                    combo.getMethod("increment",ServerPlayerEntity.class,int.class).invoke(null,player,8);
                    StatusEffect flow = Registries.STATUS_EFFECT.get(new Identifier("cmobs","flow"));
                    player.addStatusEffect(new StatusEffectInstance(flow,200,4));
                    if ((boolean)registry.getMethod("canAttemptSpellCast",ServerPlayerEntity.class,Identifier.class)
                            .invoke(null,player,new Identifier("cmobs","sword_finisher")))
                        throw new IllegalStateException("Shared cooldown not enforced");
                    player.removeStatusEffect(flow);
                    player.removeStatusEffect(StatusEffects.ABSORPTION);
                    combo.getMethod("reset",ServerPlayerEntity.class).invoke(null,player);
                    player.setStackInHand(Hand.MAIN_HAND,new ItemStack(Items.IRON_SWORD));
                    // Validate owner data on the actual entity NBT contract, not a simulated model.
                    var combustion = Registries.STATUS_EFFECT.get(new Identifier("cmobs","combustion"));
                    living.removeStatusEffect(combustion);
                    living.addStatusEffect(new StatusEffectInstance(combustion,40,1),player);
                    NbtCompound saved = living.writeNbt(new NbtCompound());
                    if (!saved.containsUuid("CMobsCombustionOwner") || !saved.getUuid("CMobsCombustionOwner").equals(player.getUuid()))
                        throw new IllegalStateException("Combustion source not persisted");
                    living.removeStatusEffect(combustion);
                    NbtCompound cleared = living.writeNbt(new NbtCompound());
                    if (cleared.contains("CMobsCombustionOwner")) throw new IllegalStateException("Removed combustion retained owner");
                    finishers.getMethod("disconnected",UUID.class).invoke(null,player.getUuid());
                    if (!pulses.isEmpty() || evolutions.containsKey(player.getUuid())) throw new IllegalStateException("Released effects retained after cleanup");
                    player.removeStatusEffect(Registries.STATUS_EFFECT.get(new Identifier("cmobs","shadowphase")));
                    System.out.println("CMOBS_GEM_FINISHER_RELEASE_OK");
                }
                case "combatreset" -> {
                    // Isolate the real combat cases from the intentionally long display fixture.
                    configure("playerPostureRegenDelayTicks", 60);
                    configure("playerStaggerTicks", 40);
                    for (String name : List.of("POSTURE_HEALTH", "POSTURE_DAMAGE", "POSTURE_REGEN_DELAYS",
                            "STAGGER_WINDOWS", "STAGGER_COOLDOWNS", "COMBAT_WINDOWS",
                            "POSTURE_INVULNERABILITY_WINDOWS", "PARRY_COUNTER_WINDOWS",
                            "LAST_TAKEN_POSTURE_DAMAGE_TICKS")) {
                        ((Map<?,?>)getField(handler, name, null)).remove(player.getUuid());
                    }
                    for (String name : List.of("STAGGERED_BLOCKS", "SUCCESSFUL_BLOCKS", "ACTIVE_PARRY_BLOCKS", "ARMED_WEAPON_BLOCKS")) {
                        ((java.util.Set<?>)getField(handler, name, null)).remove(player.getUuid());
                    }
                    player.clearStatusEffects();
                    player.stopUsingItem();
                    player.setHealth(player.getMaxHealth());
                }
                case "startblock" -> {
                    player.stopUsingItem();
                    player.setStackInHand(Hand.OFF_HAND, new ItemStack(Items.SHIELD));
                }
                case "blockstate" -> {
                    double window = ((Number)config.getClass().getField("shieldParryWindowTicks").get(config)).doubleValue();
                    System.out.println("CMOBS_BLOCK_STATE " + player.isUsingItem() + " "
                            + player.getItemUseTime() + " " + Math.round(window));
                }
                case "parry", "block", "unblocked" -> {
                    if (action.equals("parry")) {
                        player.setStackInHand(Hand.OFF_HAND, new ItemStack(Items.SHIELD));
                        player.setCurrentHand(Hand.OFF_HAND);
                        handler.getMethod("armParryBlock", PlayerEntity.class, ItemStack.class)
                                .invoke(null, player, player.getOffHandStack());
                    } else if (action.equals("unblocked")) {
                        player.stopUsingItem();
                    }
                    double before = number("POSTURE_DAMAGE", player.getUuid());
                    double attackerBefore = number("POSTURE_DAMAGE", living.getUuid());
                    float health = player.getHealth();
                    int durability = player.getOffHandStack().getDamage();
                    System.out.println("CMOBS_COMBAT_BEFORE " + action + " using=" + player.isUsingItem()
                            + " useTicks=" + player.getItemUseTime() + " posture=" + before
                            + " health=" + health + " durability=" + durability);
                    boolean applied = player.damage(living instanceof PlayerEntity attacker ? player.getWorld().getDamageSources().playerAttack(attacker) : player.getWorld().getDamageSources().mobAttack(living), 6);
                    double after = number("POSTURE_DAMAGE", player.getUuid());
                    double attackerAfter = number("POSTURE_DAMAGE", living.getUuid());
                    System.out.println("CMOBS_COMBAT_AFTER " + action + " applied=" + applied
                            + " posture=" + after + " health=" + player.getHealth()
                            + " durability=" + player.getOffHandStack().getDamage());
                    if (action.equals("parry")) {
                        if (applied || player.getHealth() != health || !contains("PARRY_COUNTER_WINDOWS", player.getUuid())
                                || !contains("POSTURE_INVULNERABILITY_WINDOWS", player.getUuid())
                                || attackerAfter <= attackerBefore)
                            throw new IllegalStateException("Parry did not cancel damage and punish attacker");
                    } else if (action.equals("block")) {
                        if (applied || player.getHealth() != health || after <= before
                                || player.getOffHandStack().getDamage() <= durability)
                            throw new IllegalStateException("Block did not absorb damage and consume posture/durability");
                    } else if (!applied || player.getHealth() >= health || after <= before) {
                        throw new IllegalStateException("Unblocked hit did not damage health and posture");
                    }
                    System.out.println("CMOBS_COMBAT_PROBE " + action + " " + before + " " + after
                            + " " + health + " " + player.getHealth());
                    if (!action.equals("block")) player.stopUsingItem();
                }
                case "snapshot" -> {}
                default -> throw new IllegalArgumentException(action);
            }
            System.out.println("CMOBS_SKILL_PROBE " + action + " " + amp(player, StatusEffects.SPEED)
                    + " " + amp(player, StatusEffects.STRENGTH) + " " + amp(player, StatusEffects.HASTE)
                    + " " + amp(living, StatusEffects.RESISTANCE));
            return 1;
        } catch (Exception e) {
            e.printStackTrace();
            System.out.println("CMOBS_PROBE_FAILURE " + action + " " + e);
            throw new IllegalStateException("Skill test command failed", e);
        }
    }
    private static int amp(LivingEntity entity, StatusEffect effect) {
        StatusEffectInstance instance = entity.getStatusEffect(effect);
        return instance == null ? -1 : instance.getAmplifier();
    }
    private static int execute(ServerPlayerEntity player, String action) {
        try {
            switch (action) {
                case "partial", "stagger" -> {
                    Method m = handler.getMethod("applySkillPostureDamage", PlayerEntity.class, double.class, boolean.class);
                    m.invoke(null, player, action.equals("partial") ? 15.0 : 100000.0, true);
                }
                case "longDisplay" -> {
                    configure("playerPostureRegenDelayTicks", 1200);
                    configure("playerStaggerTicks", 1800);
                }
                case "hideSelf" -> configure("showSelfOverheadPostureDebugBar", false);
                case "showSelf" -> configure("showSelfOverheadPostureDebugBar", true);
                case "snapshot" -> {}
                default -> throw new IllegalArgumentException(action);
            }
            UUID id = player.getUuid();
            double health = number("POSTURE_HEALTH", id);
            double damage = number("POSTURE_DAMAGE", id);
            boolean stagger = contains("STAGGER_WINDOWS", id);
            boolean visible = player.isAlive() && !player.isSpectator() && (stagger || health > 0 || contains("COMBAT_WINDOWS", id)
                    || contains("POSTURE_REGEN_DELAYS", id));
            int percent = stagger ? 0 : health > 0 ? (int)Math.round(Math.max(0, Math.min(1, 1 - damage / health)) * 100) : 100;
            System.out.println("CMOBS_POSTURE_TRUTH " + player.getName().getString() + " "
                    + percent + " " + visible + " " + stagger);
            return 1;
        } catch (Exception e) { throw new IllegalStateException("Posture test command failed", e); }
    }
}
