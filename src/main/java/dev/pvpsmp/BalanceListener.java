package dev.pvpsmp;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.WindCharge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Balance tools (all configurable under `balance:`):
 *  - mace damage cap, and elytra dive-bombs deal much less damage
 *  - firework boost + wind charge cooldowns
 *  - optional elytra master switch
 *  - "outnumbered" damage reduction: the more different players hit you within a few seconds, the less damage you take
 */
public final class BalanceListener implements Listener {
    private final PvPSMPPlugin plugin;
    private final Map<UUID, Long> glideEnd = new HashMap<>();
    private final Map<UUID, Map<UUID, Long>> attackers = new HashMap<>();

    public BalanceListener(PvPSMPPlugin plugin) { this.plugin = plugin; }

    private FileConfiguration cfg() { return plugin.getConfig(); }

    /** True while gliding and for a few seconds afterwards (used to stop elytra mace dive-bombs). */
    public boolean recentlyGlided(Player p) {
        if (p.isGliding()) return true;
        long ms = cfg().getInt("balance.mace.after-elytra-seconds", 4) * 1000L;
        return System.currentTimeMillis() - glideEnd.getOrDefault(p.getUniqueId(), 0L) < ms;
    }

    // ---------------------------------------------------------------- elytra
    @EventHandler(ignoreCancelled = true)
    public void onGlide(EntityToggleGlideEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (e.isGliding()) {
            if (!cfg().getBoolean("balance.elytra-enabled", true)) {
                e.setCancelled(true);
                p.sendActionBar(Txt.c("Elytra is disabled on this server.", NamedTextColor.RED));
            }
        } else {
            glideEnd.put(p.getUniqueId(), System.currentTimeMillis());
        }
    }

    @EventHandler
    public void onFirework(PlayerInteractEvent e) {
        if (!e.getAction().isRightClick() || e.getItem() == null || e.getItem().getType() != Material.FIREWORK_ROCKET) return;
        Player p = e.getPlayer();
        if (!p.isGliding()) return;
        int s = cfg().getInt("balance.firework-boost-cooldown-seconds", 6);
        if (s <= 0) return;
        if (p.hasCooldown(Material.FIREWORK_ROCKET)) { e.setCancelled(true); return; }
        Bukkit.getScheduler().runTask(plugin, () -> p.setCooldown(Material.FIREWORK_ROCKET, s * 20));
    }

    @EventHandler
    public void onLaunch(ProjectileLaunchEvent e) {
        if (e.getEntity() instanceof WindCharge && e.getEntity().getShooter() instanceof Player p) {
            int s = cfg().getInt("balance.wind-charge-cooldown-seconds", 5);
            if (s > 0) p.setCooldown(Material.WIND_CHARGE, s * 20);
        }
    }

    // ---------------------------------------------------------------- damage
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Player attacker = null;
        if (e.getDamager() instanceof Player p) attacker = p;
        else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player sp) attacker = sp;
        if (attacker == null) return;

        // 1) mace damage cap (applied AFTER the ability's multiplier)
        if (e.getDamager() instanceof Player ap && ap.getInventory().getItemInMainHand().getType() == Material.MACE) {
            double cap = cfg().getDouble("balance.mace.max-damage", 24);
            if (recentlyGlided(ap)) cap = Math.min(cap, cfg().getDouble("balance.mace.after-elytra-max-damage", 10));
            if (e.getDamage() > cap) e.setDamage(cap);
        }

        // 2) outnumbered protection (players only)
        if (e.getEntity() instanceof Player victim && !victim.equals(attacker)) {
            long now = System.currentTimeMillis();
            long window = cfg().getInt("balance.outnumbered.window-seconds", 8) * 1000L;
            Map<UUID, Long> m = attackers.computeIfAbsent(victim.getUniqueId(), k -> new HashMap<>());
            m.put(attacker.getUniqueId(), now);
            m.values().removeIf(t -> now - t > window);
            int extra = m.size() - 1;
            if (extra > 0) {
                double red = Math.min(cfg().getDouble("balance.outnumbered.max-reduction", 0.5),
                        cfg().getDouble("balance.outnumbered.reduction-per-extra-attacker", 0.12) * extra);
                if (red > 0) {
                    e.setDamage(e.getDamage() * (1.0 - red));
                    victim.sendActionBar(Txt.c("Outnumbered: -" + (int) Math.round(red * 100) + "% damage taken", NamedTextColor.GREEN));
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        attackers.remove(e.getPlayer().getUniqueId());
        glideEnd.remove(e.getPlayer().getUniqueId());
    }
}
