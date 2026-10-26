package dev.pvpsmp;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** /spawn, /home, /tpa, /tpahere: storage, warmup, cooldown, requests. Storage: teleports.yml */
public final class TeleportManager implements Listener {
    public record Request(UUID from, boolean here, long expiry) {}

    private final PvPSMPPlugin plugin;
    private final File file;
    private final YamlConfiguration y;
    private final Map<UUID, BukkitTask> warmups = new HashMap<>();
    private final Map<UUID, Long> cooldownEnd = new HashMap<>();
    private final Map<UUID, Request> requests = new HashMap<>();   // keyed by the player who must accept

    public TeleportManager(PvPSMPPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "teleports.yml");
        this.y = YamlConfiguration.loadConfiguration(file);
    }

    // ------------------------------------------------------------ storage
    private void save() {
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save teleports.yml: " + e.getMessage());
        }
    }

    private void write(String path, Location l) {
        y.set(path + ".world", l.getWorld().getName());
        y.set(path + ".x", l.getX());
        y.set(path + ".y", l.getY());
        y.set(path + ".z", l.getZ());
        y.set(path + ".yaw", (double) l.getYaw());
        y.set(path + ".pitch", (double) l.getPitch());
    }

    private Location read(ConfigurationSection s) {
        if (s == null) return null;
        World w = Bukkit.getWorld(s.getString("world", ""));
        if (w == null) return null;
        return new Location(w, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
    }

    public Location spawn() {
        Location l = read(y.getConfigurationSection("spawn"));
        return l != null ? l : Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    public void setSpawn(Location l) { write("spawn", l); save(); }

    public Set<String> homeNames(UUID id) {
        ConfigurationSection s = y.getConfigurationSection("homes." + id);
        return s == null ? new TreeSet<>() : new TreeSet<>(s.getKeys(false));
    }

    public Location home(UUID id, String name) { return read(y.getConfigurationSection("homes." + id + "." + name)); }

    public void setHome(UUID id, String name, Location l) { write("homes." + id + "." + name, l); save(); }

    public boolean delHome(UUID id, String name) {
        if (!y.contains("homes." + id + "." + name)) return false;
        y.set("homes." + id + "." + name, null);
        save();
        return true;
    }

    public static String cleanName(String s) {
        String n = s.toLowerCase().replaceAll("[^a-z0-9_-]", "");
        if (n.length() > 16) n = n.substring(0, 16);
        return n.isEmpty() ? "home" : n;
    }

    // ------------------------------------------------------------ import from another home plugin
    private void scan(ConfigurationSection sec, String path, Map<String, Location> out) {
        for (String key : sec.getKeys(false)) {
            Object o = sec.get(key);
            String p = path.isEmpty() ? key : path + "." + key;
            if (o instanceof Location l) {
                out.put(p, l.getWorld() == null ? null : l);
            } else if (o instanceof ConfigurationSection sub) {
                if (sub.contains("world") && sub.contains("x") && sub.contains("y") && sub.contains("z")) out.put(p, read(sub));
                else scan(sub, p, out);
            }
        }
    }

    /** Imports homes from <plugins>/<folderName>/homes/<uuid>.yml. Never overwrites an existing home. */
    public String importHomes(String folderName) {
        File dir = new File(plugin.getDataFolder().getParentFile(), folderName + File.separator + "homes");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".yml"));
        if (files == null) return "Folder not found: plugins/" + folderName + "/homes";
        int imported = 0, existed = 0, noWorld = 0, players = 0, unreadable = 0;
        for (File f : files) {
            UUID id;
            try { id = UUID.fromString(f.getName().substring(0, f.getName().length() - 4)); }
            catch (IllegalArgumentException e) { continue; }   // e.g. converted.yml
            YamlConfiguration c = YamlConfiguration.loadConfiguration(f);
            Map<String, Location> found = new LinkedHashMap<>();
            if (c.contains("world") && c.contains("x") && c.contains("y") && c.contains("z")) found.put("home", read(c));
            else scan(c, "", found);
            if (found.isEmpty()) { if (f.length() > 0) unreadable++; continue; }
            boolean any = false;
            for (Map.Entry<String, Location> e : found.entrySet()) {
                if (e.getValue() == null) { noWorld++; continue; }
                String[] seg = e.getKey().split("\\.");
                String raw = seg[seg.length - 1];
                if (seg.length > 1 && List.of("location", "loc", "pos", "position").contains(raw.toLowerCase())) raw = seg[seg.length - 2];
                String name = cleanName(raw);
                if (homeNames(id).contains(name)) { existed++; continue; }
                write("homes." + id + "." + name, e.getValue());
                imported++;
                any = true;
            }
            if (any) players++;
        }
        save();
        return "Imported " + imported + " home(s) for " + players + " player(s). Skipped: " + existed
                + " already existed, " + noWorld + " in a missing world, " + unreadable + " file(s) not recognised.";
    }

    // ------------------------------------------------------------ teleporting
    private int warmupSeconds() { return plugin.getConfig().getInt("teleport.warmup-seconds", 5); }

    /** Teleport with warmup (cancelled by moving, taking damage or entering combat) and cooldown. */
    public void go(Player p, Location dest, String label) {
        UUID id = p.getUniqueId();
        if (plugin.combat().isTagged(p)) {
            p.sendMessage(Txt.c("You can't teleport while in combat.", NamedTextColor.RED));
            return;
        }
        boolean admin = p.hasPermission("pvpsmp.admin");
        long left = cooldownEnd.getOrDefault(id, 0L) - System.currentTimeMillis();
        if (!admin && left > 0) {
            p.sendMessage(Txt.c("Teleport cooldown: " + (left / 1000 + 1) + "s.", NamedTextColor.RED));
            return;
        }
        cancelWarmup(p, false);
        int warm = admin ? 0 : warmupSeconds();
        if (warm <= 0) { finish(p, dest, label); return; }

        Location start = p.getLocation();
        BukkitTask task = new BukkitRunnable() {
            int ticksLeft = warm * 4;     // runs every 5 ticks
            @Override public void run() {
                if (!p.isOnline()) { warmups.remove(id); cancel(); return; }
                if (plugin.combat().isTagged(p)) {
                    warmups.remove(id); cancel();
                    p.sendMessage(Txt.c("Teleport cancelled: you entered combat.", NamedTextColor.RED));
                    return;
                }
                Location now = p.getLocation();
                if (now.getWorld() != start.getWorld() || now.distanceSquared(start) > 0.64) {
                    warmups.remove(id); cancel();
                    p.sendMessage(Txt.c("Teleport cancelled: you moved.", NamedTextColor.RED));
                    return;
                }
                if (ticksLeft % 4 == 0)
                    p.sendActionBar(Txt.c("Teleporting to " + label + " in " + (ticksLeft / 4) + "s... don't move!", NamedTextColor.YELLOW));
                if (--ticksLeft <= 0) {
                    warmups.remove(id); cancel();
                    finish(p, dest, label);
                }
            }
        }.runTaskTimer(plugin, 0L, 5L);
        warmups.put(id, task);
    }

    private void finish(Player p, Location dest, String label) {
        p.teleport(dest);
        cooldownEnd.put(p.getUniqueId(), System.currentTimeMillis() + plugin.getConfig().getInt("teleport.cooldown-seconds", 30) * 1000L);
        p.sendMessage(Txt.c("Teleported to " + label + ".", NamedTextColor.GREEN));
    }

    private void cancelWarmup(Player p, boolean tell) {
        BukkitTask t = warmups.remove(p.getUniqueId());
        if (t != null) {
            t.cancel();
            if (tell) p.sendMessage(Txt.c("Teleport cancelled.", NamedTextColor.RED));
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && e.getFinalDamage() > 0) cancelWarmup(p, true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        cancelWarmup(e.getPlayer(), false);
        requests.remove(id);
        requests.values().removeIf(r -> r.from().equals(id));
    }

    // ------------------------------------------------------------ tpa
    public void request(Player from, Player to, boolean here) {
        if (from.equals(to)) { from.sendMessage(Txt.c("You can't teleport to yourself.", NamedTextColor.RED)); return; }
        if (plugin.combat().isTagged(from)) {
            from.sendMessage(Txt.c("You can't teleport while in combat.", NamedTextColor.RED));
            return;
        }
        long expire = plugin.getConfig().getInt("teleport.request-expire-seconds", 60) * 1000L;
        requests.put(to.getUniqueId(), new Request(from.getUniqueId(), here, System.currentTimeMillis() + expire));
        from.sendMessage(Txt.c("Teleport request sent to " + to.getName() + ".", NamedTextColor.GREEN));
        Component msg = Component.text(from.getName() + (here ? " wants YOU to teleport to them. " : " wants to teleport to you. "), NamedTextColor.GOLD)
                .append(Component.text("[ACCEPT] ", NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/tpaccept")))
                .append(Component.text("[DENY]", NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/tpdeny")));
        to.sendMessage(msg);
    }

    private Request take(Player target) {
        Request r = requests.remove(target.getUniqueId());
        if (r == null || r.expiry() < System.currentTimeMillis()) {
            target.sendMessage(Txt.c("You have no pending teleport request.", NamedTextColor.RED));
            return null;
        }
        return r;
    }

    public void accept(Player target) {
        Request r = take(target);
        if (r == null) return;
        Player from = Bukkit.getPlayer(r.from());
        if (from == null) { target.sendMessage(Txt.c("That player is offline.", NamedTextColor.RED)); return; }
        target.sendMessage(Txt.c("Request accepted.", NamedTextColor.GREEN));
        from.sendMessage(Txt.c(target.getName() + " accepted your request.", NamedTextColor.GREEN));
        if (r.here()) go(target, from.getLocation(), from.getName());
        else go(from, target.getLocation(), target.getName());
    }

    public void deny(Player target) {
        Request r = take(target);
        if (r == null) return;
        target.sendMessage(Txt.c("Request denied.", NamedTextColor.YELLOW));
        Player from = Bukkit.getPlayer(r.from());
        if (from != null) from.sendMessage(Txt.c(target.getName() + " denied your request.", NamedTextColor.RED));
    }

    public void cancelRequests(Player from) {
        boolean removed = requests.values().removeIf(r -> r.from().equals(from.getUniqueId()));
        from.sendMessage(Txt.c(removed ? "Your request was cancelled." : "You have no outgoing request.", NamedTextColor.YELLOW));
    }
}
