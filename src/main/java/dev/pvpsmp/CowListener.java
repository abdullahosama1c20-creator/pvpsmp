package dev.pvpsmp;

import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;

import java.util.concurrent.ThreadLocalRandom;

/** Every natural cow spawn brings extra cows with it (capped per area so it can't lag the server). */
public final class CowListener implements Listener {
    private final PvPSMPPlugin plugin;

    public CowListener(PvPSMPPlugin plugin) { this.plugin = plugin; }

    @EventHandler(ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (e.getEntityType() != EntityType.COW) return;
        CreatureSpawnEvent.SpawnReason r = e.getSpawnReason();
        if (r != CreatureSpawnEvent.SpawnReason.NATURAL && r != CreatureSpawnEvent.SpawnReason.CHUNK_GEN) return;
        int extra = plugin.getConfig().getInt("cows.extra-per-spawn", 3);
        if (extra <= 0) return;

        Location base = e.getLocation();
        World w = base.getWorld();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!w.isChunkLoaded(base.getBlockX() >> 4, base.getBlockZ() >> 4)) return;
            int cap = plugin.getConfig().getInt("cows.max-per-area", 25);
            int near = w.getNearbyEntities(base, 24, 24, 24, en -> en.getType() == EntityType.COW).size();
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            for (int i = 0; i < extra && near < cap; i++) {
                int x = base.getBlockX() + rnd.nextInt(-4, 5), z = base.getBlockZ() + rnd.nextInt(-4, 5);
                if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
                int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
                if (w.getBlockAt(x, y, z).getType() != Material.GRASS_BLOCK) continue;
                w.spawnEntity(new Location(w, x + 0.5, y + 1, z + 0.5), EntityType.COW, CreatureSpawnEvent.SpawnReason.CUSTOM);
                near++;
            }
        });
    }
}
