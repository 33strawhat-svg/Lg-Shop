package com.advancedbank.model;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.UUID;

/** Persistent record of a cashier NPC. */
public final class CashierNpc {

    public final String id;
    public volatile String name;
    public volatile String skin;
    public final String world;
    public final double x, y, z;
    public final float yaw, pitch;
    public volatile UUID entityUuid;

    public CashierNpc(String id, String name, String skin, String world,
                      double x, double y, double z, float yaw, float pitch) {
        this.id = id;
        this.name = name;
        this.skin = skin;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
    }

    public Location location(World w) {
        return new Location(w, x, y, z, yaw, pitch);
    }
}