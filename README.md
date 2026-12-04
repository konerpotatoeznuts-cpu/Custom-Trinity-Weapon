# CustomWeapons (Paper 26.2, Java 25)

Ten custom weapons with abilities. Everyone can use the abilities of a weapon they hold; weapons only come from `/weapon give`. Optional WorldGuard support: abilities can never hurt players where the `pvp` flag is `deny`.

## Commands (OP / `customweapons.admin`)

```
/weapon give <player> <weapon>     e.g. /weapon give Steve excalibur
/weapon list
/weapon reload                     reloads config.yml
/weapon check [player]             shows why abilities might not work for someone
```

Weapon ids: `durandal`, `eldritch_mace`, `halberd_of_despair`, `prismatic_blade`, `warden_whip`,
`medusas_revolver`, `miners_handy_tool`, `excalibur`, `fantasy_tamer`, `great_axe`.
Abilities only work on items given with `/weapon give` (they carry a hidden tag). Weapons cannot be renamed at an anvil. Durandal, Eldritch Mace and Halberd of Despair are unbreakable and cannot be enchanted; the Revolver accepts only Unbreaking and Mending. (`/enchant` by OPs is not blocked.)

**Old items must be re-given** after this update to get the new stats and abilities.

## Weapons

| Weapon | Base item | Abilities |
|---|---|---|
| Durandal | iron sword | Hit: lifesteal + lightning (15s). Right-click: Heavenly Beam, 100 block range, 10 block radius, 5s, 1 heart/s, stuns, breaks blocks above the target (60s). Hidden Fire Aspect II + Sharpness I |
| Eldritch Mace | mace | Smash attack: 40% shockwave + crater. Right-click: dash (20s). Sneak + right-click: 3D pull (60s). Hidden Wind Burst/Density/Breach |
| Halberd of Despair | netherite spear | Hit: hotbar scramble, stun, 4 wither skeletons (40s); disables shields. Sneak + right-click: Reaping Spin, 4.5 blocks, 5s, 1 heart/s + Wither + slow pull (30s) |
| Prismatic Blade | diamond sword | Sneak-charge + right-click: flashbang (15s). Players get a white screen flash, mobs Blindness. Heavy: more damage, slower swing, Slowness II |
| Warden Whip | wooden sword | Right-click: sonic boom (30s). 4.5 block reach, hidden Knockback II |
| Medusa's Revolver | crossbow | 6 bullets. Reload time depends on bullets loaded: 1=1s, 2=2.4s, 3=3s, 4=3.8s, 5=4.5s, 6=5s |
| Miner's Handy Tool | diamond pickaxe | Diamond speed on all blocks, vein miner, auto-smelt |
| Excalibur | iron sword | Sneak + right-click: slash dash (15s). Right-click: rising slash, 2 block fan, 3 hearts, launches (15s). Hidden Fire Aspect II + Sharpness I |
| Fantasy Tamer | stick | Hit a wild mob to start a timing minigame (floating circle + shrinking ring, one round per difficulty point; early clicks cost lives) and tame it (not the Ender Dragon). Right-click a pet: sit/follow. Pets fight what you hit and what hits you. Sneak to charge, right-click: recall all pets within 20 blocks (60s) |
| Great Axe | netherite axe | 11 damage, slow, Slowness I. Right-click: throw. Hits a block: grapple (20s). Hits a mob/player: pulled to you, 3.5 hearts (25s) |
| Sea Truncheon | trident | Hidden Sharpness 5, Impaling 5, Unbreaking 5, Mending. Hold right-click and release like a vanilla trident throw: riptide dash anywhere (no cooldown); hitting a mob does a mace-style smash (stronger with Strength). Quick tap right-click: summon rain (20% thunderstorm, 10 min). Sneak-charge + right-click: tsunami (10s charge; 15s rain, 25s lake, 35s both). Dolphin's Grace II in water. Dead in desert/savanna/badlands |
| Sonic's Shoes | netherite boots (worn) | Run to build momentum (faster downhill), auto-step blocks. Fast enough: run on water, up walls, across ceilings. Sneak while running fast = roll. Jump = spin ball, land on a mob to hurt it and bounce. Sneak + right-click (up to 5) then stop sneaking = Spin Dash |
| Smoke Grenade | egg | Right-click: full throw. Sneak + right-click: low throw. Counter-Strike 2 throw speed, gravity and bounces; pops when it stops into a smoke cloud that fills the room (not through walls), lasts 18s, puts out fires. Arrows, bullets, throwables, explosions and every weapon ability punch holes in it |
| AK-47 | crossbow | Hold right-click: full auto (600 RPM, 30 rounds), CS2 spray pattern, headshots x4, wallbang through thin blocks. F / right-click empty = reload (arrows) |
| Rocket Launcher | crossbow | Right-click: fire a rocket. CS2 HE-grenade blast (8.75 blocks, no damage through walls, hurts you too). F = reload (firework rocket) |
| Cryo Tempest | bow | Frost arrows slow and freeze. Shoot while sneaking (aim up): the arrow flies on, let go of sneak and frost arrows rain where it is (25s). Shoot, then double-sneak mid-flight: pilot the arrow by looking, it explodes on the first hit; harder draw = faster, stronger, bigger blast, quicker turning (12s). Ammo: arrow |

