package com.ashtonthedev.custommobsspawner.skill;

import net.smitherz.util.GemInfusion;
import java.util.List;

public final class WeaponFinisherSnapshotTest {
    public static void main(String[] args) {
        var aspects = WeaponFinishers.aspects(List.of(
            new GemInfusion.Identity("ruby",2),
            new GemInfusion.Identity("ruby",5),
            new GemInfusion.Identity("diamond",3),
            new GemInfusion.Identity("jade",2),
            new GemInfusion.Identity("ruby",3)));
        if (aspects.size()!=2 || !aspects.get(0).family().equals("ruby")
                || aspects.get(0).tier()!=5 || aspects.get(0).copies()!=3
                || Math.abs(aspects.get(0).resonance()-1.75)>.0001
                || aspects.get(1).tier()!=3 || aspects.get(1).copies()!=1)
            throw new AssertionError("Finisher aspect grouping "+aspects);
        if (WeaponFinishers.COOLDOWN_TICKS <= 160) throw new AssertionError("Cooldown shorter than ability");
        System.out.println("CMOBS_FINISHER_SNAPSHOT_OK");
    }
}
