package com.ashtonthedev.custommobsspawner.skill;

import com.google.gson.JsonObject;
import net.minecraft.entity.LivingEntity;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleType;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.ashtonthedev.custommobsspawner.skill.CustomSkillRegistry.currentTarget;
import static com.ashtonthedev.custommobsspawner.skill.CustomSkillRegistry.warnOnce;

/** Skill sound, particle and relative-position presentation helpers. */
final class SkillPresentation {
    private static final Set<String> MISSING_SOUND_WARNINGS = ConcurrentHashMap.newKeySet();
    private static final Set<String> MISSING_PARTICLE_WARNINGS = ConcurrentHashMap.newKeySet();

    private SkillPresentation() {
    }

    static void clearWarnings() {
        MISSING_SOUND_WARNINGS.clear();
        MISSING_PARTICLE_WARNINGS.clear();
    }

    static void spawnParticles(ServerWorld world, LivingEntity entity, JsonObject json) {
        spawnParticles(world, entity, json, null);
    }

    static void spawnParticles(ServerWorld world, LivingEntity entity, JsonObject json, Vec3d lockedDirection) {
        ParticleEffect particle = particle(json.has("id") ? json.get("id").getAsString() : "minecraft:crit");
        int count = json.has("count") ? Math.max(0, json.get("count").getAsInt()) : 8;
        if (count <= 0) {
            return;
        }
        double yOffset = json.has("y_offset") ? json.get("y_offset").getAsDouble() : defaultParticleYOffset(entity, json);
        double spread = json.has("spread") ? Math.max(0.0D, json.get("spread").getAsDouble()) : 0.35D;
        double spreadX = json.has("spread_x") ? Math.max(0.0D, json.get("spread_x").getAsDouble()) : spread;
        double spreadY = json.has("spread_y") ? Math.max(0.0D, json.get("spread_y").getAsDouble()) : spread;
        double spreadZ = json.has("spread_z") ? Math.max(0.0D, json.get("spread_z").getAsDouble()) : spread;
        double speed = json.has("speed") ? Math.max(0.0D, json.get("speed").getAsDouble()) : 0.05D;
        if (json.has("arc") && json.get("arc").isJsonObject()) {
            if (!actionPlayerRangePasses(world, relativeParticlePosition(entity, json, yOffset, lockedDirection), json)) {
                return;
            }
            spawnParticleArc(world, entity, particle, json.getAsJsonObject("arc"), count, yOffset, spread, speed, lockedDirection);
            return;
        }

        Vec3d position = relativeParticlePosition(entity, json, yOffset, lockedDirection);
        if (!actionPlayerRangePasses(world, position, json)) {
            return;
        }
        world.spawnParticles(particle, position.x, position.y, position.z, count, spreadX, spreadY, spreadZ, speed);
    }

    private static void spawnParticleArc(ServerWorld world, LivingEntity entity, ParticleEffect particle, JsonObject json, int defaultCount, double defaultYOffset, double defaultSpread, double defaultSpeed) {
        spawnParticleArc(world, entity, particle, json, defaultCount, defaultYOffset, defaultSpread, defaultSpeed, null);
    }

    private static void spawnParticleArc(ServerWorld world, LivingEntity entity, ParticleEffect particle, JsonObject json, int defaultCount, double defaultYOffset, double defaultSpread, double defaultSpeed, Vec3d lockedDirection) {
        int points = json.has("points") ? Math.max(1, json.get("points").getAsInt()) : 7;
        int countPerPoint = json.has("count_per_point") ? Math.max(1, json.get("count_per_point").getAsInt()) : Math.max(1, defaultCount / points);
        double radius = json.has("radius") ? json.get("radius").getAsDouble() : 2.0D;
        double startDegrees = json.has("start_degrees") ? json.get("start_degrees").getAsDouble() : -60.0D;
        double endDegrees = json.has("end_degrees") ? json.get("end_degrees").getAsDouble() : 60.0D;
        double yOffset = json.has("y_offset") ? json.get("y_offset").getAsDouble() : defaultYOffset;
        double yEndOffset = json.has("end_y_offset") ? json.get("end_y_offset").getAsDouble() : yOffset;
        double forwardOffset = json.has("forward_offset") ? json.get("forward_offset").getAsDouble() : 0.0D;
        double sideOffset = json.has("side_offset") ? json.get("side_offset").getAsDouble() : 0.0D;
        double spread = json.has("spread") ? Math.max(0.0D, json.get("spread").getAsDouble()) : defaultSpread;
        double speed = json.has("speed") ? Math.max(0.0D, json.get("speed").getAsDouble()) : defaultSpeed;

        Vec3d forward = lockedDirection == null ? horizontalForward(entity) : lockedDirection.normalize();
        Vec3d side = horizontalSide(forward);
        Vec3d origin = entity.getPos()
                .add(forward.multiply(forwardOffset))
                .add(side.multiply(sideOffset));
        for (int index = 0; index < points; index++) {
            double progress = points == 1 ? 0.5D : (double) index / (double) (points - 1);
            double angle = Math.toRadians(startDegrees + (endDegrees - startDegrees) * progress);
            double pointYOffset = yOffset + (yEndOffset - yOffset) * progress;
            Vec3d direction = forward.multiply(Math.cos(angle)).add(side.multiply(Math.sin(angle)));
            Vec3d position = origin.add(direction.multiply(radius)).add(0.0D, pointYOffset, 0.0D);
            world.spawnParticles(particle, position.x, position.y, position.z, countPerPoint, spread, spread, spread, speed);
        }
    }

