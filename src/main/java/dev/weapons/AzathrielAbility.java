package dev.weapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Azathriel (netherite hoe).
 *  - Right-click: Crimson Barrage, a run of slow, heavy crescent slashes that ends in a ground slam which throws targets up and stuns them in the air.
 *  - Double sneak + right-click: Blood Domain, a huge AOE (needs a marked target close by).
 *  - Passive: a 10-hit combo marks the target (sigil above the head). Hitting a marked target sometimes heals you. The mark ends after a minute without a hit.
 */
final class AzathrielAbility extends Ability {

    private static final Color RED = Color.fromRGB(200, 10, 22);
    private static final Color DARK = Color.fromRGB(95, 0, 10);
    private static final Color EMBER = Color.fromRGB(255, 95, 30);

    private static final class Combo {
        int streak;
        long last;
        UUID target;
    }

    private static final class Mark {
        final UUID owner;
        long lastHit;

        Mark(UUID owner, long lastHit) {
            this.owner = owner;
            this.lastHit = lastHit;
        }
    }

    private final Map<UUID, Combo> combos = new HashMap<>();
    private final Map<UUID, Mark> marks = new HashMap<>(); // victim -> mark
    private final Map<UUID, Long> lastSneak = new HashMap<>();
    private final Map<UUID, Long> armed = new HashMap<>(); // double sneak done: right-click before this time = Blood Domain
    private final Map<UUID, Boolean> busy = new HashMap<>();
    private BukkitTask markTask;
    private int spin;

