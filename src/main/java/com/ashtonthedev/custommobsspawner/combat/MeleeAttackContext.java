package com.ashtonthedev.custommobsspawner.combat;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayDeque;
import java.util.Deque;

/** Captures the primary, accepted vanilla melee hit without changing the damage call. */
public final class MeleeAttackContext {
    private static final ThreadLocal<Deque<Attack>> ACTIVE = new ThreadLocal<>();

    private MeleeAttackContext() {}

    public static void begin(ServerPlayerEntity player, Entity target) {
        Deque<Attack> attacks = ACTIVE.get();
        if (attacks == null) {
            attacks = new ArrayDeque<>();
            ACTIVE.set(attacks);
        }
        // Defensive cleanup if a previous attack aborted exceptionally.
        if (!attacks.isEmpty() && attacks.peek().tick != player.getServer().getTicks()) attacks.clear();
        attacks.push(new Attack(player, target, player.getServer().getTicks()));
    }

    public static boolean isPrimaryHit(LivingEntity target, DamageSource source) {
        Deque<Attack> attacks=ACTIVE.get();
        if (attacks==null || attacks.isEmpty() || !source.isOf(DamageTypes.PLAYER_ATTACK)) return false;
        Attack attack=attacks.peek();
        return !attack.accepted && attack.target==target && source.getAttacker()==attack.player && source.getSource()==attack.player;
    }

    public static void recordDamageSuccess(LivingEntity target, DamageSource source) {
        Deque<Attack> attacks = ACTIVE.get();
        if (attacks == null || attacks.isEmpty() || !source.isOf(DamageTypes.PLAYER_ATTACK)) return;
        Attack attack = attacks.peek();
        if (attack.target == target && source.getAttacker() == attack.player
                && source.getSource() == attack.player) attack.accepted = true;
    }

    public static boolean finish(ServerPlayerEntity player, Entity target) {
        Deque<Attack> attacks = ACTIVE.get();
        if (attacks == null || attacks.isEmpty()) return false;
        Attack attack = attacks.pop();
        if (attacks.isEmpty()) ACTIVE.remove();
        return attack.player == player && attack.target == target && attack.accepted;
    }

    private static final class Attack {
        final ServerPlayerEntity player;
        final Entity target;
        final int tick;
        boolean accepted;

        Attack(ServerPlayerEntity player, Entity target, int tick) {
            this.player = player;
            this.target = target;
            this.tick = tick;
        }
    }
}
