package dev.weapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.EulerAngle;
import org.bukkit.util.Vector;

import java.io.File;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Multi-Key (tripwire hook). Right-click: the user stabs themselves with it and turns it, blacks out and is "away" for
 * 10 real minutes (they cannot join; the server just says "<name> blacked out"). Everyone else sees their body lying on the
 * ground until a black figure lifts it and carries it to their bed / spawn over those 10 minutes. When they rejoin they wake up
 * there, get the "you feel something different..." message and own an Indiv (see {@link Indiv}).
 */
final class MultiKey implements Listener {

    private static final Color BLOOD = Color.fromRGB(150, 8, 12);
    private static final Color KEY_GOLD = Color.fromRGB(255, 220, 110);

    /** One blackout. Saved to blackouts.yml so a restart does not lose it. */
    static final class Rec {
        UUID id;
        String name;
        long start;
        long until;
        UUID sw;
        double sx, sy, sz;
        float yaw;
        UUID hw;
        double hx, hy, hz;
        boolean wake; // the 10 minutes are over: waiting for the player to come back
    }

    private static final class Carry {
        Rec rec;
        World world;
        Entity body;
        ArmorStand figure;
        BukkitTask task;
        double y;
        double lastX, lastZ;
        float faceYaw;
        int ticks;
    }

    private final WeaponsPlugin plugin;
    private final NamespacedKey tag;
    private final File file;
    private final Map<UUID, Rec> recs = new ConcurrentHashMap<>();
    private final Map<UUID, Carry> carries = new HashMap<>();
    private final Map<UUID, Long> confirm = new HashMap<>();
    private final Set<UUID> stabbing = new HashSet<>();
    private final Set<UUID> leaving = new HashSet<>();

