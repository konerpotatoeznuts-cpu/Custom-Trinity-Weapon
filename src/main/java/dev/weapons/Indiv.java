package dev.weapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.EulerAngle;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Indivs ("stands"). A player who has been through the Multi-Key owns one: Digital World. It hovers behind its user (a real
 * entity, so other players see it too) and can be summoned and dismissed.
 *
 * Inputs (the server cannot read a literal G key, so):
 *  - "G" = the swap-hands key (F by default; rebind it to G in the controls). Summon / dismiss. Hold sneak and press it: barrage.
 *  - Alternative: sneak three times quickly, then right-click = summon / dismiss.
 *  - Alternative: hold sneak, jump, then right-click = barrage.
 *
 * Digital World's barrage: a flurry of fast punches in front of the user for as long as they keep sneaking (10 s at most).
 * It hurts everything in reach and breaks blocks by the normal hardness rules, only much faster. 20 s cooldown afterwards.
 */
final class Indiv implements Listener {

    private static final Color CYAN = Color.fromRGB(0, 230, 210);
    private static final Color GREEN = Color.fromRGB(60, 255, 150);
    private static final Color WHITE = Color.fromRGB(235, 255, 250);

    private static final class Barrage {
        long start;
        int ticks;
        Block mining;
        double progress;
        int punchSide;
    }

    private final WeaponsPlugin plugin;
    private final NamespacedKey ownerKey;
    private final NamespacedKey standKey;
    private final Map<UUID, ArmorStand> stands = new HashMap<>();
    private final Map<UUID, Barrage> barrages = new HashMap<>();
    private final Map<UUID, Long> readyAt = new HashMap<>();
    private final Map<UUID, Long> lastToggle = new HashMap<>();
    private final Map<UUID, ArrayDeque<Long>> sneaks = new HashMap<>();
    private final Map<UUID, Long> summonArmed = new HashMap<>();
    private final Map<UUID, Long> lastJump = new HashMap<>();
    private BukkitTask task;
    private int tickNo;

    Indiv(WeaponsPlugin plugin) {
        this.plugin = plugin;
        this.ownerKey = new NamespacedKey(plugin, "indiv_owner");
        this.standKey = new NamespacedKey(plugin, "indiv_stand");
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    void shutdown() {
        if (task != null) {
            task.cancel();
        }
        for (UUID id : new java.util.ArrayList<>(stands.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                stopBarrage(p, false);
            }
            dismissQuiet(id);
        }
    }

    // ------------------------------------------------------------------ ownership

    String ownedName(Player p) {
        return p.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
    }

    boolean owns(Player p) {
        return ownedName(p) != null;
    }

    void grant(Player p) {
        p.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, "digital_world");
    }

    void revoke(Player p) {
        dismissQuiet(p.getUniqueId());
        p.getPersistentDataContainer().remove(ownerKey);
    }

    boolean summoned(Player p) {
        ArmorStand s = stands.get(p.getUniqueId());
        return s != null && s.isValid();
    }

    private double num(String path, double def) {
        return plugin.getConfig().getDouble("indiv." + path, def);
    }

