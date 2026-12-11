package com.ashtonthedev.custommobsspawner;

import com.ashtonthedev.custommobsspawner.data.CustomMobData;
import com.ashtonthedev.custommobsspawner.command.CustomMobsCommand;
import com.ashtonthedev.custommobsspawner.command.CustomSummonCommand;
import com.ashtonthedev.custommobsspawner.combat.ModAttributes;
import com.ashtonthedev.custommobsspawner.combat.ComboHandler;
import com.ashtonthedev.custommobsspawner.combat.SpellComboHandler;
import com.ashtonthedev.custommobsspawner.combat.SpellRageCooldowns;
import com.ashtonthedev.custommobsspawner.combat.MobPostureHandler;
import com.ashtonthedev.custommobsspawner.combat.PlayerParryHandler;
import com.ashtonthedev.custommobsspawner.compat.BotaniaManaPoolRpgManaCompat;
import com.ashtonthedev.custommobsspawner.config.CustomMobsSpawnerConfig;
import com.ashtonthedev.custommobsspawner.config.DefaultConfigInstaller;
import com.ashtonthedev.custommobsspawner.effect.ModStatusEffects;
import com.ashtonthedev.custommobsspawner.entity.ModEntities;
import com.ashtonthedev.custommobsspawner.item.ModItems;
import com.ashtonthedev.custommobsspawner.spawn.ExtraSpawnTicker;
import com.ashtonthedev.custommobsspawner.skill.CustomSkillRegistry;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleFactory;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.resource.ResourceType;
import net.minecraft.util.Identifier;
import net.minecraft.world.GameRules;

import java.util.UUID;

public class CustomMobsSpawner implements ModInitializer {
    public static final String MOD_ID = "cmobs";
    public static final String CHECKED_TAG = "checked";
    public static final String SPAWNER_SPAWNED_TAG = "cmobs_spawner_spawned";
    public static final GameRules.Key<GameRules.BooleanRule> DISABLE_SPAWN_STANDS = GameRuleRegistry.register(
            "cmobsDisableSpawnStands",
            GameRules.Category.SPAWNING,
            GameRuleFactory.createBooleanRule(false)
    );

    public static Identifier id(String path) {
        return new Identifier(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        CustomMobsSpawnerConfig.load();
        DefaultConfigInstaller.install();
        ModAttributes.register();
        ModStatusEffects.register();
        ModItems.register();
        ModEntities.register();
        CustomSkillRegistry.registerCustomSpellHandlers();
        FabricDefaultAttributeRegistry.register(ModEntities.CUSTOM_ZOMBIE, ModEntities.createCustomZombieAttributes());

        ResourceManagerHelper.get(ResourceType.SERVER_DATA).registerReloadListener(new CustomMobData());
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            CustomSummonCommand.register(dispatcher);
            CustomMobsCommand.register(dispatcher);
        });
        ServerPlayNetworking.registerGlobalReceiver(CustomSkillRegistry.FAILED_ATTACK_PACKET, (server, player, handler, buf, responseSender) ->
                server.execute(() -> CustomSkillRegistry.queueFailedPlayerAttack(player))
        );
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (!alive) {
                UUID uuid = newPlayer.getUuid();
                PlayerParryHandler.clearAfterDeath(uuid);
                CustomSkillRegistry.cancelFor(oldPlayer);
                com.ashtonthedev.custommobsspawner.skill.WeaponFinishers.disconnected(uuid);
                ComboHandler.clearPlayer(uuid);
                SpellComboHandler.clearPlayer(uuid);
            } else {
                PlayerParryHandler.invalidatePostureSync(newPlayer.getUuid());
            }
            ComboHandler.syncCurrent(newPlayer);
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            PlayerParryHandler.invalidatePostureSync(handler.player.getUuid());
            ComboHandler.syncCurrent(handler.player);
        });
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            com.ashtonthedev.custommobsspawner.skill.WeaponFinishers.stopped();
            MobPostureHandler.stopped();
            SpellComboHandler.stopped();
            SpellRageCooldowns.stopped();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID uuid = handler.player.getUuid();
            com.ashtonthedev.custommobsspawner.skill.WeaponFinishers.disconnected(uuid);
            PlayerParryHandler.invalidatePostureSync(uuid);
            ComboHandler.clearPlayer(uuid);
            SpellComboHandler.clearPlayer(uuid);
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (!CustomSkillRegistry.discardOrphanedAura(entity)) {
                CustomMobData.tryReplace(entity, world);
                if (entity.isAlive()) CustomSkillRegistry.registerTimedSkillEntity(entity);
            }
        });
        ServerTickEvents.START_SERVER_TICK.register(ModStatusEffects::tickServer);
        ServerTickEvents.END_WORLD_TICK.register(world -> {
            var profiler = world.getProfiler();
            profiler.push("cmobs_world");
            profiler.push("extra_spawn");
            try {
                ExtraSpawnTicker.tick(world);
                profiler.swap("spawn_stands");
                CustomMobData.tickSpawnStands(world);
                profiler.swap("timed_skills");
                CustomSkillRegistry.tickTimed(world);
            } finally {
                profiler.pop();
                profiler.pop();
            }
        });
        if (FabricLoader.getInstance().isModLoaded("botania") && FabricLoader.getInstance().isModLoaded("rpgmana")) {
            ServerTickEvents.END_WORLD_TICK.register(BotaniaManaPoolRpgManaCompat::tickWorld);
        }
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            var profiler = server.getProfiler();
            profiler.push("cmobs_server");
            profiler.push("combos");
            try {
                ComboHandler.tick(server);
                SpellRageCooldowns.tick(server.getTicks());
                profiler.swap("skills");
                CustomSkillRegistry.tickCooldowns(server);
                profiler.swap("player_posture");
                PlayerParryHandler.tickCooldowns(server);
                profiler.swap("mob_posture");
                MobPostureHandler.tick(server);
            } finally {
                profiler.pop();
                profiler.pop();
            }
        });
    }
}
