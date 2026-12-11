package com.ashtonthedev.custommobsspawner.mixin;

import com.ashtonthedev.custommobsspawner.combat.ComboHandler;
import com.ashtonthedev.custommobsspawner.combat.ProjectileOutcome;
import org.spongepowered.asm.mixin.Unique;
import com.ashtonthedev.custommobsspawner.skill.CustomSkillRegistry;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ProjectileEntity.class)
public abstract class ProjectileEntityMixin implements ProjectileOutcome {
    @Unique private boolean cmobs$hitAccepted;
    @Unique private boolean cmobs$missRecorded;

    @Override public void cmobs$acceptedHit() {
        cmobs$hitAccepted = true;
    }

    @Override public boolean cmobs$tryRecordMiss() {
        // Piercing arrows can hit an entity and later a block. An override and
        // its superclass may also both observe the same collision.
        if (cmobs$hitAccepted || cmobs$missRecorded) return false;
        cmobs$missRecorded = true;
        return true;
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void customMobsSpawner$skillProjectileTrailTick(CallbackInfo ci) {
        CustomSkillRegistry.tickSkillProjectile((ProjectileEntity) (Object) this);
    }

    @Inject(method = "onCollision", at = @At("HEAD"))
    private void customMobsSpawner$skillProjectileImpact(HitResult hitResult, CallbackInfo ci) {
        CustomSkillRegistry.onSkillProjectileHit((ProjectileEntity) (Object) this, hitResult);
    }

    @Inject(method = "onBlockHit", at = @At("HEAD"))
    private void customMobsSpawner$skillProjectileBlockImpact(BlockHitResult hitResult, CallbackInfo ci) {
        ComboHandler.recordProjectileMiss((ProjectileEntity) (Object) this);
        CustomSkillRegistry.onSkillProjectileHit((ProjectileEntity) (Object) this, hitResult);
    }

    @Inject(method = "onEntityHit", at = @At("HEAD"))
    private void customMobsSpawner$skillProjectileEntityImpact(EntityHitResult hitResult, CallbackInfo ci) {
        CustomSkillRegistry.onSkillProjectileHit((ProjectileEntity) (Object) this, hitResult);
    }
}
