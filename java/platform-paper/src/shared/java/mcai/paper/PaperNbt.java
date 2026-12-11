package mcai.paper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Set;
import mcai.core.control.NbtOps;
import mcai.core.control.Providers;
import mcai.core.control.SessionRegistry;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/**
 * Paper NBT read/write on the NMS handle via reflection only (no compile-time
 * NMS dependency; Mojang-mapped Paper 1.20.5+ primary path, legacy
 * net.minecraft.server relocation probed as a fallback). Any LinkageError or
 * missing class turns the whole bridge off (capability false) instead of
 * crashing the server.
 */
public final class PaperNbt implements Providers.Nbt {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final World world;
    private final Set<String> deniedBlocks;
    private final Refl refl;

    public PaperNbt(World world, Set<String> deniedBlocks) {
        this.world = world;
        this.deniedBlocks = deniedBlocks == null ? Set.of() : Set.copyOf(deniedBlocks);
        this.refl = Refl.probe();
    }

    /** True when every NMS class/method needed for read+write was resolved. */
    public boolean available() {
        return refl != null;
    }

    /** Sequence-ignoring reflection handles resolved once per server start. */
    private static final class Refl {
        final Class<?> compoundTag;
        final Class<?> entityClass;
        final Class<?> blockEntityClass;
        final Class<?> blockPosClass;
        final Class<?> tagParserClass;
        final Method saveWithoutId;
        final Method load;
        final Method parseSnbt;
        final Method blockEntityGetTag;
        final Method blockEntitySetTag;
        final Method setChanged;
        final Constructor<?> blockPosCtor;

        private Refl(Class<?> compoundTag, Class<?> entityClass, Class<?> blockEntityClass, Class<?> blockPosClass,
                     Class<?> tagParserClass, Method saveWithoutId, Method load, Method parseSnbt,
                     Method blockEntityGetTag, Method blockEntitySetTag, Method setChanged,
                     Constructor<?> blockPosCtor) {
            this.compoundTag = compoundTag;
            this.entityClass = entityClass;
            this.blockEntityClass = blockEntityClass;
            this.blockPosClass = blockPosClass;
            this.tagParserClass = tagParserClass;
            this.saveWithoutId = saveWithoutId;
            this.load = load;
            this.parseSnbt = parseSnbt;
            this.blockEntityGetTag = blockEntityGetTag;
            this.blockEntitySetTag = blockEntitySetTag;
            this.setChanged = setChanged;
            this.blockPosCtor = blockPosCtor;
        }

        static Refl probe() {
            try {
                Class<?> compound = Class.forName("net.minecraft.nbt.CompoundTag");
                Class<?> entity = Class.forName("net.minecraft.world.entity.Entity");
                Class<?> blockEntity = Class.forName("net.minecraft.world.level.block.entity.BlockEntity");
                Class<?> blockPos = Class.forName("net.minecraft.core.BlockPos");
                Class<?> parser = Class.forName("net.minecraft.nbt.TagParser");
                Method save = entity.getMethod("saveWithoutId", compound);
                Method load = entity.getMethod("load", compound);
                Method parse = parseMethod(parser, compound);
                Method getTag = blockEntity.getMethod("saveWithFullMetadata");
                Method setTag = blockEntity.getMethod("loadWithComponents", compound);
                if (setTag == null) return null;
                Method changed = findSetChanged(blockEntity);
                Constructor<?> pos = blockPos.getConstructor(int.class, int.class, int.class);
                return new Refl(compound, entity, blockEntity, blockPos, parser, save, load, parse,
                    getTag, setTag, changed, pos);
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError e) {
                return null;
            }
        }

        /** TagParser.parseCompoundFriendlySNBT (1.20.5+) then parseTag/parseCompoundFriendly. */
        private static Method parseMethod(Class<?> parser, Class<?> compound) {
            for (String name : new String[]{"parseCompoundFriendlySNBT", "parseTag", "parseCompound"}) {
                try {
                    Method m = parser.getMethod(name, String.class);
                    if (compound.isAssignableFrom(m.getReturnType()) || name.equals("parseCompoundFriendlySNBT")) {
                        return m;
                    }
                } catch (NoSuchMethodException ignored) {
                    // try the next name
                }
            }
            return null;
        }

        private static Method findSetChanged(Class<?> blockEntity) {
            for (String name : new String[]{"setChanged", "m_6596_"}) {
                try {
                    return blockEntity.getMethod(name);
                } catch (NoSuchMethodException ignored) {
                    // try the next name
                }
            }
            return null;
        }
    }