    MultiKey(WeaponsPlugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "multi_key");
        this.file = new File(plugin.getDataFolder(), "blackouts.yml");
    }

    // ------------------------------------------------------------------ the item

    ItemStack create(int amount) {
        ItemStack it = new ItemStack(Material.TRIPWIRE_HOOK, Math.max(1, Math.min(16, amount)));
        it.editMeta(m -> {
            m.customName(Component.text("Multi-Key", NamedTextColor.DARK_PURPLE, TextDecoration.BOLD).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("Right-click to use. There is no way back.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                    Component.text("You will black out for " + minutes() + " minutes...", NamedTextColor.DARK_RED).decoration(TextDecoration.ITALIC, false),
                    Component.text("...and wake up with something different.", NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false)));
            m.setEnchantmentGlintOverride(true);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        try {
            it.setData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA,
                    io.papermc.paper.datacomponent.item.CustomModelData.customModelData().addString("multi_key").build());
        } catch (Throwable ignored) {
            // the Java pack matches on the name
        }
        return it;
    }

    boolean is(ItemStack it) {
        return it != null && it.getType() == Material.TRIPWIRE_HOOK && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    private double minutes() {
        return plugin.getConfig().getDouble("multikey.blackout-minutes", 10.0);
    }

    private String text(String path, String def) {
        return plugin.getConfig().getString("multikey." + path, def);
    }

    // ------------------------------------------------------------------ life cycle

    void start() {
        load();
        long now = System.currentTimeMillis();
        for (Rec r : recs.values()) {
            if (!r.wake && r.until > now) {
                spawnCarry(r, null);
            } else if (!r.wake) {
                r.wake = true;
            }
        }
        save();
    }

    void shutdown() {
        for (Carry c : new java.util.ArrayList<>(carries.values())) {
            if (c.task != null) {
                c.task.cancel();
            }
            removeEntities(c);
        }
        carries.clear();
        save();
    }

    private void load() {
        recs.clear();
        if (!file.exists()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        for (String k : y.getKeys(false)) {
            try {
                Rec r = new Rec();
                r.id = UUID.fromString(k);
                r.name = y.getString(k + ".name", "?");
                r.start = y.getLong(k + ".start");
                r.until = y.getLong(k + ".until");
                r.sw = UUID.fromString(y.getString(k + ".sw"));
                r.sx = y.getDouble(k + ".sx");
                r.sy = y.getDouble(k + ".sy");
                r.sz = y.getDouble(k + ".sz");
                r.yaw = (float) y.getDouble(k + ".yaw");
                r.hw = UUID.fromString(y.getString(k + ".hw"));
                r.hx = y.getDouble(k + ".hx");
                r.hy = y.getDouble(k + ".hy");
                r.hz = y.getDouble(k + ".hz");
                r.wake = y.getBoolean(k + ".wake");
                recs.put(r.id, r);
            } catch (Throwable t) {
                plugin.getLogger().warning("Skipping a broken entry in blackouts.yml: " + k);
            }
        }
    }

    private synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Rec r : recs.values()) {
            String k = r.id.toString();
            y.set(k + ".name", r.name);
            y.set(k + ".start", r.start);
            y.set(k + ".until", r.until);
            y.set(k + ".sw", r.sw.toString());
            y.set(k + ".sx", r.sx);
            y.set(k + ".sy", r.sy);
            y.set(k + ".sz", r.sz);
            y.set(k + ".yaw", r.yaw);
            y.set(k + ".hw", r.hw.toString());
            y.set(k + ".hx", r.hx);
            y.set(k + ".hy", r.hy);
            y.set(k + ".hz", r.hz);
            y.set(k + ".wake", r.wake);
        }
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not save blackouts.yml: " + t);
        }
    }

    /** Admin: ends a blackout now (the player can join again and wakes up where the figure was taking them). */
    boolean wakeNow(String name) {
        for (Rec r : recs.values()) {
            if (r.name.equalsIgnoreCase(name)) {
                r.until = System.currentTimeMillis();
                Carry c = carries.get(r.id);
                if (c != null) {
                    finishCarry(c);
                } else {
                    r.wake = true;
                    save();
                }
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ using the key

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK)
                || !is(e.getItem())) {
            return;
        }
        e.setCancelled(true);
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (stabbing.contains(id)) {
            return;
        }
        if (plugin.indiv() != null && plugin.indiv().owns(p)) {
            p.sendActionBar(Component.text("You already carry an Indiv.", NamedTextColor.GRAY));
            return;
        }
        if (plugin.getConfig().getBoolean("multikey.confirm", true)) {
            long now = System.currentTimeMillis();
            Long until = confirm.get(id);
            if (until == null || now > until) {
                confirm.put(id, now + 6000);
                p.sendMessage(Component.text("The Multi-Key will make you black out for " + (int) minutes()
                        + " minutes. Right-click again within 6 seconds to use it.", NamedTextColor.DARK_RED));
                Fx.sound(p.getLocation(), Sound.BLOCK_TRIPWIRE_ATTACH, 1.0f, 0.6f);
                return;
            }
            confirm.remove(id);
        }
        stab(p);
    }

    private void hooks(String stage, Player p) {
        List<String> cmds = plugin.getConfig().getStringList("multikey.animation-commands." + stage);
        for (String c : cmds) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c.replace("%player%", p.getName()).replace("%uuid%", p.getUniqueId().toString()));
        }
    }

    /** The self-stab: raise the key, stab, turn it, get sick, go dark, black out. About 6 seconds. */
    private void stab(Player p) {
        final UUID id = p.getUniqueId();
        stabbing.add(id);
        ItemStack hand = p.getInventory().getItemInMainHand();
        hand.setAmount(hand.getAmount() - 1);
        p.getInventory().setItemInMainHand(hand.getAmount() <= 0 ? null : hand);
        p.setInvulnerable(true);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 200, 6, false, false, false));
        p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 200, 128, false, false, false));
        hooks("start", p);
        new BukkitRunnable() {
            int t = 0;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    stabbing.remove(id);
                    cancel();
                    return;
                }
                Vector dir = p.getEyeLocation().getDirection().setY(0);
                if (dir.lengthSquared() < 0.01) {
                    dir = new Vector(0, 0, 1);
                }
                dir.normalize();
                Location chest = p.getLocation().add(0, 1.15, 0).add(dir.clone().multiply(0.35));
                if (t < 10) {
                    Location hnd = p.getLocation().add(0, 1.3 + t * 0.03, 0).add(dir.clone().multiply(0.5));
                    Fx.dust(hnd, KEY_GOLD, 1.0f, 2, 0.08);
                    Fx.burst(hnd, Particle.END_ROD, 1, 0.05, 0.0);
                    if (t == 0) {
                        Fx.sound(p.getLocation(), Sound.BLOCK_TRIPWIRE_ATTACH, 1.2f, 0.5f);
                    }
                } else if (t == 10) {
                    p.swingMainHand();
                    Fx.sound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.2f, 0.5f);
                    Fx.sound(p.getLocation(), Sound.ENTITY_PLAYER_HURT, 1.0f, 0.8f);
                    Fx.dust(chest, BLOOD, 1.6f, 14, 0.2);
                    Fx.burst(chest, Particle.DAMAGE_INDICATOR, 6, 0.2, 0.1);
                    hooks("stab", p);
                } else if (t >= 22 && t < 40) {
                    if (t == 22) {
                        hooks("turn", p);
                    }
                    if (t % 6 == 4) {
                        p.swingMainHand();
                        Fx.sound(p.getLocation(), Sound.BLOCK_TRIPWIRE_CLICK_ON, 1.0f, 0.6f + (t - 22) * 0.03f);
                    }
                    double a = (t - 22) * 0.9;
                    Fx.ring(chest, 0.3, 6, a, l -> Fx.dust(l, KEY_GOLD, 0.9f, 1, 0));
                    Fx.dust(chest, BLOOD, 1.2f, 2, 0.15);
                }
                if (t == 40) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.NAUSEA, 260, 0, false, false, false));
                    p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 200, 0, false, false, false));
                    p.sendActionBar(Component.text("...", NamedTextColor.DARK_RED));
                }
                if (t >= 40 && t % 12 == 0) {
                    Fx.sound(p.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1.0f + (t - 40) * 0.004f, 1.0f);
                }
                if (t == 80) {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 160, 0, false, false, false));
                    hooks("sick", p);
                }
                if (t >= 120) {
                    cancel();
                    stabbing.remove(id);
                    blackout(p);
                    return;
                }
                t++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // ------------------------------------------------------------------ blacking out

    private void blackout(Player p) {
        Location at = p.getLocation();
        Rec r = new Rec();
        r.id = p.getUniqueId();
        r.name = p.getName();
        r.start = System.currentTimeMillis();
        r.until = r.start + (long) (minutes() * 60_000L);
        r.sw = at.getWorld().getUID();
        r.sx = at.getX();
        r.sy = at.getY();
        r.sz = at.getZ();
        r.yaw = at.getYaw();
        Location home = null;
        try {
            home = p.getRespawnLocation();
        } catch (Throwable ignored) {
            // no bed: world spawn
        }
        if (home == null || home.getWorld() == null || !home.getWorld().equals(at.getWorld())) {
            home = at.getWorld().getSpawnLocation();
        }
        r.hw = home.getWorld().getUID();
        r.hx = home.getX();
        r.hy = home.getY();
        r.hz = home.getZ();
        recs.put(r.id, r);
        save();
        spawnCarry(r, p);

        p.setInvulnerable(false);
        for (PotionEffect ef : p.getActivePotionEffects()) {
            p.removePotionEffect(ef.getType());
        }
        leaving.add(r.id);
        hooks("blackout", p);
        p.kick(Component.text(text("kick-message", "You blacked out...\nYou will wake up in about %m% minutes.")
                .replace("%m%", String.valueOf((int) Math.ceil(minutes()))), NamedTextColor.DARK_GRAY));
    }

    private Component leaveMessage(String name) {
        return Component.text(text("blackout-message", "%player% blacked out").replace("%player%", name), NamedTextColor.GRAY);
    }

    @EventHandler
    public void onKick(PlayerKickEvent e) {
        if (leaving.contains(e.getPlayer().getUniqueId())) {
            e.leaveMessage(leaveMessage(e.getPlayer().getName()));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        confirm.remove(id);
        stabbing.remove(id);
        if (leaving.remove(id)) {
            e.quitMessage(leaveMessage(e.getPlayer().getName()));
        }
    }

    /** "Banned" for the length of the blackout, without touching the real ban list. */
    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        Rec r = recs.get(e.getUniqueId());
        long now = System.currentTimeMillis();
        if (r != null && !r.wake && now < r.until) {
            long left = (r.until - now + 59_999) / 60_000;
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                    Component.text(text("login-message", "You are still unconscious...\nYou will wake up in about %m% minute(s).")
                            .replace("%m%", String.valueOf(left)), NamedTextColor.DARK_GRAY));
        }
    }

    // ------------------------------------------------------------------ waking up

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Rec r = recs.get(p.getUniqueId());
        if (r == null) {
            return;
        }
        if (!r.wake && System.currentTimeMillis() >= r.until) {
            Carry c = carries.get(r.id);
            if (c != null) {
                finishCarry(c);
            } else {
                r.wake = true;
            }
        }
        if (!r.wake) {
            return;
        }
        recs.remove(r.id);
        save();
        final Location home = new Location(Bukkit.getWorld(r.hw), r.hx, r.hy, r.hz, r.yaw, 0f);
        Bukkit.getScheduler().runTaskLater(plugin, () -> wake(p, home), 5L);
    }

    private void wake(Player p, Location home) {
        if (!p.isOnline()) {
            return;
        }
        if (home.getWorld() != null) {
            p.teleport(home);
        }
        if (plugin.indiv() != null) {
            plugin.indiv().grant(p);
        }
        p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 120, 0, false, false, false));
        p.showTitle(Title.title(
                Component.text(text("wake-title", "you feel something different..."), NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD),
                Component.text(text("wake-subtitle", ""), NamedTextColor.GRAY),
                Title.Times.times(Duration.ofMillis(800), Duration.ofSeconds(5), Duration.ofSeconds(2))));
        Fx.sound(p.getLocation(), Sound.AMBIENT_CAVE, 1.0f, 0.6f);
        Fx.sound(p.getLocation(), Sound.BLOCK_BEACON_POWER_SELECT, 1.0f, 0.5f);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) {
                p.sendMessage(Component.text(plugin.getConfig().getString("indiv.hint-text", "press G..."), NamedTextColor.GRAY, TextDecoration.ITALIC));
            }
        }, 80L);
        hooks("wake", p);
    }

    // ------------------------------------------------------------------ the body and the black figure

    private void spawnCarry(Rec r, Player source) {
        World w = Bukkit.getWorld(r.sw);
        if (w == null) {
            return;
        }
        Carry c = new Carry();
        c.rec = r;
        c.world = w;
        c.y = r.sy;
        c.faceYaw = r.yaw;
        Location start = new Location(w, r.sx, r.sy, r.sz, r.yaw, 0f);
        long now = System.currentTimeMillis();
        Location bp = bodyPos(c, now);
        bp.setYaw(r.yaw);
        c.body = spawnBody(bp, source, r);
        c.figure = spawnFigure(figurePos(c, bp, now));
        carries.put(r.id, c);
        Fx.sound(start, Sound.ENTITY_WARDEN_NEARBY_CLOSER, 1.2f, 0.6f);
        c.task = new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    tickCarry(c);
                } catch (Throwable t) {
                    plugin.getLogger().warning("Blackout carry error: " + t);
                    finishCarry(c);
                }
            }
        }.runTaskTimer(plugin, 2L, 2L);
    }

    private static final double APPEAR = 3.0; // seconds: the figure walks up
    private static final double LIFT = 6.0;   // seconds: the body is lifted, then the flight starts

    /** Where the body is at this moment of the blackout. */
    private Location bodyPos(Carry c, long now) {
        Rec r = c.rec;
        double el = (now - r.start) / 1000.0;
        if (el < APPEAR) {
            return new Location(c.world, r.sx, r.sy, r.sz);
        }
        if (el < LIFT) {
            double k = (el - APPEAR) / (LIFT - APPEAR);
            return new Location(c.world, r.sx, r.sy + 1.7 * k, r.sz);
        }
        double total = Math.max(1.0, (r.until - r.start) / 1000.0 - LIFT);
        double f = Math.max(0, Math.min(1, (el - LIFT) / total));
        double x = r.sx + (r.hx - r.sx) * f;
        double z = r.sz + (r.hz - r.sz) * f;
        double target = c.world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 3.5;
        double from = c.y;
        if (el < LIFT + 0.5) {
            from = r.sy + 1.7;
        }
        c.y = from + Math.max(-0.35, Math.min(0.35, target - from));
        return new Location(c.world, x, c.y, z);
    }

    private Location figurePos(Carry c, Location body, long now) {
        double el = (now - c.rec.start) / 1000.0;
        double away = 0.95 + (el < APPEAR ? (APPEAR - el) / APPEAR * 4.0 : 0.0);
        double rad = Math.toRadians(c.faceYaw);
        Vector fwd = new Vector(-Math.sin(rad), 0, Math.cos(rad));
        Location l = body.clone().subtract(fwd.multiply(away));
        l.setY(body.getY() - 0.95);
        l.setYaw(c.faceYaw);
        return l;
    }

    private void tickCarry(Carry c) {
        long now = System.currentTimeMillis();
        if (now >= c.rec.until) {
            finishCarry(c);
            return;
        }
        c.ticks++;
        Location bp = bodyPos(c, now);
        double el = (now - c.rec.start) / 1000.0;
        if (el >= LIFT) {
            double dx = bp.getX() - c.lastX;
            double dz = bp.getZ() - c.lastZ;
            if (dx * dx + dz * dz > 1.0E-6) {
                c.faceYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            }
        }
        c.lastX = bp.getX();
        c.lastZ = bp.getZ();
        bp.setYaw(c.faceYaw);
        Location fp = figurePos(c, bp, now);
        if (c.body != null && c.body.isValid()) {
            c.body.teleport(bp);
        }
        if (c.figure != null && c.figure.isValid()) {
            c.figure.teleport(fp);
        }
        // smoke and shadows around the figure
        Location mid = fp.clone().add(0, 1.0, 0);
        Fx.burst(mid, Particle.LARGE_SMOKE, 3, 0.35, 0.02);
        Fx.burst(mid, Particle.SQUID_INK, 1, 0.3, 0.02);
        Fx.dust(mid, Color.fromRGB(10, 10, 14), 1.6f, 3, 0.35);
        if (c.ticks % 50 == 0) {
            Fx.sound(mid, Sound.AMBIENT_SOUL_SAND_VALLEY_MOOD, 0.8f, 0.6f);
        }
        if (el >= APPEAR && el < APPEAR + 0.2) {
            Fx.sound(mid, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.5f);
        }
    }

    private void finishCarry(Carry c) {
        if (c.task != null) {
            c.task.cancel();
        }
        Location poof = c.figure != null && c.figure.isValid() ? c.figure.getLocation().add(0, 1, 0) : null;
        removeEntities(c);
        carries.remove(c.rec.id);
        c.rec.wake = true;
        save();
        if (poof != null) {
            Fx.burst(poof, Particle.LARGE_SMOKE, 40, 0.8, 0.05);
            Fx.burst(poof, Particle.SQUID_INK, 20, 0.6, 0.1);
            Fx.sound(poof, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 0.4f);
        }
    }

    private void removeEntities(Carry c) {
        if (c.body != null) {
            c.body.remove();
        }
        if (c.figure != null) {
            c.figure.remove();
        }
    }

    private void guard(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            // a detail this server version does not support
        }
    }

    /** The unconscious body: a mannequin with the player's skin lying down (an armor stand if mannequins are not available). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Entity spawnBody(Location at, Player source, Rec r) {
        Entity d = null;
        try {
            Class<?> mc = Class.forName("org.bukkit.entity.Mannequin");
            d = at.getWorld().spawn(at, (Class) mc, e -> {
            });
            if (source != null) {
                try {
                    Class<?> rp = Class.forName("io.papermc.paper.datacomponent.item.ResolvableProfile");
                    for (java.lang.reflect.Method m : rp.getMethods()) {
                        if (m.getName().equals("resolvableProfile") && java.lang.reflect.Modifier.isStatic(m.getModifiers())
                                && m.getParameterCount() == 1 && m.getParameterTypes()[0].isAssignableFrom(source.getPlayerProfile().getClass())) {
                            mc.getMethod("setProfile", rp).invoke(d, m.invoke(null, source.getPlayerProfile()));
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                    // default skin
                }
            }
            try {
                mc.getMethod("setDescription", Component.class).invoke(d, Component.empty());
            } catch (Throwable ignored) {
                // default description
            }
            final Entity dd = d;
            guard(() -> dd.setPose(org.bukkit.entity.Pose.SLEEPING, true));
        } catch (Throwable t) {
            if (d != null) {
                d.remove();
            }
            d = at.getWorld().spawn(at, ArmorStand.class, a -> {
                a.setArms(true);
                a.setBasePlate(false);
                a.setRightArmPose(new EulerAngle(Math.toRadians(20), 0, Math.toRadians(10)));
                a.setLeftArmPose(new EulerAngle(Math.toRadians(20), 0, Math.toRadians(-10)));
                a.setHeadPose(new EulerAngle(Math.toRadians(25), 0, Math.toRadians(12)));
            });
        }
        final Entity e = d;
        guard(() -> e.setInvulnerable(true));
        guard(() -> e.setGravity(false));
        guard(() -> e.setPersistent(false));
        guard(() -> e.setSilent(true));
        guard(() -> e.customName(Component.text(r.name, NamedTextColor.GRAY)));
        guard(() -> e.setCustomNameVisible(true));
        if (e instanceof LivingEntity le) {
            guard(() -> le.setAI(false));
            guard(() -> le.setRemoveWhenFarAway(false));
            guard(() -> {
                org.bukkit.inventory.EntityEquipment eq = le.getEquipment();
                if (eq != null && source != null) {
                    eq.setArmorContents(source.getInventory().getArmorContents());
                    eq.setHelmetDropChance(0f);
                    eq.setChestplateDropChance(0f);
                    eq.setLeggingsDropChance(0f);
                    eq.setBootsDropChance(0f);
                }
            });
        }
        return e;
    }

    private static ItemStack black(Material m) {
        ItemStack it = new ItemStack(m);
        it.editMeta(LeatherArmorMeta.class, lm -> lm.setColor(Color.fromRGB(8, 8, 10)));
        return it;
    }

    /** The black figure: an invisible armor stand in black leather armor, arms out to carry (swap the helmet for a model later). */
    private ArmorStand spawnFigure(Location at) {
        return at.getWorld().spawn(at, ArmorStand.class, a -> {
            a.setArms(true);
            a.setBasePlate(false);
            a.setVisible(false);
            a.setGravity(false);
            a.setInvulnerable(true);
            a.setPersistent(false);
            a.setSilent(true);
            a.setRightArmPose(new EulerAngle(Math.toRadians(-85), Math.toRadians(8), 0));
            a.setLeftArmPose(new EulerAngle(Math.toRadians(-85), Math.toRadians(-8), 0));
            a.setHeadPose(new EulerAngle(Math.toRadians(10), 0, 0));
            a.getEquipment().setHelmet(black(Material.LEATHER_HELMET));
            a.getEquipment().setChestplate(black(Material.LEATHER_CHESTPLATE));
            a.getEquipment().setLeggings(black(Material.LEATHER_LEGGINGS));
            a.getEquipment().setBoots(black(Material.LEATHER_BOOTS));
        });
    }
}
