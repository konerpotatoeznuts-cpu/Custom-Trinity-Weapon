package dev.weapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Angel's Wings (an elytra worn in the chest slot, with netherite chestplate armor).
 *  - Passive: flying into an entity hurts it (4 hearts by default).
 *  - Right-click while flying: lock-on charge at the entity you aim at (big damage, knockback, breaks shields). 30 s cooldown.
 *  - Double sneak, hold the last sneak: the wings wrap around you and block everything from every side. The shield drains
 *    with the damage it takes (stronger hits drain more); if it breaks you are stunned. No cooldown, it recovers on its own.
 */
final class AngelWingsAbility extends Ability {

    private static final Color WHITE = Color.fromRGB(250, 250, 255);
    private static final Color GOLD = Color.fromRGB(255, 215, 120);
    private static final Color RED = Color.fromRGB(230, 40, 40);

    private static final class Shield {
        double hp;
        boolean up;
        boolean broken;
        long downSince;
        long lastHit;
    }

    private static final class Charge {
        LivingEntity target;
        int ticks;
        Vector prev;
    }

    private final Map<UUID, Shield> shields = new HashMap<>();
    private final Map<UUID, Charge> charges = new HashMap<>();
    private final Map<UUID, Long> lastSneak = new HashMap<>();
    private final Map<UUID, Long> pendingShield = new HashMap<>(); // double sneak done, still holding: shield goes up
    private final Map<UUID, Map<UUID, Long>> rammed = new HashMap<>();
    private final Map<UUID, Vector> prevPos = new HashMap<>();
    private BukkitTask task;
    private int tickNo;

    AngelWingsAbility(WeaponsPlugin plugin) {
        super(plugin);
        plugin.getServer().getPluginManager().registerEvents(new Events(), plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickAll, 1L, 1L);
    }

    @Override
    WeaponType type() {
        return WeaponType.ANGELS_WINGS;
    }

    boolean wearing(Player p) {
        ItemStack chest = p.getInventory().getChestplate();
        return chest != null && plugin.items().identify(chest) == WeaponType.ANGELS_WINGS;
    }

    private double shieldMax() {
        return num("shield-max", 30.0);
    }

    @Override
    void onQuit(Player p) {
        UUID id = p.getUniqueId();
        shields.remove(id);
        charges.remove(id);
        lastSneak.remove(id);
        pendingShield.remove(id);
        rammed.remove(id);
        prevPos.remove(id);
    }

    @Override
    void shutdown() {
        if (task != null) {
            task.cancel();
        }
        shields.clear();
        charges.clear();
    }

    // ------------------------------------------------------------------ events

    private final class Events implements Listener {

        /** Double sneak: the second press, held, raises the shield. */
        @EventHandler
        public void onSneak(PlayerToggleSneakEvent e) {
            Player p = e.getPlayer();
            UUID id = p.getUniqueId();
            if (!e.isSneaking()) {
                pendingShield.remove(id);
                Shield s = shields.get(id);
                if (s != null && s.up) {
                    lower(p, s);
                }
                return;
            }
            long now = System.currentTimeMillis();
            Long last = lastSneak.put(id, now);
            if (last != null && now - last <= num("double-sneak-ms", 450) && wearing(p)) {
                lastSneak.remove(id);
                raise(p);
            }
        }

