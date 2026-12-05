package com.vexom.railgun;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class VexRailgun extends JavaPlugin implements Listener, TabExecutor {

    private static final String T_CUSHION = "vexrailgun_cushion";
    private static final String T_SEAT = "vexrailgun_seat";
    private static final String T_PROJ = "vexrailgun_proj";

    /** x/y/z is the pressure plate block. */
    private record Railgun(String id, World world, int x, int y, int z, BlockFace facing,
                           UUID display, UUID interaction) {
    }

    private record Snap(Location loc, BlockData data) {
    }

    private final Map<UUID, List<Snap>> undo = new HashMap<>();
    private final Map<String, Railgun> byPlate = new HashMap<>();
    private final Map<String, Long> lastFired = new HashMap<>();
    private File dataFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "railguns.yml");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("spawnrailgun");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
        getLogger().info("VexRailgun v" + getPluginMeta().getVersion() + " enabled, "
                + byPlate.size() + " railgun(s) loaded");
    }

    @Override
    public void onDisable() {
        for (World w : Bukkit.getWorlds()) {
            for (ArmorStand a : w.getEntitiesByClass(ArmorStand.class)) {
                if (a.getScoreboardTags().contains(T_SEAT)) a.remove();
            }
        }
    }

    // ---------- persistence ----------

    private static String key(World w, int x, int y, int z) {
        return w.getName() + ":" + x + ":" + y + ":" + z;
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (Exception e) {
            return null;
        }
    }

    private void load() {
        byPlate.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection s = y.getConfigurationSection("railguns");
        if (s == null) return;
        for (String id : s.getKeys(false)) {
            ConfigurationSection c = s.getConfigurationSection(id);
            if (c == null) continue;
            World w = Bukkit.getWorld(c.getString("world", ""));
            if (w == null) continue;
            BlockFace face;
            try {
                face = BlockFace.valueOf(c.getString("facing", "SOUTH"));
            } catch (IllegalArgumentException e) {
                face = BlockFace.SOUTH;
            }
            Railgun r = new Railgun(id, w, c.getInt("x"), c.getInt("y"), c.getInt("z"), face,
                    uuid(c.getString("display", "")), uuid(c.getString("interaction", "")));
            byPlate.put(key(w, r.x(), r.y(), r.z()), r);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Railgun r : byPlate.values()) {
            String p = "railguns." + r.id() + ".";
            y.set(p + "world", r.world().getName());
            y.set(p + "x", r.x());
            y.set(p + "y", r.y());
            y.set(p + "z", r.z());
            y.set(p + "facing", r.facing().name());
            y.set(p + "display", r.display() == null ? "" : r.display().toString());
            y.set(p + "interaction", r.interaction() == null ? "" : r.interaction().toString());
        }
        try {
            getDataFolder().mkdirs();
            y.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Could not save railguns.yml: " + e.getMessage());
        }
    }

    // ---------- building ----------

    private static Block rel(Block b, BlockFace f, int n) {
        return b.getRelative(f.getModX() * n, 0, f.getModZ() * n);
    }

    private void spawnRailgun(Player p) {
        BlockFace face = p.getFacing();
        if (face != BlockFace.NORTH && face != BlockFace.EAST
                && face != BlockFace.SOUTH && face != BlockFace.WEST) {
            face = BlockFace.SOUTH;
        }

        Block plate = p.getLocation().getBlock().getRelative(face.getModX() * 3, 0, face.getModZ() * 3);
        World w = plate.getWorld();
        Block baseCenter = plate.getRelative(BlockFace.DOWN);

        // platform 3x3 + under the barrel
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                baseCenter.getRelative(dx, 0, dz).setType(Material.STONE_BRICKS);
            }
        }
        for (int n = 2; n <= 3; n++) rel(baseCenter, face, n).setType(Material.STONE_BRICKS);

        // barrel
        for (int n = 1; n <= 3; n++) rel(plate, face, n).setType(Material.POLISHED_BLACKSTONE);

        // pressure plate
        plate.setType(Material.STONE_PRESSURE_PLATE);

        // cushion: visible but no collision, so people fall straight through it
        double cushionH = getConfig().getDouble("cushion-height", 4);
        double cy = plate.getY() + cushionH;
        BlockDisplay display = w.spawn(new Location(w, plate.getX(), cy, plate.getZ()), BlockDisplay.class, e -> {
            e.setBlock(Material.PINK_WOOL.createBlockData());
            e.addScoreboardTag(T_CUSHION);
            e.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f), new Quaternionf(),
                    new Vector3f(1f, 0.4f, 1f), new Quaternionf()));
        });
        Interaction click = w.spawn(new Location(w, plate.getX() + 0.5, cy, plate.getZ() + 0.5), Interaction.class, e -> {
            e.setInteractionWidth(1.0f);
            e.setInteractionHeight(0.4f);
            e.addScoreboardTag(T_CUSHION);
        });

        Railgun r = new Railgun(display.getUniqueId().toString(), w, plate.getX(), plate.getY(), plate.getZ(),
                face, display.getUniqueId(), click.getUniqueId());
        byPlate.put(key(w, r.x(), r.y(), r.z()), r);
        save();

        p.sendMessage(Component.text("Railgun spawned. Right-click the pink cushion to sit, sneak to drop onto the plate.",
                NamedTextColor.GREEN));
    }

    private void removeNearest(Player p) {
        Railgun best = null;
        double bestD = 15 * 15;
        for (Railgun r : byPlate.values()) {
            if (!r.world().equals(p.getWorld())) continue;
            double d = p.getLocation().distanceSquared(new Location(r.world(), r.x() + 0.5, r.y(), r.z() + 0.5));
            if (d < bestD) {
                bestD = d;
                best = r;
            }
        }
        if (best == null) {
            p.sendMessage(Component.text("No railgun within 15 blocks.", NamedTextColor.RED));
            return;
        }
        Railgun r = best;
        Block plate = r.world().getBlockAt(r.x(), r.y(), r.z());
        Block baseCenter = plate.getRelative(BlockFace.DOWN);

        if (plate.getType() == Material.STONE_PRESSURE_PLATE) plate.setType(Material.AIR);
        for (int n = 1; n <= 3; n++) {
            Block b = rel(plate, r.facing(), n);
            if (b.getType() == Material.POLISHED_BLACKSTONE) b.setType(Material.AIR);
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Block b = baseCenter.getRelative(dx, 0, dz);
                if (b.getType() == Material.STONE_BRICKS) b.setType(Material.AIR);
            }
        }
        for (int n = 2; n <= 3; n++) {
            Block b = rel(baseCenter, r.facing(), n);
            if (b.getType() == Material.STONE_BRICKS) b.setType(Material.AIR);
        }
        if (r.display() != null) {
            Entity e = Bukkit.getEntity(r.display());
            if (e != null) e.remove();
        }
        if (r.interaction() != null) {
            Entity e = Bukkit.getEntity(r.interaction());
            if (e != null) e.remove();
        }
        byPlate.remove(key(r.world(), r.x(), r.y(), r.z()));
        save();
        p.sendMessage(Component.text("Railgun removed.", NamedTextColor.YELLOW));
    }

    // ---------- schematic paste (.schem) ----------

    private static final String[] LATE = {"torch", "wire", "repeater", "comparator", "lever", "button",
            "plate", "rail", "door", "sign", "ladder", "carpet", "banner"};

    private static boolean isAir(String state) {
        return state.startsWith("minecraft:air") || state.startsWith("minecraft:cave_air")
                || state.startsWith("minecraft:void_air");
    }

    private static boolean late(String state) {
        for (String k : LATE) if (state.contains(k)) return true;
        return false;
    }

    private void pasteSchematic(Player p, File file) {
        SchemReader.Schematic s;
        try {
            s = SchemReader.read(file);
        } catch (IOException e) {
            p.sendMessage(Component.text("Could not read " + file.getName() + ": " + e.getMessage(), NamedTextColor.RED));
            return;
        }
        if (s.blocks().length > getConfig().getInt("max-volume", 200000)) {
            p.sendMessage(Component.text("That schematic is too big (max-volume in config.yml).", NamedTextColor.RED));
            return;
        }

        boolean pasteAir = getConfig().getBoolean("paste-air", true);
        boolean fill = getConfig().getBoolean("fill-chests-with-armor-stands", true);

        BlockData[] parsed = new BlockData[s.palette().length];
        for (int i = 0; i < parsed.length; i++) {
            String st = s.palette()[i];
            if (st == null) continue;
            try {
                parsed[i] = Bukkit.createBlockData(st);
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Skipping unknown block in schematic: " + st);
            }
        }

        Location base = p.getLocation();
        World w = base.getWorld();
        int bx = base.getBlockX() + s.offX();
        int by = base.getBlockY() + s.offY();
        int bz = base.getBlockZ() + s.offZ();

        List<Snap> snaps = new ArrayList<>();
        int placed = 0;
        for (int pass = 0; pass < 2; pass++) {
            for (int y = 0; y < s.height(); y++) {
                for (int z = 0; z < s.length(); z++) {
                    for (int x = 0; x < s.width(); x++) {
                        int id = s.blocks()[s.index(x, y, z)];
                        BlockData bd = parsed[id];
                        String st = s.palette()[id];
                        if (bd == null || st == null) continue;
                        if (late(st) != (pass == 1)) continue;
                        if (!pasteAir && isAir(st)) continue;

                        Block b = w.getBlockAt(bx + x, by + y, bz + z);
                        snaps.add(new Snap(b.getLocation(), b.getBlockData()));
                        b.setBlockData(bd, false);
                        placed++;

                        Material m = bd.getMaterial();
                        if (fill && (m == Material.CHEST || m == Material.TRAPPED_CHEST)
                                && b.getState() instanceof Chest ch) {
                            Inventory inv = ch.getBlockInventory();
                            for (int i = 0; i < inv.getSize(); i++) inv.setItem(i, new ItemStack(Material.ARMOR_STAND, 64));
                        }
                    }
                }
            }
        }
        undo.put(p.getUniqueId(), snaps);
        p.sendMessage(Component.text("Pasted " + file.getName() + " (" + s.width() + "x" + s.height() + "x" + s.length()
                + ", " + placed + " blocks). /spawnrailgun undo to remove it.", NamedTextColor.GREEN));
    }

    private void undoPaste(Player p) {
        List<Snap> snaps = undo.remove(p.getUniqueId());
        if (snaps == null) {
            p.sendMessage(Component.text("Nothing to undo.", NamedTextColor.RED));
            return;
        }
        for (int i = snaps.size() - 1; i >= 0; i--) {
            Snap sn = snaps.get(i);
            sn.loc().getBlock().setBlockData(sn.data(), false);
        }
        p.sendMessage(Component.text("Paste undone.", NamedTextColor.YELLOW));
    }

    // ---------- firing ----------

    private Location jitter(Location base) {
        return base.clone().add((Math.random() - 0.5) * 0.5, (Math.random() - 0.5) * 0.4, (Math.random() - 0.5) * 0.5);
    }

    private void fire(Railgun r) {
        World w = r.world();
        var cfg = getConfig();
        Vector dir = new Vector(r.facing().getModX(), cfg.getDouble("pitch", 0.05), r.facing().getModZ()).normalize();
        Location muzzle = new Location(w, r.x() + 0.5 + r.facing().getModX() * 4, r.y() + 0.6,
                r.z() + 0.5 + r.facing().getModZ() * 4);

        for (int i = 0; i < cfg.getInt("arrows", 8); i++) {
            Arrow a = w.spawnArrow(jitter(muzzle), dir, (float) cfg.getDouble("arrow-speed", 4.0), 1.0f);
            a.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
            a.setCritical(true);
            a.addScoreboardTag(T_PROJ);
        }

        int fuse = cfg.getInt("tnt-fuse-ticks", 40);
        for (int i = 0; i < cfg.getInt("tnt", 3); i++) {
            TNTPrimed t = w.spawn(jitter(muzzle), TNTPrimed.class, e -> {
                e.setFuseTicks(fuse);
                e.addScoreboardTag(T_PROJ);
            });
            t.setVelocity(dir.clone().multiply(cfg.getDouble("tnt-speed", 2.0)));
        }

        EntityType cartType = "tnt".equalsIgnoreCase(cfg.getString("minecart-type", "normal"))
                ? EntityType.TNT_MINECART : EntityType.MINECART;
        long life = Math.max(20, cfg.getLong("minecart-lifetime-ticks", 200));
        for (int i = 0; i < cfg.getInt("minecarts", 2); i++) {
            Entity m = w.spawnEntity(jitter(muzzle), cartType);
            m.addScoreboardTag(T_PROJ);
            m.setVelocity(dir.clone().multiply(2.0));
            getServer().getScheduler().runTaskLater(this, () -> {
                if (m.isValid()) m.remove();
            }, life);
        }

        for (int i = 0; i < cfg.getInt("wind-charges", 4); i++) {
            WindCharge wc = w.spawn(jitter(muzzle), WindCharge.class, e -> e.addScoreboardTag(T_PROJ));
            wc.setVelocity(dir.clone().multiply(cfg.getDouble("wind-speed", 2.0)));
        }

        w.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 2f, 1.4f);
    }

    // ---------- events ----------

    @EventHandler
    public void onPlate(PlayerInteractEvent e) {
        if (e.getAction() != Action.PHYSICAL) return;
        Block b = e.getClickedBlock();
        if (b == null || b.getType() != Material.STONE_PRESSURE_PLATE) return;
        Railgun r = byPlate.get(key(b.getWorld(), b.getX(), b.getY(), b.getZ()));
        if (r == null) return;

        long now = System.currentTimeMillis();
        long cooldownMs = getConfig().getLong("cooldown-ticks", 40) * 50L;
        Long last = lastFired.get(r.id());
        if (last != null && now - last < cooldownMs) return;
        lastFired.put(r.id(), now);
        fire(r);
    }

    /** Right-click the cushion to sit on it. */
    @EventHandler
    public void onSit(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Entity clicked = e.getRightClicked();
        if (!(clicked instanceof Interaction) || !clicked.getScoreboardTags().contains(T_CUSHION)) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        if (p.isInsideVehicle()) return;

        Location l = clicked.getLocation().add(0, 0.4 + getConfig().getDouble("seat-y-offset", 0.4), 0);
        ArmorStand seat = l.getWorld().spawn(l, ArmorStand.class, a -> {
            a.setInvisible(true);
            a.setMarker(true);
            a.setSmall(true);
            a.setGravity(false);
            a.setInvulnerable(true);
            a.setPersistent(false);
            a.addScoreboardTag(T_SEAT);
        });
        seat.addPassenger(p);
    }

    /** Sneaking off the cushion drops the player straight down onto the plate. */
    @EventHandler
    public void onDismount(EntityDismountEvent e) {
        if (!(e.getDismounted() instanceof ArmorStand a) || !a.getScoreboardTags().contains(T_SEAT)) return;
        Entity who = e.getEntity();
        Location c = a.getLocation().clone();
        c.setYaw(who.getLocation().getYaw());
        c.setPitch(who.getLocation().getPitch());
        getServer().getScheduler().runTask(this, () -> {
            a.remove();
            if (who.isValid()) who.teleport(c);
        });
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (getConfig().getBoolean("protect-blocks", true) && e.getEntity().getScoreboardTags().contains(T_PROJ)) {
            e.blockList().clear();
        }
    }

    // ---------- command ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("Players only."));
            return true;
        }
        if (!p.hasPermission("vexrailgun.use")) {
            p.sendMessage(Component.text("No permission.", NamedTextColor.RED));
            return true;
        }
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        switch (sub) {
            case "remove" -> removeNearest(p);
            case "undo" -> undoPaste(p);
            case "simple" -> spawnRailgun(p);
            default -> {
                File f = new File(getDataFolder(), getConfig().getString("schematic-file", "railgun.schem"));
                if (f.isFile()) {
                    pasteSchematic(p, f);
                } else {
                    spawnRailgun(p);
                    p.sendMessage(Component.text("Tip: put your .schem at plugins/VexRailgun/" + f.getName()
                            + " and /spawnrailgun will paste that instead.", NamedTextColor.GRAY));
                }
            }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 ? List.of("remove", "undo", "simple") : List.of();
    }
}
