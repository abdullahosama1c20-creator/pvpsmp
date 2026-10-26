package dev.pvpsmp;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class TeleportCommands implements CommandExecutor, TabCompleter {
    public static final List<String> NAMES = List.of("spawn", "setspawn", "sethome", "home", "delhome", "homes",
            "tpa", "tpahere", "tpaccept", "tpdeny", "tpcancel");

    private final PvPSMPPlugin plugin;
    private final TeleportManager tm;

    public TeleportCommands(PvPSMPPlugin plugin) {
        this.plugin = plugin;
        this.tm = plugin.teleports();
    }

    private void err(Player p, String m) { p.sendMessage(Txt.c(m, NamedTextColor.RED)); }
    private void ok(Player p, String m) { p.sendMessage(Txt.c(m, NamedTextColor.GREEN)); }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
        switch (cmd.getName().toLowerCase()) {
            case "spawn" -> tm.go(p, tm.spawn(), "spawn");
            case "setspawn" -> {
                if (!p.hasPermission("pvpsmp.admin")) { err(p, "No permission."); return true; }
                tm.setSpawn(p.getLocation());
                ok(p, "Spawn set to your location.");
            }
            case "sethome" -> {
                String name = a.length > 0 ? TeleportManager.cleanName(a[0]) : "home";
                Set<String> homes = tm.homeNames(p.getUniqueId());
                int max = plugin.getConfig().getInt("teleport.max-homes", 3);
                if (!homes.contains(name) && homes.size() >= max && !p.hasPermission("pvpsmp.admin")) {
                    err(p, "You reached your home limit (" + max + "). Use /delhome <name> first.");
                    return true;
                }
                tm.setHome(p.getUniqueId(), name, p.getLocation());
                ok(p, "Home '" + name + "' set.");
            }
            case "home" -> {
                Set<String> homes = tm.homeNames(p.getUniqueId());
                if (homes.isEmpty()) { err(p, "You have no homes. Use /sethome."); return true; }
                String name = a.length > 0 ? TeleportManager.cleanName(a[0]) : (homes.contains("home") ? "home" : homes.iterator().next());
                Location l = tm.home(p.getUniqueId(), name);
                if (l == null) { err(p, "No home called '" + name + "'. Your homes: " + String.join(", ", homes)); return true; }
                tm.go(p, l, "home '" + name + "'");
            }
            case "delhome" -> {
                String name = a.length > 0 ? TeleportManager.cleanName(a[0]) : "home";
                if (tm.delHome(p.getUniqueId(), name)) ok(p, "Home '" + name + "' deleted.");
                else err(p, "No home called '" + name + "'.");
            }
            case "homes" -> {
                Set<String> homes = tm.homeNames(p.getUniqueId());
                p.sendMessage(Txt.c(homes.isEmpty() ? "You have no homes." : "Homes (" + homes.size() + "/"
                        + plugin.getConfig().getInt("teleport.max-homes", 3) + "): " + String.join(", ", homes), NamedTextColor.YELLOW));
            }
            case "tpa", "tpahere" -> {
                if (a.length < 1) { err(p, "Usage: /" + cmd.getName() + " <player>"); return true; }
                Player t = Bukkit.getPlayer(a[0]);
                if (t == null) { err(p, "Player not found."); return true; }
                tm.request(p, t, cmd.getName().equalsIgnoreCase("tpahere"));
            }
            case "tpaccept" -> tm.accept(p);
            case "tpdeny" -> tm.deny(p);
            case "tpcancel" -> tm.cancelRequests(p);
            default -> { }
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length != 1 || !(s instanceof Player p)) return out;
        switch (cmd.getName().toLowerCase()) {
            case "home", "delhome" -> out.addAll(tm.homeNames(p.getUniqueId()));
            case "tpa", "tpahere" -> Bukkit.getOnlinePlayers().forEach(x -> out.add(x.getName()));
            default -> { }
        }
        out.removeIf(x -> !x.toLowerCase().startsWith(a[0].toLowerCase()));
        return out;
    }
}
