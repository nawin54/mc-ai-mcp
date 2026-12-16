package mcai.paper;

import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import mcai.common.WorldOps;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.EulerAngle;

/** Data-plane block writer. Physics updates are off by default for TPS safety. */
public final class PaperWorldWriter implements WorldOps {
    private final World world;
    /** Display entities exist on 1.19.4+ servers; probed once so legacy jars stay usable. */
    private static final boolean DISPLAY = probeDisplay();

    public PaperWorldWriter(World world) {
        this.world = world;
    }

    private static boolean probeDisplay() {
        try {
            Class.forName("org.bukkit.entity.Display");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public World world() {
        return world;
    }

    public boolean setBlock(int x, int y, int z, String blockId) {
        Material material = Material.matchMaterial(blockId);
        if (material == null || !material.isBlock()) return false;
        world.getBlockAt(x, y, z).setBlockData(material.createBlockData(), needsNeighborUpdate(blockId));
        return true;
    }

    @Override
    public boolean supportsBlockStates() {
        return true;
    }

    @Override
    public boolean supportsEntityDecor() {
        return DISPLAY;
    }

    /** Parsed BlockData plus how many requested state keys were dropped. */
    private record ParsedBlock(BlockData data, int ignored) {}

    /** Parses "id[key=value,...]" while dropping property pairs Bukkit rejects. */
    private static ParsedBlock parseBlockData(String blockId, Map<String, String> states) {
        Material material = Material.matchMaterial(blockId);
        if (material == null || !material.isBlock()) return null;
        if (states == null || states.isEmpty()) return new ParsedBlock(material.createBlockData(), 0);
        String valid = "";
        int kept = 0;
        for (Map.Entry<String, String> e : states.entrySet()) {
            String pair = e.getKey().toLowerCase(Locale.ROOT) + "=" + e.getValue().toLowerCase(Locale.ROOT);
            String candidate = blockId + "[" + (valid.isEmpty() ? pair : valid + "," + pair) + "]";
            try {
                Bukkit.createBlockData(candidate);
                valid = valid.isEmpty() ? pair : valid + "," + pair;
                kept++;
            } catch (IllegalArgumentException ignored) {
                // unknown key or invalid value for this block; drop the pair
            }
        }
        try {
            BlockData data = valid.isEmpty() ? material.createBlockData() : Bukkit.createBlockData(blockId + "[" + valid + "]");
            return new ParsedBlock(data, states.size() - kept);
        } catch (IllegalArgumentException e) {
            return new ParsedBlock(material.createBlockData(), states.size());
        }
    }

    @Override
    public BlockWrite setBlockWithStates(int x, int y, int z, String blockId, Map<String, String> states) {
        ParsedBlock parsed = parseBlockData(blockId, states);
        if (parsed == null) return BlockWrite.of(false);
        world.getBlockAt(x, y, z).setBlockData(parsed.data(),
            needsNeighborUpdate(blockId) && (states == null || states.isEmpty()));
        return new BlockWrite(true, parsed.ignored());
    }

    @Override
    public BlockWrite fillBoxWithStates(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                        String blockId, Map<String, String> states) {
        ParsedBlock parsed = parseBlockData(blockId, states);
        if (parsed == null) return BlockWrite.of(false);
        int placed = 0;
        boolean physics = needsNeighborUpdate(blockId) && (states == null || states.isEmpty());
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.getBlockAt(x, y, z).setBlockData(parsed.data(), physics);
                    placed++;
                }
            }
        }
        return new BlockWrite(placed > 0, parsed.ignored());
    }

    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        Material material = Material.matchMaterial(blockId);
        if (material == null || !material.isBlock()) return 0;
        BlockData data = material.createBlockData();
        boolean physics = needsNeighborUpdate(blockId);
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.getBlockAt(x, y, z).setBlockData(data, physics);
                    placed++;
                }
            }
        }
        return placed;
    }

    public String blockAt(int x, int y, int z) {
        return world.getBlockAt(x, y, z).getType().getKey().toString();
    }

    /** Full block string with state properties, e.g. "minecraft:oak_stairs[facing=east]". */
    public String blockStringAt(int x, int y, int z) {
        return world.getBlockAt(x, y, z).getBlockData().getAsString();
    }

    @Override
    public String blockStateAt(int x, int y, int z) {
        return blockStringAt(x, y, z);
    }

    private static boolean needsNeighborUpdate(String blockId) {
        String id = blockId.toLowerCase(Locale.ROOT);
        return id.endsWith("_wall") || id.endsWith("_fence") || id.endsWith("_fence_gate")
            || id.endsWith("_pane") || id.endsWith("_bars");
    }

    /** Base36 height grid (top non-air block), row-major over (dz, dx). */
    private static String height36(int y) {
        String s = Integer.toString(Math.max(0, y), 36);
        return s.length() == 1 ? "0" + s : s;
    }

    public List<String> heightmap(int minX, int minZ, int dx, int dz, int maxY) {
        List<String> lines = new ArrayList<>(dz);
        for (int z = 0; z < dz; z++) {
            StringBuilder line = new StringBuilder(dx);
            for (int x = 0; x < dx; x++) {
                int height = 0;
                for (int y = maxY; y >= -64; y--) {
                    if (world.getBlockAt(minX + x, y, minZ + z).getType() != Material.AIR) {
                        height = y;
                        break;
                    }
                }
                line.append(height36(height));
            }
            lines.add(line.toString());
        }
        return lines;
    }

    public byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz) {
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    String id = blockStringAt(minX + x, minY + y, minZ + z);
                    sb.append(minX + x).append(',').append(minY + y).append(',').append(minZ + z)
                        .append('=').append(id).append('\n');
                }
            }
        }
        return sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public byte[] snapshotCell(int x, int y, int z) {
        return (x + "," + y + "," + z + "=" + blockStringAt(x, y, z) + "\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, java.nio.charset.StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String[] xyz = line.substring(0, eq).split(",");
            if (xyz.length != 3) continue;
            int x = Integer.parseInt(xyz[0]);
            int y = Integer.parseInt(xyz[1]);
            int z = Integer.parseInt(xyz[2]);
            String value = line.substring(eq + 1);
            int br = value.indexOf('[');
            if (br > 0) {
                try {
                    world.getBlockAt(x, y, z).setBlockData(Bukkit.createBlockData(value), false);
                    continue;
                } catch (IllegalArgumentException ignored) {
                    value = value.substring(0, br);
                }
            }
            setBlock(x, y, z, value);
        }
    }

    @Override
    public String spawnEntity(String opType, int x, int y, int z, JsonNode spec) {
        try {
            switch (opType) {
                case "spawn_armor_stand":
                    return spawnArmorStand(x, y, z, spec);
                case "spawn_item_frame":
                    return spawnItemFrame(x, y, z, spec);
                case "summon_mob":
                    return summonMob(x, y, z, spec);
                case "spawn_display":
                    return spawnDisplay(x, y, z, spec);
                default:
                    return null;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public boolean removeEntity(String ref) {
        UUID id;
        try {
            id = UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            return false;
        }
        for (Entity entity : world.getEntities()) {
            if (entity.getUniqueId().equals(id)) {
                entity.remove();
                return true;
            }
        }
        return false;
    }

    private String spawnArmorStand(int x, int y, int z, JsonNode spec) {
        Location loc = new Location(world, x + 0.5, y, z + 0.5, (float) spec.path("rotation").asInt(0), 0);
        ArmorStand stand = world.spawn(loc, ArmorStand.class);
        stand.setSmall(spec.path("small").asBoolean(false));
        stand.setInvisible(spec.path("invisible").asBoolean(false));
        stand.setArms(spec.path("arms").asBoolean(false));
        String held = spec.path("held_item").asText("");
        if (!held.isEmpty()) {
            Material m = Material.matchMaterial(held);
            if (m != null) stand.getEquipment().setItemInMainHand(new ItemStack(m));
        }
        applyPosePreset(stand, spec.path("pose").asText("standing"));
        return stand.getUniqueId().toString();
    }

    private static void applyPosePreset(ArmorStand stand, String preset) {
        switch (preset) {
            case "sitting" -> {
                stand.setLeftLegPose(new EulerAngle(Math.toRadians(-90), 0, 0));
                stand.setRightLegPose(new EulerAngle(Math.toRadians(-90), 0, 0));
                stand.setLeftArmPose(new EulerAngle(Math.toRadians(-12), 0, 0));
                stand.setRightArmPose(new EulerAngle(Math.toRadians(-12), 0, 0));
            }
            case "salute" -> {
                stand.setRightArmPose(new EulerAngle(Math.toRadians(-165), 0, Math.toRadians(-10)));
                stand.setHeadPose(new EulerAngle(0, 0, Math.toRadians(10)));
            }
            case "sleeping" -> {
                stand.setHeadPose(new EulerAngle(0, 0, Math.toRadians(75)));
                stand.setLeftArmPose(new EulerAngle(0, 0, Math.toRadians(80)));
                stand.setRightArmPose(new EulerAngle(0, 0, Math.toRadians(-80)));
                stand.setLeftLegPose(new EulerAngle(0, 0, Math.toRadians(5)));
                stand.setRightLegPose(new EulerAngle(0, 0, Math.toRadians(-5)));
            }
            case "reading" -> {
                stand.setHeadPose(new EulerAngle(Math.toRadians(25), 0, 0));
                stand.setLeftArmPose(new EulerAngle(Math.toRadians(-70), 0, Math.toRadians(10)));
                stand.setRightArmPose(new EulerAngle(Math.toRadians(-70), 0, Math.toRadians(-10)));
            }
            default -> {
                // "standing": keep the default zero pose
            }
        }
    }

    private String spawnItemFrame(int x, int y, int z, JsonNode spec) {
        Location loc = new Location(world, x + 0.5, y + 0.5, z + 0.5);
        ItemFrame frame = world.spawn(loc, ItemFrame.class);
        BlockFace face = switch (spec.path("facing").asText("north")) {
            case "south" -> BlockFace.SOUTH;
            case "east" -> BlockFace.EAST;
            case "west" -> BlockFace.WEST;
            case "up" -> BlockFace.UP;
            case "down" -> BlockFace.DOWN;
            default -> BlockFace.NORTH;
        };
        frame.setFacingDirection(face, true);
        String itemId = spec.path("item").asText("");
        if (!itemId.isEmpty()) {
            Material m = Material.matchMaterial(itemId);
            if (m != null) {
                ItemStack stack = new ItemStack(m);
                try {
                    ItemFrame.class.getMethod("setItem", ItemStack.class, boolean.class).invoke(frame, stack, false);
                } catch (ReflectiveOperationException e) {
                    frame.setItem(stack);
                }
            }
        }
        return frame.getUniqueId().toString();
    }

    private String summonMob(int x, int y, int z, JsonNode spec) {
        EntityType type = resolveEntityType(spec.path("type").asText(""));
        if (type == null) return null;
        Location loc = new Location(world, x + 0.5, y, z + 0.5);
        Entity entity = spawnByType(loc, type);
        if (entity == null) entity = spawnByClass(loc, type);
        if (entity == null) return null;
        String name = spec.path("name").asText("");
        if (!name.isEmpty()) {
            try {
                applyCustomName(entity, name);
            } catch (RuntimeException | LinkageError ignored) {
                // the name is cosmetic; a naming failure must not fail the spawn
            }
        }
        return entity.getUniqueId().toString();
    }

    /**
     * World/RegionAccessor#spawnEntity(Location, EntityType) via reflection: the
     * method moved to RegionAccessor in 1.17+ and EntityType became a registry
     * interface on 1.21.3+, so a direct call breaks across server versions.
     */
    private Entity spawnByType(Location loc, EntityType type) {
        try {
            Method m = world.getClass().getMethod("spawnEntity", Location.class, EntityType.class);
            Object spawned = m.invoke(world, loc, type);
            return spawned instanceof Entity entity ? entity : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Class-based spawn fallback for servers without spawnEntity(Location, EntityType). */
    private Entity spawnByClass(Location loc, EntityType type) {
        try {
            Method classGetter = EntityType.class.getMethod("getEntityClass");
            Object cls = classGetter.invoke(type);
            if (!(cls instanceof Class<?> entityClass)) return null;
            Method m = world.getClass().getMethod("spawn", Location.class, Class.class);
            Object spawned = m.invoke(world, loc, entityClass);
            return spawned instanceof Entity entity ? entity : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static void applyCustomName(Entity entity, String name) {
        entity.setCustomNameVisible(true);
        try {
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            Object component = componentClass.getMethod("text", String.class).invoke(null, name);
            entity.getClass().getMethod("customName", componentClass).invoke(entity, component);
            return;
        } catch (ReflectiveOperationException ignored) {
            // fall through to the legacy String setter
        }
        try {
            entity.getClass().getMethod("setCustomName", String.class).invoke(entity, name);
        } catch (ReflectiveOperationException ignored) {
            entity.setCustomName(name);
        }
    }

    /** Namespaced id ("minecraft:pig" or "pig") to EntityType across the 1.16-1.21 registry eras. */
    private static EntityType resolveEntityType(String typeId) {
        if (typeId == null || typeId.isEmpty()) return null;
        String path = (typeId.contains(":") ? typeId.substring(typeId.indexOf(':') + 1) : typeId)
            .toLowerCase(Locale.ROOT);
        if (path.isEmpty()) return null;
        String constant = path.toUpperCase(Locale.ROOT).replace('-', '_').replace('.', '_');
        try {
            Object field = EntityType.class.getField(constant).get(null);
            if (field instanceof EntityType type) return type;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // 1.21.3+ keeps constants in the registry instead of fields
        }
        return registryEntityType(path);
    }

    /** Registry lookup by key, then a key scan for Registry builds without get(NamespacedKey). */
    private static EntityType registryEntityType(String path) {
        try {
            Class<?> registryClass = Class.forName("org.bukkit.Registry");
            Object registry = registryClass.getField("ENTITY_TYPE").get(null);
            Class<?> keyClass = Class.forName("org.bukkit.NamespacedKey");
            Object key = keyClass.getMethod("minecraft", String.class).invoke(null, path);
            Object result = registryClass.getMethod("get", keyClass).invoke(registry, key);
            if (result instanceof EntityType type) return type;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // registry shape differs between server versions; try the scan below
        }
        try {
            Class<?> registryClass = Class.forName("org.bukkit.Registry");
            Object registry = registryClass.getField("ENTITY_TYPE").get(null);
            if (registry instanceof Iterable<?> values) {
                Method keyGetter = EntityType.class.getMethod("getKey");
                for (Object value : values) {
                    if (!(value instanceof EntityType type)) continue;
                    Object key = keyGetter.invoke(type);
                    if (key != null && ("minecraft:" + path).equals(String.valueOf(key))) return type;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // no registry on this server
        }
        return null;
    }

    /** Display entities via reflection so legacy jars (no Display classes) still compile. */
    private String spawnDisplay(int x, int y, int z, JsonNode spec) throws ReflectiveOperationException {
        String kind = spec.path("kind").asText("");
        String clsName = switch (kind) {
            case "item" -> "org.bukkit.entity.ItemDisplay";
            case "block" -> "org.bukkit.entity.BlockDisplay";
            case "text" -> "org.bukkit.entity.TextDisplay";
            default -> null;
        };
        if (clsName == null) return null;
        Class<?> displayClass = Class.forName(clsName);
        @SuppressWarnings({"unchecked", "rawtypes"})
        Entity entity = world.spawn(new Location(world, x + 0.5, y + 0.5, z + 0.5,
            (float) spec.path("rotation").asInt(0), 0), (Class) displayClass);
        if ("item".equals(kind)) {
            Material m = Material.matchMaterial(spec.path("item").asText(""));
            if (m == null) {
                entity.remove();
                return null;
            }
            displayClass.getMethod("setItemStack", ItemStack.class).invoke(entity, new ItemStack(m));
        } else if ("block".equals(kind)) {
            String blockId = spec.path("block").asText("");
            Material m = Material.matchMaterial(blockId);
            if (m == null || !m.isBlock()) {
                entity.remove();
                return null;
            }
            displayClass.getMethod("setBlock", BlockData.class).invoke(entity, m.createBlockData());
        } else {
            String text = spec.path("text").asText("");
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            Object component = componentClass.getMethod("text", String.class).invoke(null, text);
            displayClass.getMethod("setText", componentClass).invoke(entity, component);
        }
        String billboard = spec.path("billboard").asText("");
        if (!billboard.isEmpty()) {
            Class<?> billboardClass = Class.forName("org.bukkit.entity.Display$Billboard");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object mode = Enum.valueOf((Class) billboardClass, billboard.toUpperCase(Locale.ROOT));
            Class.forName("org.bukkit.entity.Display").getMethod("setBillboard", billboardClass).invoke(entity, mode);
        }
        double scale = spec.path("scale").asDouble(0);
        if (scale > 0) applyScale(entity, scale);
        return entity.getUniqueId().toString();
    }

    private static void applyScale(Entity entity, double scale) throws ReflectiveOperationException {
        Class<?> vectorClass = Class.forName("org.joml.Vector3f");
        Class<?> angleClass = Class.forName("org.joml.AxisAngle4f");
        Class<?> transformClass = Class.forName("org.bukkit.util.Transformation");
        Object zeroAngle = angleClass.getConstructor(float.class, float.class, float.class, float.class)
            .newInstance(0f, 0f, 0f, 1f);
        Object scaleVec = vectorClass.getConstructor(float.class, float.class, float.class)
            .newInstance((float) scale, (float) scale, (float) scale);
        Object zeroVec = vectorClass.getConstructor(float.class, float.class, float.class).newInstance(0f, 0f, 0f);
        Constructor<?> ctor = null;
        for (Constructor<?> c : transformClass.getConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length >= 4 && p[0].equals(vectorClass) && p[1].equals(angleClass)
                && p[2].equals(vectorClass) && p[3].equals(angleClass)) {
                ctor = c;
                break;
            }
        }
        if (ctor == null) throw new NoSuchMethodException("Transformation constructor");
        Object[] args = new Object[ctor.getParameterCount()];
        args[0] = zeroVec;
        args[1] = zeroAngle;
        args[2] = scaleVec;
        args[3] = zeroAngle;
        for (int i = 4; i < args.length; i++) {
            Class<?> t = ctor.getParameterTypes()[i];
            args[i] = t == float.class ? 0f : t == double.class ? 0d : t == boolean.class ? false : (t == int.class ? 0 : null);
        }
        Object transform = ctor.newInstance(args);
        Class<?> displayClass = Class.forName("org.bukkit.entity.Display");
        displayClass.getMethod("setTransformation", transformClass).invoke(entity, transform);
    }
}