    AzathrielAbility(WeaponsPlugin plugin) {
        super(plugin);
        plugin.getServer().getPluginManager().registerEvents(new Events(), plugin);
        markTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::markTick, 10L, 4L);
    }

    @Override
    WeaponType type() {
        return WeaponType.AZATHRIEL;
    }

    @Override
    void onQuit(Player p) {
        combos.remove(p.getUniqueId());
        lastSneak.remove(p.getUniqueId());
        armed.remove(p.getUniqueId());
        busy.remove(p.getUniqueId());
    }

    @Override
    void shutdown() {
        if (markTask != null) {
            markTask.cancel();
        }
        marks.clear();
    }

    // ------------------------------------------------------------------ passive: combo -> mark -> lifesteal

    @Override
    void onHit(Player p, LivingEntity target, ItemStack item, EntityDamageByEntityEvent e) {
        if (!allowed(p) || target instanceof org.bukkit.entity.ArmorStand) {
            return;
        }
        long now = System.currentTimeMillis();
        Combo c = combos.computeIfAbsent(p.getUniqueId(), k -> new Combo());
        if (!target.getUniqueId().equals(c.target) || now - c.last > num("combo-window", 3.0) * 1000) {
            c.streak = 0;
            c.target = target.getUniqueId();
        }
        c.streak++;
        c.last = now;
        int need = (int) num("mark-hits", 10);
        if (c.streak >= 3 && c.streak < need) {
            p.sendActionBar(Component.text("Combo x" + c.streak + " / " + need, NamedTextColor.DARK_RED));
        }
        Mark m = marks.get(target.getUniqueId());
        if (m == null && c.streak >= need) {
            c.streak = 0;
            marks.put(target.getUniqueId(), new Mark(p.getUniqueId(), now));
            p.sendActionBar(Component.text("MARKED!", NamedTextColor.RED));
            Fx.sound(target.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.6f, 1.8f);
            Fx.sound(target.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 0.6f);
            Fx.burst(target.getLocation().add(0, target.getHeight() + 0.5, 0), Particle.CRIMSON_SPORE, 30, 0.4, 0.2);
            Fx.shockwave(target.getLocation().add(0, 0.2, 0), RED, 2.5, 6);
        } else if (m != null && m.owner.equals(p.getUniqueId())) {
            m.lastHit = now;
            if (ThreadLocalRandom.current().nextDouble() < num("lifesteal-chance", 0.5)) {
                Combat.heal(p, num("lifesteal-hp", 2.0));
                Location l = p.getLocation().add(0, 1.2, 0);
                Fx.dust(l, RED, 1.3f, 10, 0.4);
                Fx.burst(l, Particle.HEART, 2, 0.3, 0.0);
                Fx.sound(p.getLocation(), Sound.ENTITY_PLAYER_BURP, 0.3f, 1.6f);
            }
        }
    }

    /** Sigil above every marked head, and marks that ran out are removed. */
    private void markTick() {
        if (marks.isEmpty()) {
            return;
        }
        spin++;
        long now = System.currentTimeMillis();
        long life = (long) (num("mark-seconds", 60.0) * 1000);
        for (Iterator<Map.Entry<UUID, Mark>> it = marks.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Mark> en = it.next();
            Entity ent = Bukkit.getEntity(en.getKey());
            if (!(ent instanceof LivingEntity le) || !le.isValid() || le.isDead() || now - en.getValue().lastHit > life) {
                it.remove();
                continue;
            }
            Location head = le.getLocation().add(0, le.getHeight() + 0.75, 0);
            double a = spin * 0.35;
            Fx.ring(head, 0.32, 8, a, l -> Fx.dust(l, RED, 0.9f, 1, 0));
            Vector u = new Vector(Math.cos(a), 0, Math.sin(a)).multiply(0.32);
            Fx.line(head.clone().add(u), head.clone().subtract(u), 0.12, l -> Fx.dust(l, DARK, 0.8f, 1, 0));
            Vector v = new Vector(-Math.sin(a), 0, Math.cos(a)).multiply(0.32);
            Fx.line(head.clone().add(v), head.clone().subtract(v), 0.12, l -> Fx.dust(l, DARK, 0.8f, 1, 0));
            Fx.dust(head, EMBER, 1.1f, 1, 0.04);
        }
    }

    private boolean hasMarkNear(Player p, double range) {
        return !marksNear(p, range).isEmpty();
    }

    private java.util.List<LivingEntity> marksNear(Player p, double range) {
        java.util.List<LivingEntity> out = new java.util.ArrayList<>();
        for (Map.Entry<UUID, Mark> en : marks.entrySet()) {
            if (!en.getValue().owner.equals(p.getUniqueId())) {
                continue;
            }
            Entity ent = Bukkit.getEntity(en.getKey());
            if (ent instanceof LivingEntity le && le.isValid() && !le.isDead() && le.getWorld().equals(p.getWorld())
                    && le.getLocation().distanceSquared(p.getLocation()) <= range * range) {
                out.add(le);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ input

    private final class Events implements Listener {
        /** Press sneak twice quickly (the second press can be held): the next right-click is Blood Domain. */
        @EventHandler
        public void onSneak(PlayerToggleSneakEvent e) {
            if (!e.isSneaking()) {
                return;
            }
            Player p = e.getPlayer();
            long now = System.currentTimeMillis();
            Long last = lastSneak.put(p.getUniqueId(), now);
            if (last != null && now - last <= num("double-sneak-ms", 450)
                    && plugin.items().identify(p.getInventory().getItemInMainHand()) == type()) {
                lastSneak.remove(p.getUniqueId());
                armed.put(p.getUniqueId(), now + 3000);
                if (hasMarkNear(p, num("aoe-range", 20.0))) {
                    p.sendActionBar(Component.text("Blood Domain ready: right-click", NamedTextColor.RED));
                    Fx.sound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_RESONATE, 0.8f, 0.7f);
                }
            }
        }
    }

    @Override
    void onUse(Player p, ItemStack item, PlayerInteractEvent e) {
        if (e.getClickedBlock() != null) {
            e.setCancelled(true); // a hoe would till the ground
        }
        if (!allowed(p)) {
            return;
        }
        Long until = armed.get(p.getUniqueId());
        if (until != null && System.currentTimeMillis() <= until && p.isSneaking()) {
            armed.remove(p.getUniqueId());
            bloodDomain(p);
            return;
        }
        barrage(p);
    }

    // ------------------------------------------------------------------ Crimson Barrage

    private void barrage(Player p) {
        if (busy.containsKey(p.getUniqueId()) || !cooldown(p, "barrage", num("barrage-cooldown", 25), "Crimson Barrage")) {
            return;
        }
        plugin.cooldowns().overlay(p, type());
        busy.put(p.getUniqueId(), Boolean.TRUE);
        final int count = Math.max(2, (int) num("slash-count", 5));
        final int interval = Math.max(6, (int) num("slash-interval", 10)); // ticks between strikes: slow on purpose
        final int arcTicks = 6;
        plugin.grantNoFall(p, 4);
        Fx.sound(p.getLocation(), Sound.ENTITY_WARDEN_ATTACK_IMPACT, 0.8f, 0.7f);

        new BukkitRunnable() {
            int t = 0;
            Vector fwd;
            double yawBase;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead() || plugin.stun().isStunned(p)) {
                    busy.remove(p.getUniqueId());
                    cancel();
                    return;
                }
                int k = t / interval;
                int phase = t % interval;
                if (k >= count) {
                    busy.remove(p.getUniqueId());
                    cancel();
                    return;
                }
                boolean last = k == count - 1;
                if (phase == 0) {
                    fwd = p.getEyeLocation().getDirection().normalize();
                    Vector flat = fwd.clone().setY(0);
                    if (flat.lengthSquared() > 0.01) {
                        p.setVelocity(flat.normalize().multiply(0.28).setY(Math.max(0, p.getVelocity().getY()))); // a small step into every strike
                    }
                    Fx.sound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.5f);
                }
                if (phase < arcTicks) {
                    drawArc(p, fwd, k, last, phase, arcTicks);
                }
                if (phase == arcTicks - 1) {
                    if (last) {
                        slam(p, fwd);
                    } else {
                        strike(p, fwd);
                    }
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** The roll angle of strike k: sideways, back, and the two diagonals; the last one comes straight down. */
    private static double roll(int k, boolean last) {
        if (last) {
            return Math.PI / 2;
        }
        return switch (k % 4) {
            case 0 -> 0.0;
            case 1 -> Math.PI;
            case 2 -> Math.PI / 4;
            default -> 3 * Math.PI / 4;
        };
    }

    /** One crescent, revealed over a few ticks: red edge, dark core, embers at the leading tip. */
    private void drawArc(Player p, Vector fwd, int k, boolean last, int phase, int arcTicks) {
        Vector up = new Vector(0, 1, 0);
        Vector right = fwd.clone().crossProduct(up);
        if (right.lengthSquared() < 1.0E-4) {
            right = new Vector(1, 0, 0);
        }
        right.normalize();
        Vector up2 = right.clone().crossProduct(fwd).normalize();
        double roll = roll(k, last);
        Vector axis = right.clone().multiply(Math.cos(roll)).add(up2.clone().multiply(Math.sin(roll)));
        double half = Math.toRadians(num("slash-angle", 75.0));
        double R = num("slash-range", 4.2) - 0.4;
        Location base = p.getLocation().add(0, 1.1, 0);
        double from = -half + 2 * half * phase / arcTicks;
        double to = -half + 2 * half * (phase + 1) / arcTicks;
        for (double a = from; a <= to; a += 0.09) {
            for (int ring = 0; ring < 3; ring++) {
                double r = R + (ring - 1) * 0.32;
                Vector off = fwd.clone().multiply(Math.cos(a) * r).add(axis.clone().multiply(Math.sin(a) * r));
                Location l = base.clone().add(off);
                Fx.dust(l, ring == 1 ? DARK : RED, ring == 1 ? 1.5f : 1.1f, 1, 0.03);
            }
        }
        Vector tip = fwd.clone().multiply(Math.cos(to) * R).add(axis.clone().multiply(Math.sin(to) * R));
        Location tl = base.clone().add(tip);
        Fx.dust(tl, EMBER, 1.4f, 2, 0.08);
        Fx.burst(tl, Particle.FLAME, 1, 0.05, 0.01);
        if (phase == 0) {
            Fx.burst(base.clone().add(fwd.clone().multiply(1.2)), Particle.SWEEP_ATTACK, 1, 0, 0);
        }
    }

    /** The damaging moment of a normal strike: everything in the cone in front takes a heavy hit. */
    private void strike(Player p, Vector fwd) {
        double range = num("slash-range", 4.2);
        double cone = Math.toRadians(num("slash-cone", 70.0));
        double dmg = num("slash-damage", 1.8);
        Location eye = p.getEyeLocation();
        Fx.sound(eye, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.3f, 0.5f);
        Fx.sound(eye, Sound.ENTITY_BLAZE_SHOOT, 0.6f, 0.6f);
        for (LivingEntity le : Combat.nearby(plugin, p, eye, range + 1.5)) {
            Vector to = le.getLocation().add(0, le.getHeight() / 2.0, 0).toVector().subtract(eye.toVector());
            double dist = to.length() - le.getWidth() / 2.0;
            if (dist > range || (to.lengthSquared() > 0.5 && fwd.angle(to.clone().normalize()) > cone)) {
                continue;
            }
            RayTraceResult wall = p.getWorld().rayTraceBlocks(eye, to.clone().normalize(), Math.max(0.1, dist), FluidCollisionMode.NEVER, true);
            if (wall != null) {
                continue;
            }
            Combat.damage(le, dmg * Combat.strength(p), p);
            Vector push = fwd.clone().setY(0);
            if (push.lengthSquared() > 0.01) {
                le.setVelocity(push.normalize().multiply(0.45).setY(0.18));
            }
            Location at = le.getLocation().add(0, le.getHeight() / 2.0, 0);
            Fx.dust(at, RED, 1.6f, 12, 0.35);
            Fx.burst(at, Particle.DAMAGE_INDICATOR, 6, 0.3, 0.1);
            Fx.sound(le.getLocation(), Sound.ENTITY_PLAYER_ATTACK_STRONG, 1.0f, 0.7f);
        }
    }

    /** The last strike: the wielder slams the ground ahead. Targets are thrown up and stunned in the air. */
    private void slam(Player p, Vector fwd) {
        Vector flat = fwd.clone().setY(0);
        if (flat.lengthSquared() < 0.01) {
            flat = new Vector(0, 0, 1);
        }
        flat.normalize();
        Location c = p.getLocation().add(flat.clone().multiply(num("slam-forward", 2.5)));
        double radius = num("slam-radius", 5.0);
        double dmg = num("slam-damage", 3.0);
        int stunTicks = (int) (num("slam-stun-seconds", 1.5) * 20);
        double launch = num("slam-launch", 0.95);
        for (LivingEntity le : Combat.nearby(plugin, p, c.clone().add(0, 1, 0), radius)) {
            if (Math.abs(le.getLocation().getY() - c.getY()) > 3.0) {
                continue;
            }
            Combat.damage(le, dmg * Combat.strength(p), p);
            le.setVelocity(new Vector(0, launch, 0));
            // stunned once they are up in the air (and held there a moment)
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (le.isValid() && !le.isDead()) {
                    plugin.stun().stun(le, stunTicks, Stun.Style.SHOCK);
                    Fx.dust(le.getLocation().add(0, le.getHeight() / 2.0, 0), RED, 1.5f, 14, 0.4);
                }
            }, 5L);
            Fx.burst(le.getLocation().add(0, 0.5, 0), Particle.DAMAGE_INDICATOR, 8, 0.3, 0.1);
        }
        Fx.sound(c, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 2.0f, 0.7f);
        Fx.sound(c, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 0.7f);
        Fx.sound(c, Sound.BLOCK_DEEPSLATE_BREAK, 1.5f, 0.5f);
        Fx.burst(c.clone().add(0, 0.4, 0), Particle.EXPLOSION, 2, 0.8, 0);
        Fx.shockwave(c.clone().add(0, 0.2, 0), RED, radius, 8);
        Fx.shockwave(c.clone().add(0, 0.25, 0), DARK, radius * 0.6, 8);
        if (plugin.getConfig().getBoolean("weapons.azathriel.slam-crater", false)) {
            Terrain.crater(p, c, 2.0, 25, 20);
        }
        // blood-red spikes erupting from the ground
        final Location center = c;
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                ThreadLocalRandom r = ThreadLocalRandom.current();
                for (int i = 0; i < 7; i++) {
                    double ang = r.nextDouble() * Math.PI * 2;
                    double d = Math.sqrt(r.nextDouble()) * radius;
                    Location b = center.clone().add(Math.cos(ang) * d, 0.1, Math.sin(ang) * d);
                    double h = 1.0 + r.nextDouble() * (t == 0 ? 2.2 : 1.4);
                    Fx.line(b, b.clone().add((r.nextDouble() - 0.5) * 0.4, h, (r.nextDouble() - 0.5) * 0.4), 0.28, l -> Fx.dust(l, r.nextBoolean() ? RED : DARK, 1.2f, 1, 0.02));
                }
                if (++t > 4) {
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 2L);
    }

    // ------------------------------------------------------------------ Blood Domain

    private void bloodDomain(Player p) {
        double range = num("aoe-range", 20.0);
        if (!hasMarkNear(p, range)) {
            p.sendActionBar(Component.text("Blood Domain needs a marked target nearby.", NamedTextColor.GRAY));
            return;
        }
        if (busy.containsKey(p.getUniqueId()) || !cooldown(p, "domain", num("aoe-cooldown", 10), "Blood Domain")) {
            return;
        }
        busy.put(p.getUniqueId(), Boolean.TRUE);
        final double radius = num("aoe-radius", 8.0);
        final int windup = (int) num("aoe-windup-ticks", 14);
        plugin.grantNoFall(p, 4);
        final Location c0 = p.getLocation();
        Fx.sound(c0, Sound.ENTITY_ENDER_DRAGON_GROWL, 0.8f, 0.5f);
        Fx.sound(c0, Sound.BLOCK_BEACON_POWER_SELECT, 1.2f, 0.5f);

        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    busy.remove(p.getUniqueId());
                    cancel();
                    return;
                }
                Location c = p.getLocation();
                p.setVelocity(new Vector(0, Math.min(0.0, p.getVelocity().getY()), 0)); // planted while it builds
                if (t < windup) {
                    // red vortex rising around the wielder, then a dome of lines closing over everyone
                    double a = t * 0.8;
                    for (int i = 0; i < 3; i++) {
                        double ang = a + i * Math.PI * 2 / 3;
                        double h = (t % 7) * 0.4;
                        Location l = c.clone().add(Math.cos(ang) * 1.2, h, Math.sin(ang) * 1.2);
                        Fx.dust(l, RED, 1.5f, 2, 0.05);
                        Fx.burst(l, Particle.FLAME, 1, 0.05, 0.02);
                    }
                    double domeR = radius * Math.min(1.0, (t + 1) / (double) windup);
                    if (t % 2 == 0) {
                        dome(c, domeR);
                    }
                    Fx.ring(c.clone().add(0, 0.15, 0), domeR, (int) (domeR * 9) + 12, a, l -> Fx.dust(l, DARK, 1.4f, 1, 0.02));
                } else {
                    cancel();
                    busy.remove(p.getUniqueId());
                    detonate(p, c, radius);
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    /** A dome drawn as lines (latitude rings and meridians), like the red cage in the video. */
    private void dome(Location c, double r) {
        for (int lat = 1; lat <= 4; lat++) {
            double ang = lat * (Math.PI / 2) / 4.5;
            double rr = r * Math.cos(ang);
            double h = r * Math.sin(ang);
            Fx.ring(c.clone().add(0, h, 0), rr, (int) (rr * 4) + 6, 0, l -> Fx.dust(l, RED, 1.0f, 1, 0));
        }
        for (int m = 0; m < 8; m++) {
            double az = m * Math.PI / 4;
            for (double ang = 0.1; ang < Math.PI / 2; ang += 0.25) {
                Location l = c.clone().add(Math.cos(az) * r * Math.cos(ang), r * Math.sin(ang), Math.sin(az) * r * Math.cos(ang));
                Fx.dust(l, RED, 0.9f, 1, 0);
            }
        }
    }

    private void detonate(Player p, Location c, double radius) {
        double dmg = num("aoe-damage", 5.0);
        double markedMult = num("aoe-marked-multiplier", 1.5);
        int hit = 0;
        for (LivingEntity le : Combat.nearby(plugin, p, c.clone().add(0, 1, 0), radius)) {
            if (Math.abs(le.getLocation().getY() - c.getY()) > radius) {
                continue;
            }
            Mark m = marks.get(le.getUniqueId());
            boolean mine = m != null && m.owner.equals(p.getUniqueId());
            Combat.damage(le, dmg * (mine ? markedMult : 1.0) * Combat.strength(p), p);
            Vector away = le.getLocation().toVector().subtract(c.toVector()).setY(0);
            if (away.lengthSquared() > 0.01) {
                away.normalize().multiply(0.9);
            }
            away.setY(0.45);
            le.setVelocity(away);
            Location at = le.getLocation().add(0, le.getHeight() / 2.0, 0);
            Fx.dust(at, RED, 1.8f, 18, 0.45);
            Fx.burst(at, Particle.DAMAGE_INDICATOR, 8, 0.3, 0.1);
            if (mine) {
                marks.remove(le.getUniqueId()); // the mark is spent
                Fx.burst(at.clone().add(0, 0.8, 0), Particle.CRIMSON_SPORE, 25, 0.4, 0.2);
            }
            hit++;
        }
        Fx.sound(c, Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.6f);
        Fx.sound(c, Sound.ITEM_TRIDENT_THUNDER, 1.5f, 0.6f);
        Fx.sound(c, Sound.ENTITY_WITHER_BREAK_BLOCK, 1.2f, 0.6f);
        Fx.burst(c.clone().add(0, 1, 0), Particle.EXPLOSION_EMITTER, 1, 0, 0);
        Fx.burst(c.clone().add(0, 1, 0), Particle.FLAME, 60, radius * 0.4, 0.3);
        Fx.burst(c.clone().add(0, 1, 0), Particle.LAVA, 20, radius * 0.3, 0.2);
        // rings racing outward, and the crossing lines on the ground
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                double r = radius * (t + 1) / 8.0;
                Fx.ring(c.clone().add(0, 0.2, 0), r, (int) (r * 10) + 10, 0, l -> Fx.dust(l, RED, 1.7f, 1, 0.03));
                Fx.ring(c.clone().add(0, 0.5, 0), r * 0.9, (int) (r * 8) + 8, 0, l -> Fx.dust(l, DARK, 1.3f, 1, 0.03));
                if (t == 0) {
                    for (int i = 0; i < 4; i++) {
                        double a = Math.PI / 4 + i * Math.PI / 2;
                        Vector d = new Vector(Math.cos(a), 0, Math.sin(a)).multiply(radius * 1.1);
                        Fx.line(c.clone().add(0, 0.25, 0), c.clone().add(d).add(0, 0.25, 0), 0.35, l -> {
                            Fx.dust(l, RED, 1.5f, 1, 0.02);
                            Fx.burst(l, Particle.CRIT, 1, 0.03, 0.02);
                        });
                    }
                }
                if (++t > 8) {
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
        if (hit > 0) {
            p.sendActionBar(Component.text("Blood Domain hit " + hit, NamedTextColor.RED));
        }
    }
}
