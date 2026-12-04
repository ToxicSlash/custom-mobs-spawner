package com.ashtonthedev.custommobsspawner.mixin;

import com.ashtonthedev.custommobsspawner.compat.CombatAllies;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.spell_engine.utils.TargetHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Spell Engine 0.15.x: extend its relation policy only for real FTB allies.
 * Keep explicit vanilla team friendly-fire rules and all unrelated relations. */
@Mixin(value = TargetHelper.class, remap = false)
public class SpellEngineFtbTargetMixin {
    @Inject(method = "getRelation", at = @At("RETURN"), cancellable = true)
    private static void cmobs$ftbRelation(LivingEntity owner, Entity target,
                                           CallbackInfoReturnable<TargetHelper.Relation> cir) {
        if (target instanceof LivingEntity other && owner != other && !owner.isTeammate(other)
                && CombatAllies.ftbSpellAllied(owner,other)) {
            // The installed 0.15.12 JAR differs from the public source enum.
            // Reuse the engine's own protected-self relation, not a guessed enum name.
            // The explicit self guard above prevents re-entry from recursing.
            cir.setReturnValue(TargetHelper.getRelation(owner, owner));
        }
    }
}