    // ------------------------------------------------------------------ input

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        if (!e.isSneaking()) {
            return;
        }
        Player p = e.getPlayer();
        if (!owns(p)) {
            return;
        }
        long now = System.currentTimeMillis();
        ArrayDeque<Long> q = sneaks.computeIfAbsent(p.getUniqueId(), k -> new ArrayDeque<>());
        q.addLast(now);
        while (q.size() > 3) {
            q.removeFirst();
        }
        if (q.size() == 3 && now - q.peekFirst() <= num("triple-sneak-ms", 900)) {
            q.clear();
            summonArmed.put(p.getUniqueId(), now + 3000);
            p.sendActionBar(Component.text("Right-click to call or dismiss your Indiv", NamedTextColor.AQUA));
        }
    }

    /** A jump = the player rose sharply in one move. */
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e.getTo() != null && e.getTo().getY() - e.getFrom().getY() > 0.2 && e.getPlayer().isSneaking()) {
            lastJump.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onClick(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK)) {
            return;
        }
        Player p = e.getPlayer();
        if (!owns(p)) {
            return;
        }
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        Long armed = summonArmed.get(id);
        if (armed != null && now <= armed) {
            summonArmed.remove(id);
            e.setCancelled(true);
            toggle(p);
            return;
        }
        Long jumped = lastJump.get(id);
        if (p.isSneaking() && jumped != null && now - jumped <= num("jump-window-ms", 800)) {
            lastJump.remove(id);
            e.setCancelled(true);
            startBarrage(p);
        }
    }

    /** "G": the swap-hands key (not while a weapon is in hand: guns use it to reload). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!owns(p) || !plugin.getConfig().getBoolean("indiv.swap-key", true)) {
            return;
        }
        if (plugin.items().identify(p.getInventory().getItemInMainHand()) != null || plugin.items().identify(p.getInventory().getItemInOffHand()) != null) {
            return;
        }
        e.setCancelled(true);
        if (p.isSneaking()) {
            startBarrage(p);
        } else {
            toggle(p);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        stopBarrage(e.getPlayer(), false);
        dismissQuiet(id);
        sneaks.remove(id);
        summonArmed.remove(id);
        lastJump.remove(id);
        lastToggle.remove(id);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        stopBarrage(e.getEntity(), false);
        dismissQuiet(e.getEntity().getUniqueId());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        stopBarrage(e.getPlayer(), false);
        dismissQuiet(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ summon / dismiss

    void toggle(Player p) {
        long now = System.currentTimeMillis();
        Long last = lastToggle.get(p.getUniqueId());
        if (last != null && now - last < 1000) {
            return;
        }
        lastToggle.put(p.getUniqueId(), now);
        if (summoned(p)) {
            stopBarrage(p, false);
            Location l = stands.get(p.getUniqueId()).getLocation().add(0, 1.2, 0);
            dismissQuiet(p.getUniqueId());
            Fx.burst(l, Particle.END_ROD, 20, 0.5, 0.08);
            Fx.dust(l, CYAN, 1.4f, 20, 0.5);
            Fx.sound(l, Sound.BLOCK_BEACON_DEACTIVATE, 1.0f, 1.6f);
            p.sendActionBar(Component.text("Digital World dismissed", NamedTextColor.GRAY));
            return;
        }
        if (!plugin.protection().canUse(p)) {
            p.sendActionBar(Component.text("Abilities are disabled here.", NamedTextColor.RED));
            return;
        }
        summon(p);
    }

    private ItemStack suit(Material m) {
        ItemStack it = new ItemStack(m);
        it.editMeta(LeatherArmorMeta.class, lm -> lm.setColor(Color.fromRGB(20, 190, 175)));
        return it;
    }

    /** The model item for "model" style (a single big model worn on the head), configured in indiv.model-item. */
    private ItemStack modelItem() {
        Material m = Material.matchMaterial(plugin.getConfig().getString("indiv.model-item.material", "PAPER"));
        ItemStack it = new ItemStack(m == null ? Material.PAPER : m);
        it.editMeta(meta -> meta.customName(Component.text(plugin.getConfig().getString("indiv.model-item.name", "Digital World"))));
        try {
            it.setData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_MODEL_DATA,
                    io.papermc.paper.datacomponent.item.CustomModelData.customModelData()
                            .addString(plugin.getConfig().getString("indiv.model-item.model-data", "digital_world")).build());
        } catch (Throwable ignored) {
            // the Java pack matches on the name
        }
        return it;
    }

    private void summon(Player p) {
        Location at = standSpot(p, 0);
        boolean model = "model".equalsIgnoreCase(plugin.getConfig().getString("indiv.style", "suit"));
        ArmorStand s = p.getWorld().spawn(at, ArmorStand.class, a -> {
            a.setArms(true);
            a.setBasePlate(false);
            a.setVisible(false);
            a.setGravity(false);
            a.setInvulnerable(true);
            a.setMarker(true);
            a.setPersistent(false);
            a.setSilent(true);
            a.getPersistentDataContainer().set(standKey, PersistentDataType.STRING, p.getUniqueId().toString());
            if (model) {
                a.getEquipment().setHelmet(modelItem());
            } else {
                a.getEquipment().setHelmet(suit(Material.LEATHER_HELMET));
                a.getEquipment().setChestplate(suit(Material.LEATHER_CHESTPLATE));
                a.getEquipment().setLeggings(suit(Material.LEATHER_LEGGINGS));
                a.getEquipment().setBoots(suit(Material.LEATHER_BOOTS));
            }
            a.setRightArmPose(new EulerAngle(Math.toRadians(-10), 0, Math.toRadians(8)));
            a.setLeftArmPose(new EulerAngle(Math.toRadians(-10), 0, Math.toRadians(-8)));
        });
        stands.put(p.getUniqueId(), s);
        // arrival: a column of digital light, a ring, a rising chime
        Location l = at.clone().add(0, 1.0, 0);
        Fx.sound(l, Sound.BLOCK_BEACON_POWER_SELECT, 1.3f, 1.4f);
        Fx.sound(l, Sound.ITEM_TRIDENT_THUNDER, 0.8f, 1.8f);
        Fx.sound(l, Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, 1.0f, 1.5f);
        Fx.burst(l, Particle.END_ROD, 40, 0.5, 0.15);
        Fx.burst(l, Particle.ELECTRIC_SPARK, 40, 0.6, 0.3);
        Fx.shockwave(at.clone().add(0, 0.2, 0), CYAN, 3.0, 6);
        for (int i = 0; i < 12; i++) {
            Fx.dust(at.clone().add((Math.random() - 0.5) * 0.8, i * 0.2, (Math.random() - 0.5) * 0.8), i % 2 == 0 ? CYAN : GREEN, 1.2f, 2, 0.05);
        }
        p.sendActionBar(Component.text("Digital World!", NamedTextColor.AQUA));
        animHook("summon", p);
    }

    private void dismissQuiet(UUID id) {
        ArmorStand s = stands.remove(id);
        if (s != null) {
            s.remove();
        }
        barrages.remove(id);
    }

    /** Where the Indiv hovers: behind the user, a little to the right, bobbing. */
    private Location standSpot(Player p, int t) {
        Location pl = p.getLocation();
        double rad = Math.toRadians(pl.getYaw());
        Vector fwd = new Vector(-Math.sin(rad), 0, Math.cos(rad));
        Vector right = new Vector(-fwd.getZ(), 0, fwd.getX()).multiply(-1);
        double back = num("hover-back", 1.1);
        double side = num("hover-side", 0.6);
        double bob = Math.sin(t * 0.12) * 0.08;
        Location l = pl.clone().subtract(fwd.multiply(back)).add(right.multiply(side)).add(0, num("hover-height", 0.35) + bob, 0);
        l.setYaw(pl.getYaw());
        l.setPitch(0f);
        return l;
    }

    // ------------------------------------------------------------------ per tick

    private void tick() {
        tickNo++;
        for (Map.Entry<UUID, ArmorStand> en : new java.util.ArrayList<>(stands.entrySet())) {
            Player p = Bukkit.getPlayer(en.getKey());
            ArmorStand s = en.getValue();
            if (p == null || !p.isOnline() || p.isDead() || !s.isValid() || !s.getWorld().equals(p.getWorld())) {
                dismissQuiet(en.getKey());
                continue;
            }
            Barrage b = barrages.get(en.getKey());
            if (b != null) {
                barrageTick(p, s, b);
            } else {
                s.teleport(standSpot(p, tickNo));
                if (tickNo % 6 == 0) {
                    Location l = s.getLocation().add(0, 1.0, 0);
                    Fx.dust(l, CYAN, 0.9f, 1, 0.35);
                    if (tickNo % 18 == 0) {
                        Fx.burst(l, Particle.ELECTRIC_SPARK, 1, 0.3, 0.02);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Digital World: the barrage

    void startBarrage(Player p) {
        UUID id = p.getUniqueId();
        if (!summoned(p)) {
            p.sendActionBar(Component.text("Summon your Indiv first.", NamedTextColor.GRAY));
            return;
        }
        if (barrages.containsKey(id)) {
            return;
        }
        Long ready = readyAt.get(id);
        long now = System.currentTimeMillis();
        if (ready != null && now < ready) {
            p.sendActionBar(Component.text("Digital World barrage: " + ((ready - now + 999) / 1000) + "s", NamedTextColor.RED));
            return;
        }
        if (!plugin.protection().canUse(p)) {
            p.sendActionBar(Component.text("Abilities are disabled here.", NamedTextColor.RED));
            return;
        }
        Barrage b = new Barrage();
        b.start = now;
        barrages.put(id, b);
        Fx.sound(p.getLocation(), Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.0f, 1.6f);
        animHook("barrage", p);
    }

    private void stopBarrage(Player p, boolean cooldown) {
        Barrage b = barrages.remove(p.getUniqueId());
        if (b == null) {
            return;
        }
        if (b.mining != null) {
            p.sendBlockDamage(b.mining.getLocation(), 0f);
        }
        ArmorStand s = stands.get(p.getUniqueId());
        if (s != null) {
            s.setRightArmPose(new EulerAngle(Math.toRadians(-10), 0, Math.toRadians(8)));
            s.setLeftArmPose(new EulerAngle(Math.toRadians(-10), 0, Math.toRadians(-8)));
        }
        if (cooldown) {
            readyAt.put(p.getUniqueId(), System.currentTimeMillis() + (long) (num("barrage-cooldown", 20) * 1000));
            p.sendActionBar(Component.text("Digital World rests for " + (int) num("barrage-cooldown", 20) + "s", NamedTextColor.GRAY));
        }
    }

    private void barrageTick(Player p, ArmorStand s, Barrage b) {
        long now = System.currentTimeMillis();
        double maxSec = num("barrage-max-seconds", 10.0);
        if (!p.isSneaking() && b.ticks > 4 || now - b.start > maxSec * 1000) {
            stopBarrage(p, true);
            return;
        }
        b.ticks++;
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        // the Indiv stands in front of its user at chest height and throws punches with alternating arms
        Location front = p.getLocation().add(dir.clone().setY(0).normalize().multiply(num("barrage-stand-distance", 1.3))).add(0, 0.1, 0);
        front.setYaw(p.getLocation().getYaw());
        front.setPitch(0f);
        s.teleport(front);
        double wob = Math.sin(b.ticks * 1.7) * 0.25;
        boolean right = (b.ticks & 1) == 0;
        EulerAngle out = new EulerAngle(Math.toRadians(-90) + wob, Math.toRadians(right ? -6 : 6), 0);
        EulerAngle back = new EulerAngle(Math.toRadians(-35), 0, Math.toRadians(right ? -10 : 10));
        s.setRightArmPose(right ? out : back);
        s.setLeftArmPose(right ? back : out);
        if (b.ticks % 3 == 0) {
            List<String> shouts = plugin.getConfig().getStringList("indiv.barrage-shouts");
            if (!shouts.isEmpty()) {
                p.sendActionBar(Component.text(shouts.get(ThreadLocalRandom.current().nextInt(shouts.size())), NamedTextColor.AQUA));
            }
            Fx.sound(front, Sound.ENTITY_PLAYER_ATTACK_STRONG, 0.9f, 1.0f + ThreadLocalRandom.current().nextFloat() * 0.5f);
        }
        if (b.ticks % 2 != 0) {
            return;
        }
        // where do the punches land?
        double reach = num("barrage-reach", 5.0);
        RayTraceResult hit = p.getWorld().rayTrace(eye, dir, reach, FluidCollisionMode.NEVER, true, 0.35,
                en -> en instanceof LivingEntity && !en.equals(p) && !en.equals(s) && !(en instanceof ArmorStand) && Combat.valid(plugin, p, en));
        Location impact = hit != null && hit.getHitPosition() != null ? hit.getHitPosition().toLocation(p.getWorld()) : eye.clone().add(dir.clone().multiply(reach));
        flurry(impact);
        if (hit != null && hit.getHitEntity() instanceof LivingEntity le) {
            if (b.mining != null) {
                p.sendBlockDamage(b.mining.getLocation(), 0f);
                b.mining = null;
                b.progress = 0;
            }
            Combat.damage(le, num("punch-damage", 0.5) * Combat.strength(p), p);
            Vector push = dir.clone().setY(0);
            if (push.lengthSquared() > 0.01) {
                le.setVelocity(push.normalize().multiply(0.12).setY(0.06));
            }
            Fx.burst(le.getLocation().add(0, le.getHeight() / 2.0, 0), Particle.CRIT, 4, 0.3, 0.2);
        } else if (hit != null && hit.getHitBlock() != null) {
            mine(p, b, hit.getHitBlock());
        } else if (b.mining != null) {
            p.sendBlockDamage(b.mining.getLocation(), 0f);
            b.mining = null;
            b.progress = 0;
        }
    }

    /** A burst of fists at the impact point. */
    private void flurry(Location at) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 3; i++) {
            Location l = at.clone().add((r.nextDouble() - 0.5) * 0.9, (r.nextDouble() - 0.5) * 0.9, (r.nextDouble() - 0.5) * 0.9);
            Fx.dust(l, r.nextBoolean() ? CYAN : GREEN, 1.3f, 2, 0.05);
            Fx.burst(l, Particle.ELECTRIC_SPARK, 1, 0.1, 0.1);
        }
        Fx.burst(at, Particle.CRIT, 2, 0.3, 0.2);
        Fx.dust(at, WHITE, 1.0f, 1, 0.1);
    }

    /** Breaks blocks like mining does (hardness decides how long it takes) but at a much higher speed. Done every 2 ticks. */
    private void mine(Player p, Barrage b, Block block) {
        Material m = block.getType();
        double hard = m.getHardness();
        if (m.isAir() || hard < 0 || plugin.getConfig().getStringList("indiv.unbreakable").contains(m.name())) {
            if (b.mining != null) {
                p.sendBlockDamage(b.mining.getLocation(), 0f);
                b.mining = null;
                b.progress = 0;
            }
            return;
        }
        if (b.mining == null || !b.mining.equals(block)) {
            if (b.mining != null) {
                p.sendBlockDamage(b.mining.getLocation(), 0f);
            }
            b.mining = block;
            b.progress = 0;
        }
        // vanilla: progress per tick = speed / hardness / 30 (with the right tool). Two ticks pass between punches.
        double speed = num("mining-speed", 30.0);
        b.progress += Math.min(1.0, (speed / Math.max(0.05, hard) / 30.0) * 2.0);
        if (b.progress < 1.0) {
            p.sendBlockDamage(block.getLocation(), (float) Math.min(0.99, b.progress));
            if (b.ticks % 4 == 0) {
                Fx.sound(block.getLocation().add(0.5, 0.5, 0.5), block.getBlockData().getSoundGroup().getHitSound(), 0.8f, 0.8f);
            }
            return;
        }
        b.mining = null;
        b.progress = 0;
        p.sendBlockDamage(block.getLocation(), 0f);
        BlockBreakEvent ev = new BlockBreakEvent(block, p);
        Bukkit.getPluginManager().callEvent(ev);
        if (ev.isCancelled()) {
            return; // protected (WorldGuard etc.)
        }
        Location c = block.getLocation().add(0.5, 0.5, 0.5);
        block.getWorld().spawnParticle(Particle.BLOCK, c, 14, 0.3, 0.3, 0.3, block.getBlockData());
        Fx.sound(c, block.getBlockData().getSoundGroup().getBreakSound(), 1.0f, 0.9f);
        block.breakNaturally(new ItemStack(Material.NETHERITE_PICKAXE));
    }

    private void animHook(String stage, Player p) {
        for (String c : plugin.getConfig().getStringList("indiv.animation-commands." + stage)) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c.replace("%player%", p.getName()).replace("%uuid%", p.getUniqueId().toString()));
        }
    }
}