    @Override
    public ObjectNode read(NbtOps.Target target, String path, SessionRegistry.Session session) {
        if (path != null && !path.isEmpty() && !path.matches("[A-Za-z0-9_.-]{1,64}")) {
            throw new NbtOps.NbtError("schema", "path must be 1..64 chars of [A-Za-z0-9_.-]");
        }
        Object compound = target.blockEntity() ? blockEntityCompound(target, session) : entityCompound(target, session);
        Object selected = compound;
        if (path != null && !path.isEmpty()) {
            selected = project(compound, path);
        }
        String snbt = selected.toString();
        if (snbt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > NbtOps.MAX_SNBT_BYTES) {
            throw new NbtOps.NbtError("nbt_too_large",
                "serialized NBT exceeds " + NbtOps.MAX_SNBT_BYTES + " bytes; pass path to project a subtree");
        }
        ObjectNode out = MAPPER.createObjectNode();
        out.put("target", target.kind());
        out.put("format", "snbt");
        out.put("nbt", snbt);
        out.put("bytes", snbt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        out.put("hash", NbtOps.hash(snbt));
        if (path != null && !path.isEmpty()) out.put("path", path);
        return out;
    }

    /** Dotted path projection over child compounds; rejects missing/non-compound segments. */
    private static Object project(Object compound, String path) {
        Object current = compound;
        for (String segment : path.split("\\.")) {
            if (segment.isEmpty()) throw new NbtOps.NbtError("schema", "path must not contain empty segments");
            try {
                Method getCompound = current.getClass().getMethod("getCompound", String.class);
                Object child = getCompound.invoke(current, segment);
                if (child == null) throw new NbtOps.NbtError("path_not_found", "no compound at path segment " + segment);
                current = child;
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new NbtOps.NbtError("path_not_found", "no compound at path segment " + segment);
            }
        }
        return current;
    }

    @Override
    public ObjectNode write(NbtOps.Target target, String snbt, boolean merge, SessionRegistry.Session session) {
        Object compound = target.blockEntity() ? blockEntityCompound(target, session) : entityCompound(target, session);
        Object parsed = parse(snbt);
        if (merge) {
            mergeInto(compound, parsed);
        } else {
            replace(compound, parsed);
        }
        persist(target, compound);
        ObjectNode out = MAPPER.createObjectNode();
        out.put("target", target.kind());
        out.put("merge", merge);
        out.put("bytes", snbt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        out.put("hash", NbtOps.hash(snbt));
        return out;
    }

    private Object parse(String snbt) {
        try {
            Refl r = refl;
            return r.parseSnbt.invoke(null, snbt);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_parse", "SNBT could not be parsed by the server: " + message(e));
        }
    }

    /** CompoundTag.merge(CompoundTag); falls back to a key-wise copy for older tags. */
    private void mergeInto(Object compound, Object parsed) {
        try {
            Method merge = compound.getClass().getMethod("merge", compound.getClass());
            merge.invoke(compound, parsed);
            return;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // fall through to the key copy
        }
        try {
            Method getAllKeys = parsed.getClass().getMethod("getAllKeys");
            Method get = parsed.getClass().getMethod("get", String.class);
            Method put = compound.getClass().getMethod("put", String.class, Class.forName("net.minecraft.nbt.Tag"));
            Object keys = getAllKeys.invoke(parsed);
            for (Object key : (Iterable<?>) keys) {
                Object value = get.invoke(parsed, key);
                if (value != null) put.invoke(compound, key, value);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_failed", "merge is not supported by this server build");
        }
    }

    /** Replace is fullaccess-only; clears the live tag then copies the parsed tree. */
    private void replace(Object compound, Object parsed) {
        try {
            Object keys = compound.getClass().getMethod("getAllKeys").invoke(compound);
            java.util.List<Object> copy = new java.util.ArrayList<>();
            for (Object key : (Iterable<?>) keys) copy.add(key);
            Method remove = compound.getClass().getMethod("remove", String.class);
            for (Object key : copy) {
                remove.invoke(compound, key);
            }
            Method merge = compound.getClass().getMethod("merge", compound.getClass());
            merge.invoke(compound, parsed);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_failed", "replace is not supported by this server build");
        }
    }

    private Object entityCompound(NbtOps.Target target, SessionRegistry.Session session) {
        Entity entity = findEntity(target);
        if (entity == null) {
            throw new NbtOps.NbtError("unknown_entity", "no entity at the target inside the session extent");
        }
        if (entity instanceof org.bukkit.entity.Player) {
            throw new NbtOps.NbtError("denied_nbt", "player NBT is never exposed (players are not session targets)");
        }
        if (session != null && !insideExtent(entity, session)) {
            throw new NbtOps.NbtError("out_of_extent", "entity outside session extent");
        }
        try {
            Object handle = entity.getClass().getMethod("getHandle").invoke(entity);
            Object compound = refl.compoundTag.getConstructor().newInstance();
            refl.saveWithoutId.invoke(handle, compound);
            return compound;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_unsupported", "entity handle is not accessible: " + message(e));
        }
    }

    private Object blockEntityCompound(NbtOps.Target target, SessionRegistry.Session session) {
        Block block = world.getBlockAt(target.x(), target.y(), target.z());
        String blockId = block.getType().getKey().toString();
        if (NbtOps.deniedBlockEntity(blockId, deniedBlocks)) {
            throw new NbtOps.NbtError("denied_nbt", "block entity " + blockId + " is on the NBT deny-list");
        }
        try {
            Object handle = world.getClass().getMethod("getHandle").invoke(world);
            Object pos = refl.blockPosCtor.newInstance(target.x(), target.y(), target.z());
            Object blockEntity;
            try {
                Method get = handle.getClass().getMethod("getBlockEntity", refl.blockPosClass);
                blockEntity = get.invoke(handle, pos);
            } catch (NoSuchMethodException e) {
                Method get = handle.getClass().getMethod("getBlockEntity",
                    Integer.TYPE, Class.forName("net.minecraft.core.BlockPos"));
                blockEntity = get.invoke(handle, target.x(), target.y(), target.z());
            }
            if (blockEntity == null) {
                throw new NbtOps.NbtError("not_block_entity", "no block entity at " + target.x() + ","
                    + target.y() + "," + target.z() + " (block " + blockId + ")");
            }
            Object compound = refl.compoundTag.getConstructor().newInstance();
            refl.blockEntityGetTag.invoke(blockEntity, compound);
            // stash the live block entity so persist() can load+setChanged
            CURRENT.set(new Object[]{blockEntity, compound});
            return compound;
        } catch (NbtOps.NbtError e) {
            throw e;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_unsupported", "block entity handle is not accessible: " + message(e));
        }
    }

    private static final ThreadLocal<Object[]> CURRENT = new ThreadLocal<>();

    private void persist(NbtOps.Target target, Object compound) {
        if (target.blockEntity()) {
            Object[] stashed = CURRENT.get();
            CURRENT.remove();
            if (stashed == null) throw new NbtOps.NbtError("nbt_failed", "block entity handle unavailable");
            try {
                refl.blockEntitySetTag.invoke(stashed[0], compound);
                if (refl.setChanged != null) refl.setChanged.invoke(stashed[0]);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                throw new NbtOps.NbtError("nbt_failed", "block entity write failed: " + message(e));
            }
            return;
        }
        Entity entity = findEntity(target);
        if (entity == null) throw new NbtOps.NbtError("unknown_entity", "entity disappeared before write");
        try {
            Object handle = entity.getClass().getMethod("getHandle").invoke(entity);
            refl.load.invoke(handle, compound);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new NbtOps.NbtError("nbt_failed", "entity write failed: " + message(e));
        }
    }

    private Entity findEntity(NbtOps.Target target) {
        if (target.uuid() != null) {
            try {
                return world.getEntity(target.uuid());
            } catch (RuntimeException e) {
                return null;
            }
        }
        for (Entity e : world.getEntities()) {
            if (e instanceof org.bukkit.entity.Player) continue;
            var loc = e.getLocation();
            if (loc.getBlockX() == target.x() && loc.getBlockY() == target.y() && loc.getBlockZ() == target.z()) {
                return e;
            }
        }
        return null;
    }

    private static boolean insideExtent(Entity entity, SessionRegistry.Session session) {
        var ext = session.extent();
        var loc = entity.getLocation();
        return loc.getBlockX() >= ext.x() && loc.getBlockX() <= ext.maxX()
            && loc.getBlockY() >= ext.y() && loc.getBlockY() <= ext.maxY()
            && loc.getBlockZ() >= ext.z() && loc.getBlockZ() <= ext.maxZ();
    }

    private static String message(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