The white bar in the hotbar is the normal item cooldown (like Ender Pearls). Weapons with two abilities only show it when
both are cooling down. Medusa's Revolver shows its gaze cooldown on the action bar.

Everything is tunable in `config.yml`.

## Textures


See `resourcepack-placeholders/README.txt`.

## Build

Requires JDK 25 and Maven: `mvn clean package` gives `target/CustomWeapons.jar`.
The included GitHub workflow does this for you (Actions tab, artifact `CustomWeapons-jar`).


### Sea Truncheon notes
- The wave is made of semi-transparent block displays (no collision). Bedrock players can't see those, so they get a particle wave instead.
- "Lake" = at least `lake-min-blocks` connected water blocks around you. "Rain" = storm with open sky above you.
- Powers are disabled in desert, savanna and badlands biomes (`disabled-biomes`). Riptide is implemented by the plugin (no real Riptide enchant), so it works on land and the trident can't be thrown.
- Flashbang now also applies Slowness III and removes jumping for `immobilize-seconds`.


### Damage
`damage:` in config.yml controls the global buff: ability damage is multiplied (default x2.5), 60% of it ignores armor, and weapon swings add 50% of their damage as armor-piercing damage. Strength multiplies the halberd spin, whip, revolver, great axe, Excalibur slash + uppercut and the trident smash (Strength I = x1.5, II = x2).
The flashbang's Java screen is six huge flat-white see-through panels boxed around your camera (covers first person and third person front and back), shown only to the flashed player. Bedrock uses a real camera fade.

### Sonic's Shoes notes
- Wear them as boots. The spin dash click works with an empty hand or non-weapon items (a custom weapon in hand keeps its own sneak + right-click).
- Wall and ceiling running has no time limit by default (`wall-max-ticks: 0`), which needs `allow-flight=true` in server.properties; without it set `wall-max-ticks: 60`.
- Running on water uses a client-side glass floor under you, so nothing changes in the world.
- Bedrock sees the tsunami as a thin wall of client-side water instead of display blocks.

### /weapons config (everyone)
Opens a menu: spin / trail / electric colors (incl. rainbow), spin ball, speed trail and electric sparks on or off, particles on or off for all weapons or each weapon, weapon sounds, and the flashbang white screen. Settings are saved per player and only change what that player sees and hears. Particles from a weapon are matched by the code that spawns them, so new weapons need an entry in `Fx.SOURCES` to get their own toggle.
- Spin dash tip: hold any item (an empty hand sends no right-click in the air) and sneak, then right-click up to 5 times. Keep sneaking to keep spinning; let go of sneak to launch.

## Death messages
When an ability kills a player, chat shows a message written for that weapon ("... was flattened by X's Eldritch Mace") instead of
"was killed by magic". Edit the lines in `Deaths.java`; turn off with `death-messages.enabled: false`.