    private static Vec3d relativeParticlePosition(LivingEntity entity, JsonObject json, double yOffset) {
        return relativeParticlePosition(entity, json, yOffset, null);
    }

    private static Vec3d relativeParticlePosition(LivingEntity entity, JsonObject json, double yOffset, Vec3d lockedDirection) {
        if (hasAbsolutePosition(json)) {
            return actionPosition(entity, json, entity.getPos());
        }
        LivingEntity origin = actionOriginEntity(entity, json);
        return relativePositionFromOrigin(origin, json, yOffset, lockedDirection);
    }

    static Vec3d relativePositionFromOrigin(LivingEntity origin, JsonObject json, double yOffset) {
        return relativePositionFromOrigin(origin, json, yOffset, null);
    }

    static Vec3d relativePositionFromOrigin(LivingEntity origin, JsonObject json, double yOffset, Vec3d lockedDirection) {
        double forwardOffset = json.has("forward_offset") ? json.get("forward_offset").getAsDouble() : 0.0D;
        double sideOffset = json.has("side_offset") ? json.get("side_offset").getAsDouble() : 0.0D;
        double verticalOffset = json.has("vertical_offset") ? json.get("vertical_offset").getAsDouble() : 0.0D;
        Vec3d forward = lockedDirection == null ? horizontalForward(origin) : lockedDirection.normalize();
        Vec3d side = horizontalSide(forward);
        return particleBasePosition(origin, json)
                .add(forward.multiply(forwardOffset))
                .add(side.multiply(sideOffset))
                .add(0.0D, yOffset + verticalOffset, 0.0D);
    }

    static LivingEntity actionOriginEntity(LivingEntity entity, JsonObject json) {
        if (!json.has("origin")) {
            return entity;
        }
        String origin = json.get("origin").getAsString();
        if ("target".equalsIgnoreCase(origin)) {
            LivingEntity target = currentTarget(entity);
            return target == null ? entity : target;
        }
        return entity;
    }

    private static double defaultParticleYOffset(LivingEntity entity, JsonObject json) {
        return usesEyeAnchor(json) ? 0.0D : entity.getHeight() * 0.6D;
    }

    private static Vec3d particleBasePosition(LivingEntity entity, JsonObject json) {
        return usesEyeAnchor(json) ? entity.getEyePos() : entity.getPos();
    }

    private static boolean usesEyeAnchor(JsonObject json) {
        if (!json.has("anchor")) {
            return false;
        }
        String anchor = json.get("anchor").getAsString();
        return "eye".equalsIgnoreCase(anchor) || "eyes".equalsIgnoreCase(anchor);
    }

    static boolean hasAbsolutePosition(JsonObject json) {
        return json.has("x") && json.has("y") && json.has("z");
    }

    static Vec3d actionPosition(LivingEntity entity, JsonObject json, Vec3d fallback) {
        if (!hasAbsolutePosition(json)) {
            return fallback;
        }
        double x = json.get("x").getAsDouble();
        double y = json.get("y").getAsDouble();
        double z = json.get("z").getAsDouble();
        double verticalOffset = json.has("vertical_offset") ? json.get("vertical_offset").getAsDouble() : 0.0D;
        return new Vec3d(x, y + verticalOffset, z);
    }

