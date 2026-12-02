package com.advancedbank.npc;

import com.advancedbank.LGBankPlugin;
import com.advancedbank.bank.Result;
import com.advancedbank.config.ConfigManager;
import com.advancedbank.model.CashierNpc;
import com.advancedbank.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Cashier NPCs are native Mannequin entities (Minecraft 1.21.9+): they look like real players, take a
 * skin by username, need no resource pack and no Citizens dependency. Locations persist in npcs.yml and
 * the entities are re-created automatically if they are missing after a restart.
 */
public final class NpcManager {

    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern SKIN = Pattern.compile("[A-Za-z0-9_.]{1,16}");
    private static final Set<String> POSES = Set.of("standing", "crouching", "sleeping", "swimming", "fall_flying");
    private static final Set<String> LAYERS = Set.of("cape", "jacket", "left_sleeve", "right_sleeve",
            "left_pants_leg", "right_pants_leg", "hat");

    private final LGBankPlugin plugin;
    private final NamespacedKey key;
    private final Map<String, CashierNpc> npcs = new LinkedHashMap<>();

    public NpcManager(LGBankPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "cashier_npc");
    }

    private ConfigManager cfg() {
        return plugin.cfg();
    }

    // ------------------------------------------------------------------ persistence

    public void load() throws IOException {
        YamlConfiguration y = plugin.storage().loadYaml(plugin.storage().npcsFile());
        ConfigurationSection sec = y.getConfigurationSection("npcs");
        if (sec == null) {
            return;
        }
        for (String id : sec.getKeys(false)) {
            ConfigurationSection s = sec.getConfigurationSection(id);
            if (s == null || s.getString("world") == null) {
                continue;
            }
            CashierNpc npc = new CashierNpc(id, s.getString("name", cfg().string("npc.default-name", "Bank Cashier")),
                    s.getString("skin", cfg().string("npc.default-skin", "Notch")), s.getString("world"),
                    s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                    (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
            String uuid = s.getString("entity");
            if (uuid != null) {
                try {
                    npc.entityUuid = UUID.fromString(uuid);
                } catch (IllegalArgumentException ignored) {
                    // will be re-resolved
                }
            }
            npcs.put(id, npc);
        }
    }

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.createSection("npcs");
        for (CashierNpc n : npcs.values()) {
            String p = "npcs." + n.id + ".";
            y.set(p + "name", n.name);
            y.set(p + "skin", n.skin);
            y.set(p + "world", n.world);
            y.set(p + "x", n.x);
            y.set(p + "y", n.y);
            y.set(p + "z", n.z);
            y.set(p + "yaw", (double) n.yaw);
            y.set(p + "pitch", (double) n.pitch);
            y.set(p + "entity", n.entityUuid == null ? null : n.entityUuid.toString());
        }
        String data = y.saveToString();
        plugin.storage().run(() -> {
            try {
                plugin.storage().writeAtomic(plugin.storage().npcsFile(), data);
            } catch (IOException ex) {
                plugin.getLogger().log(Level.SEVERE, "Could not save npcs.yml", ex);
            }
        });
    }

    public Collection<CashierNpc> list() {
        return new ArrayList<>(npcs.values());
    }

    // ------------------------------------------------------------------ entity lookup

    public String npcId(Entity e) {
        return e.getPersistentDataContainer().get(key, PersistentDataType.STRING);
    }

    private Entity findEntity(CashierNpc npc) {
        if (npc.entityUuid != null) {
            Entity e = Bukkit.getEntity(npc.entityUuid);
            if (e != null && e.isValid()) {
                return e;
            }
        }
        World w = Bukkit.getWorld(npc.world);
        if (w == null) {
            return null;
        }
        Chunk chunk = npc.location(w).getChunk();
        for (Entity e : chunk.getEntities()) {
            if (npc.id.equals(npcId(e))) {
                return e;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ spawning

    /** Re-creates missing cashiers after startup. */
    public void spawnAll() {
        for (CashierNpc npc : new ArrayList<>(npcs.values())) {
            World w = Bukkit.getWorld(npc.world);
            if (w == null) {
                plugin.getLogger().warning("World '" + npc.world + "' of cashier '" + npc.id + "' is not loaded.");
                continue;
            }
            w.getChunkAtAsync(npc.location(w)).thenAccept(chunk ->
                    Bukkit.getScheduler().runTask(plugin, () -> ensureInChunk(npc, chunk)));
        }
    }

    private void ensureInChunk(CashierNpc npc, Chunk chunk) {
        if (!npcs.containsKey(npc.id)) {
            return;
        }
        Entity found = null;
        for (Entity e : chunk.getEntities()) {
            if (npc.id.equals(npcId(e))) {
                if (found == null) {
                    found = e;
                } else {
                    e.remove();
                }
            }
        }
        if (found == null) {
            found = createEntity(npc);
            if (found == null) {
                return;
            }
        } else {
            npc.entityUuid = found.getUniqueId();
            apply(found, npc);
        }
        save();
    }

    private Entity createEntity(CashierNpc npc) {
        World w = Bukkit.getWorld(npc.world);
        if (w == null) {
            return null;
        }
        EntityType type;
        try {
            type = EntityType.valueOf("MANNEQUIN");
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().severe("This server has no Mannequin entity (Minecraft 1.21.9+ required) - cashiers cannot spawn.");
            return null;
        }
        Entity e = w.spawnEntity(npc.location(w), type);
        npc.entityUuid = e.getUniqueId();
        apply(e, npc);
        return e;
    }

    public Result spawn(Location loc, String requestedId) {
        String id = requestedId;
        if (id == null) {
            int n = 1;
            while (npcs.containsKey("cashier-" + n)) {
                n++;
            }
            id = "cashier-" + n;
        }
        if (!ID.matcher(id).matches()) {
            return Result.fail("npc-invalid-id");
        }
        if (npcs.containsKey(id)) {
            return Result.fail("npc-exists", "id", id);
        }
        try {
            EntityType.valueOf("MANNEQUIN");
        } catch (IllegalArgumentException ex) {
            return Result.fail("npc-unsupported");
        }
        World w = loc.getWorld();
        if (w == null) {
            return Result.fail("internal-error");
        }
        CashierNpc npc = new CashierNpc(id, cfg().string("npc.default-name", "&6&lBank Cashier"),
                cfg().string("npc.default-skin", "Notch"), w.getName(),
                loc.getX(), loc.getY(), loc.getZ(), loc.getYaw() + 180f, 0f);
        npcs.put(id, npc);
        if (createEntity(npc) == null) {
            npcs.remove(id);
            return Result.fail("npc-unsupported");
        }
        save();
        return Result.ok("npc-spawned", "id", id);
    }

    // ------------------------------------------------------------------ nearest cashier

    /** Tells the player where the single closest cashier in their world is (distance + direction). */
    public void tellNearest(Player p) {
        Location here = p.getLocation();
        CashierNpc best = null;
        double bestSq = Double.MAX_VALUE;
        for (CashierNpc n : npcs.values()) {
            if (!n.world.equals(p.getWorld().getName())) {
                continue;
            }
            double dx = n.x - here.getX();
            double dy = n.y - here.getY();
            double dz = n.z - here.getZ();
            double sq = dx * dx + dy * dy + dz * dz;
            if (sq < bestSq) {
                bestSq = sq;
                best = n;
            }
        }
        if (best == null) {
            cfg().send(p, "cashier-none-here");
            return;
        }
        double dx = best.x - here.getX();
        double dz = best.z - here.getZ();
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double rel = ((targetYaw - here.getYaw()) % 360.0 + 540.0) % 360.0 - 180.0;
        int idx = (((int) Math.round(rel / 45.0)) % 8 + 8) % 8;
        List<String> dirs = cfg().messageList("directions");
        String direction = idx < dirs.size() ? dirs.get(idx) : "?";
        p.setCompassTarget(best.location(p.getWorld()));
        cfg().send(p, "cashier-nearest", "name", best.name,
                "x", String.valueOf((int) Math.round(best.x)), "y", String.valueOf((int) Math.round(best.y)),
                "z", String.valueOf((int) Math.round(best.z)),
                "distance", String.valueOf((int) Math.round(Math.sqrt(bestSq))), "direction", direction);
    }

    // ------------------------------------------------------------------ appearance

    private void apply(Entity e, CashierNpc npc) {
        e.getPersistentDataContainer().set(key, PersistentDataType.STRING, npc.id);
        e.setPersistent(true);
        e.setInvulnerable(true);
        e.setSilent(true);
        e.customName(Text.c(npc.name));
        e.setCustomNameVisible(cfg().bool("npc.name-visible", true));
        if (e instanceof LivingEntity living) {
            living.setRemoveWhenFarAway(false);
        }
        applySkin(e, npc.skin);
        // Each tweak is its own command so one unsupported field can never block the skin.
        data(e, "{immovable:1b,Invulnerable:1b,Silent:1b}");
        data(e, "{hide_description:1b}");
        String pose = cfg().string("npc.pose", "standing").toLowerCase(Locale.ROOT);
        String hand = cfg().string("npc.main-hand", "right").toLowerCase(Locale.ROOT);
        data(e, "{pose:\"" + (POSES.contains(pose) ? pose : "standing") + "\",main_hand:\""
                + (hand.equals("left") ? "left" : "right") + "\"}");
        List<String> layers = new ArrayList<>();
        for (String l : cfg().stringList("npc.hidden-layers")) {
            if (LAYERS.contains(l.toLowerCase(Locale.ROOT))) {
                layers.add("\"" + l.toLowerCase(Locale.ROOT) + "\"");
            }
        }
        if (!layers.isEmpty()) {
            data(e, "{hidden_layers:[" + String.join(",", layers) + "]}");
        }
    }

    private void applySkin(Entity e, String skin) {
        if (SKIN.matcher(skin).matches()) {
            data(e, "{profile:\"" + skin + "\"}");
        }
    }

    private void data(Entity e, String nbt) {
        boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "data merge entity " + e.getUniqueId() + " " + nbt);
        plugin.debug("data merge " + nbt + " -> " + ok);
    }

    public void refreshAll() {
        for (CashierNpc npc : npcs.values()) {
            Entity e = findEntity(npc);
            if (e != null) {
                apply(e, npc);
            }
        }
    }

    public Result setSkin(String id, String skin) {
        CashierNpc npc = npcs.get(id);
        if (npc == null) {
            return Result.fail("npc-not-found", "id", id);
        }
        if (!SKIN.matcher(skin).matches()) {
            return Result.fail("npc-invalid-skin");
        }
        npc.skin = skin;
        Entity e = findEntity(npc);
        if (e != null) {
            applySkin(e, skin);
        }
        save();
        return Result.ok("npc-skin-set", "id", id, "skin", skin);
    }

    public Result rename(String id, String name) {
        CashierNpc npc = npcs.get(id);
        if (npc == null) {
            return Result.fail("npc-not-found", "id", id);
        }
        npc.name = name;
        Entity e = findEntity(npc);
        if (e != null) {
            e.customName(Text.c(name));
        }
        save();
        return Result.ok("npc-name-set", "id", id);
    }

    public Result remove(String id) {
        CashierNpc npc = npcs.remove(id);
        if (npc == null) {
            return Result.fail("npc-not-found", "id", id);
        }
        Entity e = findEntity(npc);
        if (e != null) {
            e.remove();
        }
        save();
        return Result.ok("npc-removed", "id", id);
    }

    // ------------------------------------------------------------------ chunk events

    /** Removes orphaned/duplicate cashier entities and adopts known ones when chunks load. */
    public void handleEntitiesLoad(List<Entity> entities) {
        for (Entity e : entities) {
            String id = npcId(e);
            if (id == null) {
                continue;
            }
            CashierNpc npc = npcs.get(id);
            if (npc == null) {
                e.remove();
            } else if (npc.entityUuid == null) {
                npc.entityUuid = e.getUniqueId();
            } else if (!npc.entityUuid.equals(e.getUniqueId())) {
                Entity other = Bukkit.getEntity(npc.entityUuid);
                if (other != null && other.isValid()) {
                    e.remove();
                } else {
                    npc.entityUuid = e.getUniqueId();
                }
            }
        }
    }
}