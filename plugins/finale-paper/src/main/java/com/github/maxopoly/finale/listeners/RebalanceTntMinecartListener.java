package com.github.maxopoly.finale.listeners;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;

public class RebalanceTntMinecartListener implements Listener {
    private final Map<ExplosiveMinecart, Float> explosionRadii = new HashMap<>();

    @EventHandler
    public void on(EntityCombustByEntityEvent event) {
        if (!(event.getEntity() instanceof ExplosiveMinecart minecart)) {
            return;
        }
        if (!(event.getCombuster() instanceof Arrow arrow) || arrow.getFireTicks() == 0) {
            return;
        }

        double rescaledLength = arrow.getVelocity().length() / 3;
        if (arrow.isShotFromCrossbow()) {
            rescaledLength *= (3 / 3.1);
        }
        ExplosionPrimeEvent newEvent = new ExplosionPrimeEvent(
            minecart,
            (float) ((minecart.getYield() * (3.3 / 4) + minecart.getExplosionSpeedFactor() * ThreadLocalRandom.current().nextDouble() * 0.6 * rescaledLength)),
            minecart.isIncendiary()
        );
        if (!newEvent.callEvent()) {
            minecart.setFuseTicks(-1);
            return;
        }
        explosionRadii.put(minecart, newEvent.getRadius());
        try {
            minecart.getLocation().getWorld().createExplosion(minecart, newEvent.getRadius(), newEvent.getFire(), true);
            minecart.remove();
        } finally {
            explosionRadii.remove(minecart);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onTnt(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
            || !(event.getDamageSource().getDirectEntity() instanceof ExplosiveMinecart minecart)) {
            return;
        }
        final Float radius = explosionRadii.get(minecart);
        if (radius == null || radius == 0) {
            return;
        }
        float f = radius * 2.0F;
        double unscaledDamage = switch (event.getEntity().getWorld().getDifficulty()) {
            case PEACEFUL -> throw new IllegalStateException();
            case EASY -> event.getDamage() < 2 ? event.getDamage() : (event.getDamage() - 1) / 0.5;
            case NORMAL -> event.getDamage();
            case HARD -> event.getDamage() / 1.5;
        };
        // exposure is the one unknown variable we have, so figure it out by reversing the formula lmao

        // From ExplosionDamageCalculator.getEntityDamageAmount
        double distance = minecart.getLocation().distance(event.getEntity().getLocation());

        double exposure = (0.5 * (Math.sqrt(4 * 2 * ((unscaledDamage - 1) / 7 / f) + 1) - 1)) / (1 - distance / f);

        // Round down to next 0.5
        distance = Math.floor(distance * 2) / 2.0;

        double d = distance / f;
        double impact = (1.0 - d) * exposure;
        double damage = ((impact * impact + impact) / 2.0 * 7.0 * f + 1.0);
        damage = switch (event.getEntity().getWorld().getDifficulty()) {
            case PEACEFUL -> throw new IllegalStateException();
            case EASY -> Math.min(damage / 2 + 1, damage);
            case NORMAL -> damage;
            case HARD -> damage * 1.5;
        };
        event.setDamage(damage);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onLandingPrime(final ExplosionPrimeEvent event) {
        if (!(event.getEntity() instanceof ExplosiveMinecart minecart) || !isLanding(minecart)) {
            return;
        }

        final double fallScale = Math.min(minecart.getFallDistance() / 50.0, 1.0);
        event.setRadius((float) (minecart.getYield() * (3.7 / 4.0)
            + minecart.getExplosionSpeedFactor() * ThreadLocalRandom.current().nextDouble() * 1.1 * fallScale));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void trackLandingRadius(final ExplosionPrimeEvent event) {
        if (event.getEntity() instanceof ExplosiveMinecart minecart && isLanding(minecart)) {
            // Damage is dispatched after priming; use the final radius accepted by Paper.
            explosionRadii.put(minecart, event.getRadius());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void clearRadius(final EntityRemoveEvent event) {
        if (event.getEntity() instanceof ExplosiveMinecart minecart) {
            explosionRadii.remove(minecart);
        }
    }

    private static boolean isLanding(final ExplosiveMinecart minecart) {
        // Paper sets onGround before the landing blast and clears fall distance afterward.
        return minecart.isOnGround() && minecart.getFallDistance() >= 3.0F;
    }

    @EventHandler
    public void on(ExplosionPrimeEvent event) {
        if (event.getEntity().isDead()) {
            event.setCancelled(true);
        }
    }
}