    static Vec3d horizontalForward(LivingEntity entity) {
        Vec3d forward = entity.getRotationVector();
        forward = new Vec3d(forward.x, 0.0D, forward.z);
        if (forward.lengthSquared() < 0.001D) {
            double yaw = Math.toRadians(entity.getYaw());
            forward = new Vec3d(-Math.sin(yaw), 0.0D, Math.cos(yaw));
        }
        return forward.normalize();
    }

    static Vec3d horizontalSide(Vec3d forward) {
        return new Vec3d(-forward.z, 0.0D, forward.x).normalize();
    }

    static void playSound(ServerWorld world, LivingEntity entity, JsonObject json) {
        if (!json.has("id")) {
            warnOnce(MISSING_SOUND_WARNINGS, "missing-id", "Skill sound action missing id");
            return;
        }

        Identifier id = Identifier.tryParse(json.get("id").getAsString());
        if (id == null) {
            warnOnce(MISSING_SOUND_WARNINGS, "invalid:" + json.get("id").getAsString(), "Invalid skill sound " + json.get("id").getAsString());
            return;
        }
        SoundEvent sound = Registries.SOUND_EVENT.getOrEmpty(id).orElse(null);
        if (sound == null) {
            warnOnce(MISSING_SOUND_WARNINGS, "unsupported:" + id, "Unsupported skill sound " + id);
            return;
        }
        SoundCategory category = json.has("category") ? soundCategory(json.get("category").getAsString()) : SoundCategory.HOSTILE;
        float volume = json.has("volume") ? Math.max(0.0F, json.get("volume").getAsFloat()) : 1.0F;
        if (volume <= 0.0F) {
            return;
        }
        float pitch = json.has("pitch") ? Math.max(0.01F, json.get("pitch").getAsFloat()) : 1.0F;
        LivingEntity origin = actionOriginEntity(entity, json);
        Vec3d position = hasAbsolutePosition(json)
                ? actionPosition(origin, json, origin.getPos())
                : relativePositionFromOrigin(origin, json, 0.0D);
        if (!actionPlayerRangePasses(world, position, json)) {
            return;
        }
        world.playSound(null, position.x, position.y, position.z, sound, category, volume, pitch);
    }

    private static boolean actionPlayerRangePasses(ServerWorld world, Vec3d position, JsonObject json) {
        if (!json.has("player_range")) {
            return true;
        }
        return hasNearbyPlayer(world, position, Math.max(0.0D, json.get("player_range").getAsDouble()));
    }

    private static SoundCategory soundCategory(String value) {
        return switch (value.toLowerCase()) {
            case "master" -> SoundCategory.MASTER;
            case "music" -> SoundCategory.MUSIC;
            case "record", "records" -> SoundCategory.RECORDS;
            case "weather" -> SoundCategory.WEATHER;
            case "block", "blocks" -> SoundCategory.BLOCKS;
            case "neutral" -> SoundCategory.NEUTRAL;
            case "player", "players" -> SoundCategory.PLAYERS;
            case "ambient" -> SoundCategory.AMBIENT;
            case "voice" -> SoundCategory.VOICE;
            default -> SoundCategory.HOSTILE;
        };
    }

    static ParticleEffect particle(String id) {
        Identifier identifier = Identifier.tryParse(id);
        if (identifier == null) {
            warnOnce(MISSING_PARTICLE_WARNINGS, "invalid:" + id, "Invalid skill particle " + id + ", using minecraft:crit");
            return ParticleTypes.CRIT;
        }
        ParticleType<?> type = Registries.PARTICLE_TYPE.getOrEmpty(identifier).orElse(null);
        if (type instanceof ParticleEffect effect) {
            return effect;
        }
        warnOnce(MISSING_PARTICLE_WARNINGS, "unsupported:" + id, "Unsupported or parameterized skill particle " + id + ", using minecraft:crit");
        return ParticleTypes.CRIT;
    }

    static boolean hasNearbyPlayer(ServerWorld world, Vec3d position, double range) {
        if (range <= 0.0D) {
            return true;
        }
        double rangeSquared = range * range;
        for (ServerPlayerEntity player : world.getPlayers()) {
            if (!player.isSpectator() && player.squaredDistanceTo(position) <= rangeSquared) {
                return true;
            }
        }
        return false;
    }

}
