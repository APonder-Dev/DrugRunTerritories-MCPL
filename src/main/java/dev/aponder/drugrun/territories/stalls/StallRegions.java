/*
 * DrugRunTerritories - Copyright (c) Anthony Ponder / APonder.dev
 */
package dev.aponder.drugrun.territories.stalls;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;

/** WorldGuard access for stalls. Only loaded when WorldGuard is installed. */
final class StallRegions {

    private Optional<ProtectedRegion> region(World world, String id) {
        RegionManager rm = WorldGuard.getInstance().getPlatform().getRegionContainer().get(BukkitAdapter.adapt(world));
        return rm == null ? Optional.empty() : Optional.ofNullable(rm.getRegion(id));
    }

    boolean exists(World world, String id) {
        return region(world, id).isPresent();
    }

    void setRenter(World world, String id, UUID renter) {
        region(world, id).ifPresent(r -> {
            r.getMembers().removeAll();
            if (renter != null) r.getMembers().addPlayer(renter);
        });
    }

    /** The stall region at the location, among the given ids. */
    Optional<String> at(Location l, java.util.Set<String> ids) {
        for (String id : ids) {
            Optional<ProtectedRegion> r = region(l.getWorld(), id);
            if (r.isPresent() && r.get().contains(l.getBlockX(), l.getBlockY(), l.getBlockZ())) return Optional.of(id);
        }
        return Optional.empty();
    }

    /** Container blocks inside the region's bounding box. */
    List<Block> containers(World world, String id) {
        List<Block> out = new ArrayList<>();
        Optional<ProtectedRegion> r = region(world, id);
        if (r.isEmpty()) return out;
        BlockVector3 min = r.get().getMinimumPoint();
        BlockVector3 max = r.get().getMaximumPoint();
        long volume = (long) (max.getBlockX() - min.getBlockX() + 1) * (max.getBlockY() - min.getBlockY() + 1) * (max.getBlockZ() - min.getBlockZ() + 1);
        if (volume > 20_000) return out; // not a stall
        for (int x = min.getBlockX(); x <= max.getBlockX(); x++) {
            for (int y = min.getBlockY(); y <= max.getBlockY(); y++) {
                for (int z = min.getBlockZ(); z <= max.getBlockZ(); z++) {
                    if (!r.get().contains(x, y, z)) continue;
                    Block b = world.getBlockAt(x, y, z);
                    if (b.getState() instanceof Container) out.add(b);
                }
            }
        }
        return out;
    }
}
