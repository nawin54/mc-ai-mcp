package mcai.fabric;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import mcai.common.WorldOps;
import mcai.core.control.DeepRead;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.EulerAngle;
import net.minecraft.world.LightType;
import net.minecraft.world.biome.Biome;

/**
 * Data-plane block writer for Fabric. Must be called from the server tick
 * thread; physics updates are off (flag 2) for TPS safety.
 */
public final class FabricWorldOps implements WorldOps {
    private final ServerWorld world;

    public FabricWorldOps(ServerWorld world) {
        this.world = world;
    }

    public boolean setBlock(int x, int y, int z, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return false;
        world.setBlockState(new BlockPos(x, y, z), state, needsNeighborUpdate(blockId) ? 3 : 2);
        return true;
    }

    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return 0;
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.setBlockState(new BlockPos(x, y, z), state, needsNeighborUpdate(blockId) ? 3 : 2);
                    placed++;
                }
            }
        }
        return placed;
    }

    public String blockAt(int x, int y, int z) {
        return Registries.BLOCK.getId(world.getBlockState(new BlockPos(x, y, z)).getBlock()).toString();
    }

    @Override
    public String blockStateAt(int x, int y, int z) {
        BlockState state = world.getBlockState(new BlockPos(x, y, z));
        String id = Registries.BLOCK.getId(state.getBlock()).toString();
        if (state.getProperties().isEmpty()) return id;
        StringBuilder sb = new StringBuilder(id).append('[');
        boolean first = true;
        for (Property<?> p : state.getProperties()) {
            if (!first) sb.append(',');
            sb.append(p.getName()).append('=').append(propertyName(state, p).toLowerCase(Locale.ROOT));
            first = false;
        }
        return sb.append(']').toString();
    }

    private static <T extends Comparable<T>> String propertyName(BlockState state, Property<T> property) {
        return property.name(state.get(property));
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
                    if (!world.getBlockState(new BlockPos(minX + x, y, minZ + z)).isAir()) {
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

    public List<DeepRead.EntityRow> entitiesInBox(int minX, int minY, int minZ,
                                                  int maxX, int maxY, int maxZ) {
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (!world.getChunkManager().isChunkLoaded(cx, cz)) world.getChunk(cx, cz);
            }
        }
        Box box = new Box(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        List<DeepRead.EntityRow> rows = new ArrayList<>();
        for (Entity e : world.getOtherEntities(null, box, ent -> !(ent instanceof PlayerEntity))) {
            BlockPos pos = e.getBlockPos();
            rows.add(new DeepRead.EntityRow(
                Registries.ENTITY_TYPE.getId(e.getType()).toString(),
                e.getUuidAsString(), pos.getX(), pos.getY(), pos.getZ()));
        }
        return rows;
    }

    public ObjectNode lightScan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, int threshold) {
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (!world.getChunkManager().isChunkLoaded(cx, cz)) world.getChunk(cx, cz);
            }
        }
        DeepRead.LightSource src = (x, y, z) -> {
            BlockPos pos = new BlockPos(x, y, z);
            int block = world.getLightLevel(LightType.BLOCK, pos);
            int sky = world.getLightLevel(LightType.SKY, pos);
            return new DeepRead.LightSample(block, sky, Math.max(block, sky));
        };
        return DeepRead.light(src, minX, minY, minZ, maxX, maxY, maxZ, threshold);
    }

    public Map<String, Integer> biomeCounts(int minX, int minY, int minZ,
                                            int maxX, int maxY, int maxZ) {        Map<String, Integer> counts = new HashMap<>();
        int y = minY + (maxY - minY) / 2;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                RegistryEntry<Biome> entry = world.getBiome(new BlockPos(x, y, z));
                String id = entry.getKey().map(key -> key.getValue().toString()).orElse("minecraft:unknown");
                counts.merge(id, 1, Integer::sum);
            }
        }
        return counts;
    }

    public byte[] snapshot(int minX, int minY, int minZ, int dx, int dy, int dz) {
        StringBuilder sb = new StringBuilder();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    String id = blockStateAt(minX + x, minY + y, minZ + z);
                    sb.append(minX + x).append(',').append(minY + y).append(',').append(minZ + z)
                        .append('=').append(id).append('\n');
                }
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public void restore(byte[] snapshot, int minX, int minY, int minZ) {
        String text = new String(snapshot, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            if (line.isBlank()) continue;
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String[] xyz = line.substring(0, eq).split(",");
            if (xyz.length != 3) continue;
            restoreBlock(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2]),
                line.substring(eq + 1));
        }
    }


    private void restoreBlock(int x, int y, int z, String value) {
        int br = value.indexOf('[');
        if (br > 0 && value.endsWith("]")) {
            String id = value.substring(0, br);
            Map<String, String> states = new java.util.HashMap<>();
            String body = value.substring(br + 1, value.length() - 1);
            if (!body.isEmpty()) {
                for (String pair : body.split(",")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) states.put(pair.substring(0, eq), pair.substring(eq + 1));
                }
            }
            int[] ignored = new int[1];
            BlockState st = stateWith(id, states, ignored);
            if (st != null) {
                world.setBlockState(new BlockPos(x, y, z), st, 2);
                return;
            }
            setBlock(x, y, z, id);
            return;
        }
        setBlock(x, y, z, value);
    }

    private static boolean needsNeighborUpdate(String blockId) {
        String id = blockId.toLowerCase(Locale.ROOT);
        return id.endsWith("_wall") || id.endsWith("_fence") || id.endsWith("_fence_gate")
            || id.endsWith("_pane") || id.endsWith("_bars");
    }

    private static BlockState state(String blockId) {
        Identifier id;
        try {
            id = Identifier.of(blockId);
        } catch (RuntimeException e) {
            return null;
        }
        Block block = Registries.BLOCK.get(id);
        if (block == Blocks.AIR && !id.equals(Identifier.of("minecraft:air"))) return null;
        return block.getDefaultState();
    }

    @Override
    public boolean supportsBlockStates() {
        return true;
    }

    @Override
    public boolean supportsEntityDecor() {
        return true;
    }

    @Override
    public BlockWrite setBlockWithStates(int x, int y, int z, String blockId, Map<String, String> states) {
        int[] ignored = new int[1];
        BlockState st = stateWith(blockId, states, ignored);
        if (st == null) return BlockWrite.of(false);
        world.setBlockState(new BlockPos(x, y, z), st, needsNeighborUpdate(blockId) && (states == null || states.isEmpty()) ? 3 : 2);
        return new BlockWrite(true, ignored[0]);
    }

    @Override
    public BlockWrite fillBoxWithStates(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                        String blockId, Map<String, String> states) {
        int[] ignored = new int[1];
        BlockState st = stateWith(blockId, states, ignored);
        if (st == null) return BlockWrite.of(false);
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.setBlockState(new BlockPos(x, y, z), st, needsNeighborUpdate(blockId) && (states == null || states.isEmpty()) ? 3 : 2);
                    placed++;
                }
            }
        }
        return new BlockWrite(placed > 0, ignored[0]);
    }

    private static BlockState stateWith(String blockId, Map<String, String> states, int[] ignored) {
        BlockState base = state(blockId);
        if (base == null) return null;
        if (states == null || states.isEmpty()) return base;
        BlockState cur = base;
        int dropped = 0;
        for (Map.Entry<String, String> e : states.entrySet()) {
            Property<?> prop = base.getBlock().getStateManager().getProperty(e.getKey().toLowerCase(Locale.ROOT));
            BlockState next = prop == null ? null : applyState(cur, prop, e.getValue());
            if (next == null) {
                dropped++;
                continue;
            }
            cur = next;
        }
        if (ignored != null) ignored[0] = dropped;
        return cur;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState applyState(BlockState st, Property prop, String value) {
        Optional<?> parsed = prop.parse(value.toLowerCase(Locale.ROOT));
        return parsed.isPresent()
            ? (BlockState) ((net.minecraft.state.State) st).with(prop, (Comparable) parsed.get())
            : null;
    }

    @Override
    public String spawnEntity(String opType, int x, int y, int z, JsonNode spec) {
        try {
            return switch (opType) {
                case "spawn_armor_stand" -> spawnArmorStand(x, y, z, spec);
                case "spawn_item_frame" -> spawnItemFrame(x, y, z, spec);
                case "summon_mob" -> summonMob(x, y, z, spec);
                case "spawn_display" -> spawnDisplay(x, y, z, spec);
                default -> null;
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public boolean removeEntity(String ref) {
        java.util.UUID uuid;
        try {
            uuid = java.util.UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            return false;
        }
        for (Entity entity : world.iterateEntities()) {
            if (entity.getUuid().equals(uuid)) {
                entity.discard();
                return true;
            }
        }
        return false;
    }

    private String spawnArmorStand(int x, int y, int z, JsonNode spec) {
        ArmorStandEntity stand = EntityType.ARMOR_STAND.spawn(world, new BlockPos(x, y, z), SpawnReason.COMMAND);
        if (stand == null) return null;
        float yaw = (float) spec.path("rotation").asInt(0);
        stand.setYaw(yaw);
        stand.setHeadYaw(yaw);
        stand.setInvisible(spec.path("invisible").asBoolean(false));
        stand.setShowArms(spec.path("arms").asBoolean(false));
        String held = spec.path("held_item").asText("");
        if (!held.isEmpty()) {
            Item item = item(held);
            if (item != null) stand.equipStack(EquipmentSlot.MAINHAND, new ItemStack(item));
        }
        applyPosePreset(stand, spec.path("pose").asText("standing"));
        return stand.getUuidAsString();
    }

    private static void applyPosePreset(ArmorStandEntity stand, String preset) {
        switch (preset) {
            case "sitting" -> {
                stand.setLeftLegRotation(new EulerAngle((float) Math.toRadians(-90), 0, 0));
                stand.setRightLegRotation(new EulerAngle((float) Math.toRadians(-90), 0, 0));
                stand.setLeftArmRotation(new EulerAngle((float) Math.toRadians(-12), 0, 0));
                stand.setRightArmRotation(new EulerAngle((float) Math.toRadians(-12), 0, 0));
            }
            case "salute" -> {
                stand.setRightArmRotation(new EulerAngle((float) Math.toRadians(-165), 0,
                    (float) Math.toRadians(-10)));
                stand.setHeadRotation(new EulerAngle(0, 0, (float) Math.toRadians(10)));
            }
            case "sleeping" -> {
                stand.setHeadRotation(new EulerAngle(0, 0, (float) Math.toRadians(75)));
                stand.setLeftArmRotation(new EulerAngle(0, 0, (float) Math.toRadians(80)));
                stand.setRightArmRotation(new EulerAngle(0, 0, (float) Math.toRadians(-80)));
            }
            case "reading" -> {
                stand.setHeadRotation(new EulerAngle((float) Math.toRadians(25), 0, 0));
                stand.setLeftArmRotation(new EulerAngle((float) Math.toRadians(-70), 0,
                    (float) Math.toRadians(10)));
                stand.setRightArmRotation(new EulerAngle((float) Math.toRadians(-70), 0,
                    (float) Math.toRadians(-10)));
            }
            default -> {
                // "standing": default zero pose
            }
        }
    }

    private String spawnItemFrame(int x, int y, int z, JsonNode spec) {
        Direction facing = switch (spec.path("facing").asText("north")) {
            case "south" -> Direction.SOUTH;
            case "east" -> Direction.EAST;
            case "west" -> Direction.WEST;
            case "up" -> Direction.UP;
            case "down" -> Direction.DOWN;
            default -> Direction.NORTH;
        };
        ItemFrameEntity frame = new ItemFrameEntity(world, new BlockPos(x, y, z), facing);
        if (!world.spawnEntity(frame)) return null;
        String itemId = spec.path("item").asText("");
        if (!itemId.isEmpty()) {
            Item item = item(itemId);
            if (item != null) frame.setHeldItemStack(new ItemStack(item), false);
        }
        return frame.getUuidAsString();
    }

    private String summonMob(int x, int y, int z, JsonNode spec) {
        EntityType<?> type;
        try {
            type = Registries.ENTITY_TYPE.get(Identifier.of(spec.path("type").asText("")));
        } catch (RuntimeException e) {
            return null;
        }
        if (type == null) return null;
        Entity entity = type.spawn(world, new BlockPos(x, y, z), SpawnReason.COMMAND);
        if (entity == null) return null;
        String name = spec.path("name").asText("");
        if (!name.isEmpty()) {
            entity.setCustomName(Text.literal(name));
            entity.setCustomNameVisible(true);
        }
        return entity.getUuidAsString();
    }

    /** Display content is best-effort on Yarn (content setters are not public in all versions). */
    private String spawnDisplay(int x, int y, int z, JsonNode spec) {
        String kind = spec.path("kind").asText("");
        EntityType<?> type = switch (kind) {
            case "item" -> EntityType.ITEM_DISPLAY;
            case "block" -> EntityType.BLOCK_DISPLAY;
            case "text" -> EntityType.TEXT_DISPLAY;
            default -> null;
        };
        if (type == null) return null;
        Entity entity = type.spawn(world, new BlockPos(x, y, z), SpawnReason.COMMAND);
        if (entity == null) return null;
        float yaw = (float) spec.path("rotation").asInt(0);
        entity.setYaw(yaw);
        entity.setHeadYaw(yaw);
        if ("item".equals(kind) && entity instanceof DisplayEntity.ItemDisplayEntity items) {
            Item item = item(spec.path("item").asText(""));
            if (item != null) {
                try {
                    items.getStackReference(0).set(new ItemStack(item));
                } catch (RuntimeException ignored) {
                    // content left empty when the display data API rejects the slot
                }
            }
        }
        return entity.getUuidAsString();
    }

    private static Item item(String itemId) {
        try {
            return Registries.ITEM.get(Identifier.of(itemId));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
