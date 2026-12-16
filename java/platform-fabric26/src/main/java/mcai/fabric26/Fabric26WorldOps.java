package mcai.fabric26;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.core.Rotations;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.properties.Property;
import mcai.common.WorldOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Data-plane block writer for Fabric 26.x (Mojang mappings). Must be called from the server thread;
 * physics updates are off (flag 2) for TPS safety.
 */
public final class Fabric26WorldOps implements WorldOps {
    private final ServerLevel level;

    public Fabric26WorldOps(ServerLevel level) {
        this.level = level;
    }

    public boolean setBlock(int x, int y, int z, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return false;
        level.setBlock(new BlockPos(x, y, z), state, needsNeighborUpdate(blockId) ? 3 : 2);
        return true;
    }

    public int fillBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String blockId) {
        BlockState state = state(blockId);
        if (state == null) return 0;
        int placed = 0;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    level.setBlock(new BlockPos(x, y, z), state, needsNeighborUpdate(blockId) ? 3 : 2);
                    placed++;
                }
            }
        }
        return placed;
    }

    public String blockAt(int x, int y, int z) {
        return BuiltInRegistries.BLOCK.getKey(level.getBlockState(new BlockPos(x, y, z)).getBlock()).toString();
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
                    if (!level.getBlockState(new BlockPos(minX + x, y, minZ + z)).isAir()) {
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
        level.setBlock(new BlockPos(x, y, z), st, needsNeighborUpdate(blockId) && (states == null || states.isEmpty()) ? 3 : 2);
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
                    level.setBlock(new BlockPos(x, y, z), st, needsNeighborUpdate(blockId) && (states == null || states.isEmpty()) ? 3 : 2);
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
            Property<?> prop = base.getBlock().getStateDefinition().getProperty(e.getKey().toLowerCase(Locale.ROOT));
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
        java.util.Optional<?> parsed = prop.getValue(value.toLowerCase(Locale.ROOT));
        return parsed.isPresent() ? (BlockState) st.setValue(prop, (Comparable) parsed.get()) : null;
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
        net.minecraft.world.entity.Entity entity = level.getEntity(uuid);
        if (entity == null) return false;
        entity.discard();
        return true;
    }

    private String spawnArmorStand(int x, int y, int z, JsonNode spec) {
        EntityType<?> standType = entityType("minecraft:armor_stand");
        if (standType == null) return null;
        net.minecraft.world.entity.decoration.ArmorStand stand =
            (net.minecraft.world.entity.decoration.ArmorStand) standType.spawn(level, new BlockPos(x, y, z),
                EntitySpawnReason.COMMAND);
        if (stand == null) return null;
        float yaw = (float) spec.path("rotation").asInt(0);
        stand.setYRot(yaw);
        stand.setYHeadRot(yaw);
        stand.setInvisible(spec.path("invisible").asBoolean(false));
        // small flag has no public setter on Mojmap (best-effort)
        stand.setShowArms(spec.path("arms").asBoolean(false));
        String held = spec.path("held_item").asText("");
        if (!held.isEmpty()) {
            Item item = item(held);
            if (item != null) stand.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(item));
        }
        applyPosePreset(stand, spec.path("pose").asText("standing"));
        return stand.getUUID().toString();
    }

    private static void applyPosePreset(net.minecraft.world.entity.decoration.ArmorStand stand, String preset) {
        switch (preset) {
            case "sitting" -> {
                stand.setLeftLegPose(new Rotations((float) Math.toRadians(-90), 0, 0));
                stand.setRightLegPose(new Rotations((float) Math.toRadians(-90), 0, 0));
                stand.setLeftArmPose(new Rotations((float) Math.toRadians(-12), 0, 0));
                stand.setRightArmPose(new Rotations((float) Math.toRadians(-12), 0, 0));
            }
            case "salute" -> {
                stand.setRightArmPose(new Rotations((float) Math.toRadians(-165), 0,
                    (float) Math.toRadians(-10)));
                stand.setHeadPose(new Rotations(0, 0, (float) Math.toRadians(10)));
            }
            case "sleeping" -> {
                stand.setHeadPose(new Rotations(0, 0, (float) Math.toRadians(75)));
                stand.setLeftArmPose(new Rotations(0, 0, (float) Math.toRadians(80)));
                stand.setRightArmPose(new Rotations(0, 0, (float) Math.toRadians(-80)));
            }
            case "reading" -> {
                stand.setHeadPose(new Rotations((float) Math.toRadians(25), 0, 0));
                stand.setLeftArmPose(new Rotations((float) Math.toRadians(-70), 0,
                    (float) Math.toRadians(10)));
                stand.setRightArmPose(new Rotations((float) Math.toRadians(-70), 0,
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
        net.minecraft.world.entity.decoration.ItemFrame frame =
            new net.minecraft.world.entity.decoration.ItemFrame(level, new BlockPos(x, y, z), facing);
        if (!level.addFreshEntity(frame)) return null;
        String itemId = spec.path("item").asText("");
        if (!itemId.isEmpty()) {
            Item item = item(itemId);
            if (item != null) frame.setItem(new ItemStack(item), false);
        }
        return frame.getUUID().toString();
    }

    private String summonMob(int x, int y, int z, JsonNode spec) {
        EntityType<?> type;
        try {
            type = BuiltInRegistries.ENTITY_TYPE.get(Identifier.parse(spec.path("type").asText("")))
                .map(h -> h.value()).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
        if (type == null) return null;
        net.minecraft.world.entity.Entity entity =
            type.spawn(level, new BlockPos(x, y, z), EntitySpawnReason.COMMAND);
        if (entity == null) return null;
        String name = spec.path("name").asText("");
        if (!name.isEmpty()) {
            entity.setCustomName(net.minecraft.network.chat.Component.literal(name));
            entity.setCustomNameVisible(true);
        }
        return entity.getUUID().toString();
    }

    /** Display content setters exist on 1.21.3-1.21.8 Mojmap; newer data-driven versions keep them empty. */
    private String spawnDisplay(int x, int y, int z, JsonNode spec) {
        String kind = spec.path("kind").asText("");
        EntityType<?> type = switch (kind) {
            case "item" -> entityType("minecraft:item_display");
            case "block" -> entityType("minecraft:block_display");
            case "text" -> entityType("minecraft:text_display");
            default -> null;
        };
        if (type == null) return null;
        net.minecraft.world.entity.Entity entity =
            type.spawn(level, new BlockPos(x, y, z), EntitySpawnReason.COMMAND);
        if (entity == null) return null;
        float yaw = (float) spec.path("rotation").asInt(0);
        entity.setYRot(yaw);
        entity.setYHeadRot(yaw);
        // Display content setters are not exposed publicly on Mojmap; the entity is spawned empty.
        return entity.getUUID().toString();
    }

    private static EntityType<?> entityType(String typeId) {
        try {
            return BuiltInRegistries.ENTITY_TYPE.get(Identifier.parse(typeId)).map(h -> h.value()).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Item item(String itemId) {
        try {
            return BuiltInRegistries.ITEM.get(Identifier.parse(itemId)).map(h -> h.value()).orElse(null);
        } catch (RuntimeException e) {
            return null;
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
                level.setBlock(new BlockPos(x, y, z), st, 2);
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
            id = Identifier.parse(blockId);
        } catch (RuntimeException e) {
            return null;
        }
        Block block = BuiltInRegistries.BLOCK.get(id).map(h -> h.value()).orElse(null);
        if (block == null) return null;
        if (block == Blocks.AIR && !id.equals(BuiltInRegistries.BLOCK.getKey(Blocks.AIR))) return null;
        return block.defaultBlockState();
    }
}