## Animation hooks
`animations:` in config.yml runs console commands on weapon events (use, hit, fire, reload, throw, spin_dash_charge,
spin_dash_launch), so a model plugin (BetterModel, ModelEngine, Animated Java datapacks) can play an animation.
Java Edition only: Bedrock players (Geyser) cannot see display-entity models.

## Ability animations
Every ability now plays a built-in animation: a ghost copy of the weapon (with its own texture) slashes, smashes, spins, thrusts,
cuts upward or rises into the air around the player. Guns flip in front of you while reloading. Java players see it; Bedrock
players keep the particles. Turn off with `animations.ghost-weapon: false` (or per player: the weapon's particles toggle in `/weapons config`).
Custom Blockbench models can still be wired through the `animations:` command hooks (`ability_<name>` events).

## BetterModel animations
Install BetterModel, put a player model (Blockbench, like the `steve.bbmodel` BetterModel creates) in
`plugins/BetterModel/players/weapons.bbmodel` and add animations named `<weapon id>_<event>`: `halberd_of_despair_spin`,
`excalibur_uppercut`, `durandal_beam`, `ak47_reload`, `ak47_fire`, `rocket_launcher_reload`, `medusas_revolver_reload`,
`sonic_shoes_spin_dash_launch`, ... The plugin plays them on the player with BetterModel's API (nothing to install on the
plugin side, it finds BetterModel by itself). Missing animation = the built-in ghost weapon plays instead.
Test one by hand (op): `/bettermodel play weapons ak47_reload`. Settings under `animations.bettermodel` in config.yml.


## Cross-play PvP (Bedrock vs Java)

The rules follow the **attacker's** platform (Floodgate UUID), set under `pvp:` in `config.yml`.

- Bedrock attackers: no attack cooldown (spam clicking deals full damage), no sweeping hits, Bedrock-style fixed knockback.
- Java attackers: vanilla Java PvP (cooldown, sweeping, sprint knockback, crits).
- Custom weapons are linked in: a Bedrock player swinging one gets full-damage hits with no cooldown wait, and the weapon's own knockback and abilities are untouched.
- `pvp.mode: java` or `bedrock` forces one ruleset for everybody (for testing). `pvp.bedrock.damage-multiplier` balances spam clicking.

### Bedrock balance

Bedrock has no attack cooldown and its axes hit one point below the same-tier sword, so `pvp.bedrock` also applies:
- `axe-one-behind-sword`: an axe deals (sword damage - 1) instead of Java's 7 / 9 / 10.
- `spam-balance` + `spam-floor`: swinging faster than the weapon's Java swing time scales damage down (never below the floor), so a sword spammed at the 10-tick hit gap deals 80% per hit, the same damage per second as a Java player timing hits. Timed hits are always full damage.
- Custom weapons keep their own damage numbers.

### Performance

Particles, sounds and effects are exactly as before, but cheaper to send: one player list per world per tick is shared by every effect, looping effects (rings, lines, smoke clouds) find their weapon once instead of per particle, and settings lookups no longer build strings. Players who get low FPS can switch on **Low-FPS mode** in `/weapon config` (clock icon): only that player gets fewer, closer particles. It is off by default.


## New items

- **AK-47 Magazine** (iron nugget, stacks to 16): there is an **empty** magazine and a loaded one, and each remembers its rounds (0-30). Craft an empty one with **8 iron ingots in a ring**. **Right-click** a magazine to load 1 arrow from your inventory, **sneak + right-click** to load 5. Reloading the AK-47 uses the fullest magazines first, then loose arrows, and the used magazine comes back empty (or with the rounds the gun did not need). `/weapon give <player> magazine [amount]` (full) or `empty_magazine`.
- **Trinity Dihrama** (magma cream): right-click, and the whole server is told who used it and where (X Y Z). For 24 real hours (`dihrama.duration-hours: 24`, also counting while offline) the user has 20 hearts, Speed III, Strength III, and every villager trade is free (what it cost comes straight back). While active the player holds the permission `trinity.dihrama.active` (also set in LuckPerms), which a kill shop plugin can use to make items free. `/weapon give <player> dihrama [amount]`.

## Bullets