        /** The wings fold shut around you: nothing gets through, from any side. */
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent e) {
            if (!(e.getEntity() instanceof Player p)) {
                return;
            }
            Shield s = shields.get(p.getUniqueId());
            if (s == null || !s.up) {
                return;
            }
            switch (e.getCause()) {
                case VOID, SUICIDE, KILL, WORLD_BORDER, STARVATION, SUFFOCATION, DROWNING -> {
                    return;
                }
                default -> {
                }
            }
            e.setCancelled(true);
            double dmg = e.getDamage();
            if (dmg <= 0) {
                return;
            }
            s.lastHit = System.currentTimeMillis();
            // stronger hits cost disproportionally more, like the shield in Smash
            s.hp -= dmg * num("shield-damage-factor", 1.0) * (1.0 + dmg / num("shield-strong-hit", 20.0));
            Fx.sound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.2f, 1.3f);
            Fx.burst(p.getLocation().add(0, 1.0, 0), Particle.END_ROD, 8, 0.6, 0.1);
            if (s.hp <= 0) {
                breakShield(p, s);
            }
        }

        /** Folded wings cannot fly. */
        @EventHandler(ignoreCancelled = true)
        public void onGlide(EntityToggleGlideEvent e) {
            if (e.isGliding() && e.getEntity() instanceof Player p) {
                Shield s = shields.get(p.getUniqueId());
                if (s != null && s.up) {
                    e.setCancelled(true);
                }
            }
        }
    }

    // ------------------------------------------------------------------ shield

    private Shield shield(Player p) {
        return shields.computeIfAbsent(p.getUniqueId(), k -> {
            Shield s = new Shield();
            s.hp = shieldMax();
            return s;
        });
    }

    private void raise(Player p) {
        Shield s = shield(p);
        if (s.up || s.broken || !allowed(p) || plugin.stun().isStunned(p)) {
            if (s.broken) {
                p.sendActionBar(Component.text("Wings recovering...", NamedTextColor.GRAY));
            }
            return;
        }
        s.up = true;
        s.lastHit = 0;
        if (p.isGliding()) {
            p.setGliding(false);
        }
        Fx.sound(p.getLocation(), Sound.ITEM_ELYTRA_FLYING, 1.0f, 0.6f);
        Fx.sound(p.getLocation(), Sound.ENTITY_PHANTOM_FLAP, 1.0f, 0.7f);
    }

    private void lower(Player p, Shield s) {
        s.up = false;
        s.downSince = System.currentTimeMillis();
        Fx.sound(p.getLocation(), Sound.ITEM_ARMOR_EQUIP_ELYTRA, 1.0f, 1.2f);
    }

    private void breakShield(Player p, Shield s) {
        s.up = false;
        s.broken = true;
        s.hp = 0;
        s.downSince = System.currentTimeMillis();
        Fx.sound(p.getLocation(), Sound.ITEM_SHIELD_BREAK, 1.6f, 0.6f);
        Fx.sound(p.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 0.8f, 1.6f);
        Fx.burst(p.getLocation().add(0, 1.0, 0), Particle.END_ROD, 40, 1.0, 0.3);
        Fx.burst(p.getLocation().add(0, 1.0, 0), Particle.CLOUD, 20, 0.7, 0.2);
        plugin.stun().stun(p, (int) (num("shield-break-stun-seconds", 3.0) * 20), Stun.Style.SHOCK);
        p.sendActionBar(Component.text("SHIELD BROKEN", NamedTextColor.RED));
    }

    private void drawShield(Player p, Shield s) {
        double frac = Math.max(0.05, s.hp / shieldMax());
        double r = 0.75 + 0.6 * frac; // the wings spread less as the shield weakens
        Color wing = frac > 0.5 ? WHITE : frac > 0.25 ? GOLD : RED;
        Location c = p.getLocation().add(0, 0.95, 0);
        double a = tickNo * 0.25;
        for (int lat = -2; lat <= 2; lat++) {
            double ang = lat * 0.5;
            double rr = r * Math.cos(ang);
            Fx.ring(c.clone().add(0, r * Math.sin(ang) * 1.2, 0), rr, 10, a * (lat % 2 == 0 ? 1 : -1), l -> Fx.dust(l, wing, 1.2f, 1, 0));
        }
        // two big feathered wings curling in front of the body
        Vector f = p.getLocation().getDirection().setY(0);
        if (f.lengthSquared() < 0.01) {
            f = new Vector(0, 0, 1);
        }
        f.normalize();
        Vector side = new Vector(-f.getZ(), 0, f.getX());
        for (int w = -1; w <= 1; w += 2) {
            for (double t = 0; t <= 1.0; t += 0.14) {
                Vector off = side.clone().multiply(w * (r * (1 - t * 0.9))).add(f.clone().multiply(r * t * 0.9));
                Location l = c.clone().add(off).add(0, -0.7 + t * 1.8, 0);
                Fx.dust(l, wing, 1.4f, 1, 0.03);
                if (t > 0.5) {
                    Fx.burst(l, Particle.END_ROD, 1, 0.02, 0.0);
                }
            }
        }
    }

    // ------------------------------------------------------------------ per tick: shield upkeep, ramming, charge

    private void tickAll() {
        tickNo++;
        long now = System.currentTimeMillis();
        for (Player p : plugin.getServer().getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            boolean worn = wearing(p);
            Shield s = shields.get(id);
            if (s != null) {
                shieldTick(p, s, worn, now);
            }
            Charge ch = charges.get(id);
            if (!worn || !p.isGliding()) {
                prevPos.remove(id);
                if (ch != null) {
                    charges.remove(id);
                }
                continue;
            }
            if (ch != null) {
                chargeTick(p, ch);
            }
            ram(p, ch == null ? null : ch.target);
        }
    }

    private void shieldTick(Player p, Shield s, boolean worn, long now) {
        if (s.up && (!worn || !p.isSneaking() || p.isDead())) {
            lower(p, s);
        }
        if (s.up) {
            s.hp -= num("shield-drain-per-second", 3.0) / 20.0;
            if (s.hp <= 0) {
                breakShield(p, s);
                return;
            }
            if (tickNo % 2 == 0) {
                drawShield(p, s);
            }
            if (tickNo % 4 == 0) {
                int bars = (int) Math.round(10 * s.hp / shieldMax());
                p.sendActionBar(Component.text("Wings  " + "|".repeat(Math.max(0, bars)) + "-".repeat(Math.max(0, 10 - bars)),
                        s.hp / shieldMax() > 0.3 ? NamedTextColor.WHITE : NamedTextColor.RED));
            }
            return;
        }
        // recovering while down
        double max = shieldMax();
        if (s.hp < max && now - s.downSince >= num("shield-regen-delay", 1.0) * 1000) {
            s.hp = Math.min(max, s.hp + num("shield-regen-per-second", 5.0) / 20.0);
            if (s.broken && s.hp >= max * num("shield-rebuild", 0.5)) {
                s.broken = false;
            }
        }
    }

    /** Flying into something hurts it. */
    private void ram(Player p, LivingEntity skip) {
        UUID id = p.getUniqueId();
        Vector now = p.getLocation().toVector();
        Vector prev = prevPos.put(id, now);
        if (prev == null || !allowedQuiet(p)) {
            return;
        }
        double speed = now.distance(prev);
        if (speed < num("ram-min-speed", 0.55)) {
            return;
        }
        double radius = num("ram-radius", 1.25);
        long ms = System.currentTimeMillis();
        Map<UUID, Long> recent = rammed.computeIfAbsent(id, k -> new HashMap<>());
        recent.values().removeIf(t -> ms - t > 4000);
        int steps = Math.max(1, (int) Math.ceil(speed / 0.8));
        for (int i = 1; i <= steps; i++) {
            Vector pt = prev.clone().add(now.clone().subtract(prev).multiply(i / (double) steps));
            Location at = new Location(p.getWorld(), pt.getX(), pt.getY() + 0.4, pt.getZ());
            for (LivingEntity le : Combat.nearby(plugin, p, at, radius + 0.6)) {
                if (le.equals(skip)) {
                    continue;
                }
                Long last = recent.get(le.getUniqueId());
                if (last != null && ms - last < num("ram-hit-gap-ms", 1500)) {
                    continue;
                }
                if (!le.getBoundingBox().expand(radius - 0.5).contains(at.toVector())) {
                    continue;
                }
                recent.put(le.getUniqueId(), ms);
                Vector dir = now.clone().subtract(prev).normalize();
                double hp = num("ram-damage-hearts", 4.0) * 2.0;
                Combat.damage(le, hp / Combat.globalMult(), p); // the multiplier is divided out: 4 hearts means 4 hearts
                le.setVelocity(dir.clone().multiply(0.9).setY(0.35));
                p.setVelocity(p.getVelocity().multiply(0.45)); // it costs you speed
                Location l = le.getLocation().add(0, le.getHeight() / 2.0, 0);
                Fx.sound(l, Sound.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1.2f, 0.8f);
                Fx.sound(l, Sound.ITEM_ELYTRA_FLYING, 1.0f, 1.5f);
                Fx.burst(l, Particle.CLOUD, 12, 0.4, 0.15);
                Fx.burst(l, Particle.END_ROD, 10, 0.4, 0.2);
                return;
            }
        }
    }

    private boolean allowedQuiet(Player p) {
        return plugin.protection().canUse(p);
    }

    // ------------------------------------------------------------------ lock-on charge

    /** Right-click while flying. Returns true if a charge started (the click is then used up). */
    boolean click(Player p, PlayerInteractEvent e) {
        if (!p.isGliding() || !wearing(p) || charges.containsKey(p.getUniqueId())) {
            return false;
        }
        double range = num("lock-range", 45.0);
        LivingEntity target = aimed(p, range);
        if (target == null) {
            if (p.getInventory().getItemInMainHand().getType() != Material.FIREWORK_ROCKET) {
                p.sendActionBar(Component.text("Aim at an entity to lock on.", NamedTextColor.GRAY));
            }
            return false;
        }
        if (!allowed(p) || !cooldown(p, "lockon", num("lock-cooldown", 30), "Lock-On Charge")) {
            return true;
        }
        Charge ch = new Charge();
        ch.target = target;
        ch.prev = p.getLocation().toVector();
        charges.put(p.getUniqueId(), ch);
        Fx.sound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_FLAP, 1.2f, 1.4f);
        Fx.sound(p.getLocation(), Sound.ITEM_TRIDENT_RIPTIDE_3, 1.0f, 1.2f);
        if (target instanceof Player tp) {
            tp.sendActionBar(Component.text("Something is locked on to you!", NamedTextColor.RED));
        }
        e.setCancelled(true);
        return true;
    }

    /** The entity closest to the crosshair within a few degrees (a slightly generous cone: it is a lock-on). */
    private LivingEntity aimed(Player p, double range) {
        Location eye = p.getEyeLocation();
        Vector look = eye.getDirection().normalize();
        double cone = Math.toRadians(num("lock-cone", 9.0));
        LivingEntity best = null;
        double bestAngle = cone;
        for (LivingEntity le : Combat.nearby(plugin, p, eye, range)) {
            Vector to = le.getBoundingBox().getCenter().subtract(eye.toVector());
            double dist = to.length();
            if (dist < 1.0 || dist > range) {
                continue;
            }
            double ang = look.angle(to.clone().normalize());
            if (ang >= bestAngle) {
                continue;
            }
            RayTraceResult wall = p.getWorld().rayTraceBlocks(eye, to.clone().normalize(), dist, FluidCollisionMode.NEVER, true);
            if (wall != null) {
                continue;
            }
            best = le;
            bestAngle = ang;
        }
        return best;
    }

    private void chargeTick(Player p, Charge ch) {
        LivingEntity t = ch.target;
        if (t == null || !t.isValid() || t.isDead() || !t.getWorld().equals(p.getWorld()) || ++ch.ticks > (int) num("lock-max-ticks", 50)) {
            charges.remove(p.getUniqueId());
            return;
        }
        Vector from = p.getLocation().toVector().add(new Vector(0, 0.4, 0));
        Vector aim = t.getBoundingBox().getCenter();
        Vector dir = aim.clone().subtract(from);
        double dist = dir.length();
        if (dist > 1.0E-4) {
            dir.normalize();
        }
        double speed = num("lock-speed", 2.1);
        p.setVelocity(dir.clone().multiply(speed));
        // a bit bigger than a player: the target's box is grown, and the whole path of this tick is checked
        BoundingBox box = t.getBoundingBox().expand(num("lock-hitbox", 0.9));
        boolean hit = box.overlaps(p.getBoundingBox());
        Vector prev = ch.prev;
        Vector now = p.getLocation().toVector().add(new Vector(0, 0.4, 0));
        for (int i = 0; !hit && i <= 4; i++) {
            hit = box.contains(prev.clone().add(now.clone().subtract(prev).multiply(i / 4.0)));
        }
        ch.prev = now;
        Location l = p.getLocation().add(0, 0.5, 0);
        Fx.dust(l, WHITE, 1.6f, 4, 0.25);
        Fx.dust(l, GOLD, 1.3f, 3, 0.3);
        Fx.burst(l, Particle.CLOUD, 2, 0.2, 0.02);
        Fx.burst(l, Particle.END_ROD, 2, 0.3, 0.02);
        if (!hit) {
            return;
        }
        charges.remove(p.getUniqueId());
        double dmg = num("lock-damage", 8.0);
        Combat.damage(t, dmg * Combat.strength(p), p);
        t.setVelocity(dir.clone().multiply(num("lock-knockback", 1.6)).setY(0.55));
        p.setVelocity(dir.clone().multiply(0.25));
        if (t instanceof Player tp) {
            tp.setCooldown(Material.SHIELD, (int) (num("shield-disable-seconds", 8) * 20));
            if (tp.isBlocking()) {
                Fx.sound(tp.getLocation(), Sound.ITEM_SHIELD_BREAK, 1.6f, 0.8f);
            }
        }
        Location hl = t.getLocation().add(0, t.getHeight() / 2.0, 0);
        Fx.sound(hl, Sound.ENTITY_GENERIC_EXPLODE, 1.2f, 1.3f);
        Fx.sound(hl, Sound.ITEM_MACE_SMASH_GROUND, 1.5f, 1.2f);
        Fx.sound(hl, Sound.ITEM_SHIELD_BREAK, 1.0f, 1.0f);
        Fx.burst(hl, Particle.EXPLOSION, 1, 0, 0);
        Fx.burst(hl, Particle.END_ROD, 40, 0.8, 0.3);
        Fx.burst(hl, Particle.CLOUD, 25, 0.6, 0.2);
        Fx.shockwave(hl, WHITE, 3.5, 6);
    }
}
