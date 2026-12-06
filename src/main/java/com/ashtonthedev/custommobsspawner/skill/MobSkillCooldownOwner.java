package com.ashtonthedev.custommobsspawner.skill;

/** Implemented on living entities; only non-player server entities use it. */
public interface MobSkillCooldownOwner {
    MobSkillCooldowns cmobs$getMobSkillCooldowns(boolean create);
}