Java players see a real 3D bullet model fly down AK-47 and revolver shots (resource pack, `bullets:` in config), and bullets leave holes in walls that fade after 25 seconds (`bullet-holes:`). Bedrock keeps the particle tracer and sees dark specks for holes.

## Pilot camera (Cryo Tempest, Java)
The camera now rides an invisible seat that follows the arrow, so your mouse aims normally. Your body is hidden and
invulnerable while a decoy stands where you were. Tune the camera height with `pilot-camera-offset`.

## Trident riptide smash
Plain tridents get the mace smash ONLY while riptiding. Bonus damage grows with the height above ground/water
(`trident-smash:` in config).

## Eldritch Mace combo
Hits in a row (a pause longer than `combo-window`, or standing on the ground for a second, ends it) widen the reach and aim cone
of your swings, so near-misses connect. 3 hits: bigger crater and more shockwave chance. 7 hits: stuns the target 1.5 s.
10 hits: sneak mid-air to dive.

## Excalibur: Ground Slash
Double sneak at least 4 blocks up: slam down for damage, a 2 s stun and a 20 s bleed (more damage the more hits the victim takes) and
a blood trail. 30 s cooldown.

## Items in /weapon give
`/weapon give <player> dihrama|magazine|empty_magazine [amount]` (also listed by `/weapon list`).
Placeholders: `resourcepack-placeholders` (Java) and `bedrock-placeholders` (Bedrock) already include the Trinity Dihrama.

## Azathriel (netherite hoe)
6 damage like a netherite pickaxe, swing speed of a netherite axe.
- Right-click: Crimson Barrage, 5 slow heavy crescent slashes; the last one slams the ground, throws targets up and stuns them in the air. 25 s.
- Double sneak + right-click: Blood Domain, a red dome and a huge AOE. Needs a marked target of yours within 20 blocks; marked targets take 1.5x and the mark is spent.
- Passive: a 10-hit combo (same target, 3 s between hits) marks it. The sigil shows above the head. Hitting your marked target has a 50% chance of healing you a heart. The mark fades after 60 s without a hit.

## Angel's Wings (elytra)
Worn in the chest slot: flies like an elytra, protects like a netherite chestplate (8 armor, 3 toughness, 0.1 knockback resistance).
- Passive: flying into an entity deals 4 hearts.
- Right-click while flying at an entity: lock-on charge (big damage, knockback, disables shields). 30 s.
- Double sneak, hold the last sneak: the wings wrap around you and block everything from every side. Stronger hits drain the shield faster;
  if it breaks you are stunned for 3 s. No cooldown, it recovers by itself.
Textures: the Java and Bedrock placeholder packs now include `azathriel` and `angels_wings`.

## Multi-Key and Indiv "Digital World"
`/weapon give <player> multikey`. Right-click twice (confirmation): the user stabs themselves with the key, turns it, gets sick and
blacks out. They cannot join for 10 real minutes (the server only says "<name> blacked out"). Others see their body lying down; a black
figure lifts it and carries it to the bed / spawn over those 10 minutes. On rejoining: "you feel something different..." and a chat hint.
They now own Digital World. Testing: `/weapon indiv grant <player>`, `/weapon wake <player>` ends a blackout early.

Controls (a server cannot read a literal G key): "G" = the swap-hands key (rebind swap hands to G in the controls; it is ignored while a
custom weapon is in hand). Alternatives: sneak 3x fast + right-click = summon/dismiss; hold sneak + jump + right-click = barrage.
Hold sneak + "G": barrage of punches (as long as you keep sneaking, 10 s max, 20 s cooldown). It hurts targets and breaks blocks by their
hardness, but much faster. All numbers are under `multikey:` and `indiv:` in config.yml.

Models and animations: the Indiv is an armor stand (visible to everyone, Java and Bedrock). `style: suit` is a posable cyan armor suit
(the punches are animated by arm poses). `style: model` puts one model item on its head: replace the placeholder `digital_world` model
(Java pack) and add a Bedrock attachable. Both have `animation-commands` hooks (console commands) at each stage, so BetterModel or a
similar plugin can play real animations. Bedrock cannot see display entities, so the armor-stand route is the one that works for both.
