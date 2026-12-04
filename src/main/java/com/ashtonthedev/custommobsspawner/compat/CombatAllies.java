package com.ashtonthedev.custommobsspawner.compat;

import com.ashtonthedev.custommobsspawner.data.CustomMobsSpawnerLog;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;

/** Shared server-side ally policy. No persistent membership cache: a party change
 * is effective at the next heal. Optional public FTB Teams 1.20.1 API only. */
public final class CombatAllies {
    private CombatAllies() {}

    public static boolean allied(LivingEntity owner,LivingEntity other) {
        if (owner == other) return true;
        if (owner.getWorld() != other.getWorld()) return false;
        if (owner.isTeammate(other)) return true;
        if (!(owner instanceof ServerPlayerEntity player) || !(other instanceof ServerPlayerEntity ally)) return false;
        return Ftb.available != null && Ftb.available.allied(player.getUuid(),ally.getUuid());
    }

    private static final class Ftb {
        private static final Access available = load();
        private static Access load() {
            if (!FabricLoader.getInstance().isModLoaded("ftbteams")) return null;
            try {
                String pkg = "dev.ftb.mods.ftbteams.api.";
                Class<?> api = Class.forName(pkg+"FTBTeamsAPI");
                Class<?> access = Class.forName(pkg+"FTBTeamsAPI$API");
                Class<?> manager = Class.forName(pkg+"TeamManager");
                Class<?> team = Class.forName(pkg+"Team");
                Class<?> rank = Class.forName(pkg+"TeamRank");
                return new Access(api.getMethod("api"),access.getMethod("isManagerLoaded"),access.getMethod("getManager"),
                    manager.getMethod("getTeamForPlayerID",UUID.class),team.getMethod("getId"),
                    team.getMethod("getRankForPlayer",UUID.class),rank.getMethod("isMemberOrBetter"));
            } catch (ReflectiveOperationException | LinkageError ex) {
                CustomMobsSpawnerLog.warn("FTB Teams ally API unavailable: "+ex.getClass().getSimpleName());
                return null;
            }
        }
    }

    private record Access(Method api,Method loaded,Method manager,Method find,Method id,Method rank,Method member) {
        private boolean allied(UUID owner,UUID other) {
            try {
                Object current = api.invoke(null);
                if (!(boolean)loaded.invoke(current)) return false;
                Object mgr = manager.invoke(current);
                Object own = ((Optional<?>)find.invoke(mgr,owner)).orElse(null);
                if (own == null) return false;
                Object theirs = ((Optional<?>)find.invoke(mgr,other)).orElse(null);
                if (theirs != null && id.invoke(own).equals(id.invoke(theirs))) return true;
                // Explicit ally designation by the healer's current team; invites and
                // neutral/enemy ranks do not qualify.
                Object relation = rank.invoke(own,other);
                // FTB 2001.x ranks INVITED above ALLY, so isAllyOrBetter()
                // includes pending invitations. Only actual members or the
                // explicit ALLY rank may receive healing.
                return relation instanceof Enum<?> value
                    && ("ALLY".equals(value.name()) || (boolean)member.invoke(relation));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                // A provider may be shutting down or not yet initialised. Fail closed.
                return false;
            }
        }
    }
}
