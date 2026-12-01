package com.ashtonthedev.custommobsspawner.skill;

import java.util.List;
import java.util.UUID;
import com.google.gson.JsonObject;
import net.minecraft.util.Identifier;
import com.ashtonthedev.custommobsspawner.skill.SkillActionTiming.TelegraphStep;
import com.ashtonthedev.custommobsspawner.skill.SkillScheduler.PendingSkillKey;
import com.ashtonthedev.custommobsspawner.skill.SkillScheduler.PendingSkillState;
import com.ashtonthedev.custommobsspawner.skill.SkillScheduler.ScheduledActionState;

public final class SkillSchedulerTest {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        SkillScheduler scheduler = new SkillScheduler();
        UUID a = new UUID(0, 1), b = new UUID(0, 2);
        PendingSkillKey ka = new PendingSkillKey(a, new Identifier("cmobs", "test"));
        PendingSkillKey kb = new PendingSkillKey(b, ka.skillId());
        List<TelegraphStep> steps = List.of(new TelegraphStep(0, new JsonObject()), new TelegraphStep(4, new JsonObject()));
        PendingSkillState first = new PendingSkillState(0, steps, null, 2, null, b, true, .5f, 7);
        ScheduledActionState standalone = new ScheduledActionState(a, 0, steps, null, 3, null, b, .5f, 7);
        scheduler.putPending(ka, first);
        scheduler.putPending(kb, first);
        scheduler.putScheduled(a, standalone);
        scheduler.putScheduled(b, new ScheduledActionState(b, 0, steps, null, 0, null, a, 1, 0));
        scheduler.tickPending((key, state) -> {
            if (key.equals(ka)) {
                scheduler.cancel(a);
                scheduler.advancePending(key, state, 1);
                require(!scheduler.isCurrent(key, state), "cancelled state is no longer current");
            } else {
                scheduler.advancePending(key, state, 1);
            }
            return false;
        });
        require(!scheduler.hasPending(ka), "cancelled pending cannot be reinserted");
        require(scheduler.hasPending(kb), "peer pending survives");
        scheduler.tickPending((key, state) -> {
            require(key.equals(kb) && state.ageTicks() == 1 && state.totalDelayTicks() == 4, "age and delay retained");
            require(state.targetId().equals(b) && state.procCoefficient() == .5f && state.comboCount() == 7, "context retained");
            return true;
        });
        require(!scheduler.hasPending(kb), "completed pending removed");
        scheduler.tickScheduled((id, state) -> {
            require(id.equals(b), "cancel removed only owner schedule");
            scheduler.cancel(b);
            scheduler.advanceScheduled(id, state, 1);
            return false;
        });
        scheduler.tickScheduled((id, state) -> { throw new AssertionError("cancelled standalone reinserted"); });
        scheduler.putPending(ka, first);
        scheduler.putScheduled(a, standalone);
        scheduler.clear();
        require(!scheduler.hasPending(ka), "reload clears pending");
        scheduler.tickScheduled((id, state) -> { throw new AssertionError("reload did not clear schedules"); });
        System.out.println("CMOBS_SKILL_SCHEDULER_OK");
    }
}
