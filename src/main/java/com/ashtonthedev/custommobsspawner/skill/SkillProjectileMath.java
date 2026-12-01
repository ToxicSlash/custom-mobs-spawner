package com.ashtonthedev.custommobsspawner.skill;



/** Pure trajectory calculations used by skill projectiles. */
final class SkillProjectileMath {
    private SkillProjectileMath() {
    }

    static double projectileFlightTicks(double deltaY, double horizontalDistance, double verticalVelocity, double gravity, double drag, double fallbackHorizontalVelocity) {
        if (gravity <= 0.0D) {
            if (Math.abs(verticalVelocity) > 0.001D) {
                return Math.max(1.0D, Math.abs(deltaY / verticalVelocity));
            }
            return Math.max(1.0D, horizontalDistance / Math.max(0.001D, fallbackHorizontalVelocity));
        }

        double y = 0.0D;
        double velocityY = verticalVelocity;
        double previousY = y;
        double safeDrag = Math.max(0.0D, Math.min(1.0D, drag));
        for (int tick = 1; tick <= 200; tick++) {
            previousY = y;
            y += velocityY;
            velocityY = velocityY * safeDrag - gravity;
            if (velocityY <= 0.0D && y <= deltaY) {
                double segment = previousY - y;
                if (Math.abs(segment) < 0.001D) {
                    return tick;
                }
                double partial = Math.max(0.0D, Math.min(1.0D, (previousY - deltaY) / segment));
                return Math.max(1.0D, tick - 1 + partial);
            }
        }
        return Math.max(1.0D, horizontalDistance / Math.max(0.001D, fallbackHorizontalVelocity));
    }

    static double projectileHorizontalTravelFactor(double flightTicks, double drag) {
        double safeDrag = Math.max(0.0D, Math.min(1.0D, drag));
        if (safeDrag >= 0.999D) {
            return Math.max(1.0D, flightTicks);
        }
        return Math.max(1.0D, (1.0D - Math.pow(safeDrag, flightTicks)) / (1.0D - safeDrag));
    }

}
