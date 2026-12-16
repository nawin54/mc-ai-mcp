package mcai.paper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Set;
import mcai.core.control.NbtOps;
import mcai.core.control.Providers;
import mcai.core.control.SessionRegistry;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/**
 * Paper NBT read/write on the NMS handle via reflection only (no compile-time
 * NMS dependency). Two paths are probed at enable: the 1.21.9+ ValueInput/
 * ValueOutput codecs first, then the legacy CompoundTag API (1.20.5-1.21.8).
 * Mojang-mapped Paper is primary; the legacy {@code net.minecraft.server}
 * relocation is only reached through the same names. Any LinkageError or
 * missing class/method turns the whole bridge off (capability false) instead
 * of crashing the server.
 */
public final class PaperNbt implements Providers.Nbt {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final World world;
    private final Set<String> deniedBlocks;
    private final Refl refl;
    private final String status;
    /** No-op ProblemReporter proxy for the modern path; null on legacy. */
    private final Object reporter;

    public PaperNbt(World world, Set<String> deniedBlocks) {
        this.world = world;
        this.deniedBlocks = deniedBlocks == null ? Set.of() : Set.copyOf(deniedBlocks);
        Probe probeResult = Refl.probe();
        this.refl = probeResult.refl;
        this.status = probeResult.status;
        this.reporter = refl == null ? null : refl.newReporter();
    }

    /** True when every NMS class/method needed for read+write was resolved. */
    public boolean available() {
        return refl != null;
    }

    /** One-line probe outcome for the enable log: selected path or exact failure. */
    public String status() {
        return status;
    }

    /** Sequence-ignoring reflection handles resolved once per server start. */
    abstract static class Refl {
        final Class<?> compoundTag;
        final Class<?> entityClass;
        final Class<?> blockEntityClass;
        final Class<?> blockPosClass;
        final Method parseSnbt;
        final Constructor<?> blockPosCtor;

        Refl(Class<?> compoundTag, Class<?> entityClass, Class<?> blockEntityClass, Class<?> blockPosClass,
             Method parseSnbt, Constructor<?> blockPosCtor) {
            this.compoundTag = compoundTag;
            this.entityClass = entityClass;
            this.blockEntityClass = blockEntityClass;
            this.blockPosClass = blockPosClass;
            this.parseSnbt = parseSnbt;
            this.blockPosCtor = blockPosCtor;
        }

        abstract Object newReporter();

        abstract Object readEntity(Object handle, Object problemReporter) throws ReflectiveOperationException;

        abstract void writeEntity(Object handle, Object compound) throws ReflectiveOperationException;

        abstract Object readBlockEntity(Object blockEntity, Object provider) throws ReflectiveOperationException;

        abstract void writeBlockEntity(Object blockEntity, Object compound, Object provider)
            throws ReflectiveOperationException;

        /** Registry context for block-entity codecs; null = use global variants. */
        Object lookupProvider(World world) {
            return null;
        }

        static Probe probe() {
            return probe(Class::forName);
        }

        /** Test seam: resolve classes through an injectable lookup (fakes in unit tests). */
        static Probe probe(ClassLookup lookup) {
            String modernFailure;
            try {
                Modern modern = probeModern(lookup);
                return new Probe(modern, "modern", modern.status);
            } catch (ProbeFail e) {
                modernFailure = e.detail;
            } catch (LinkageError | RuntimeException e) {
                modernFailure = unexpected(e);
            }
            try {
                Legacy legacy = probeLegacy(lookup);
                return new Probe(legacy, "legacy",
                    "ready - legacy CompoundTag path (1.20.5-1.21.8); modern unavailable: " + modernFailure);
            } catch (ProbeFail e) {
                return new Probe(null, null,
                    "unavailable - modern: " + modernFailure + "; legacy: " + e.detail);
            } catch (LinkageError | RuntimeException e) {
                return new Probe(null, null,
                    "unavailable - modern: " + modernFailure + "; legacy: " + unexpected(e));
            }
        }

        /** Probe must never throw: unexpected link/runtime failures degrade to the detail line. */
        private static String unexpected(Throwable e) {
            String m = e.getMessage();
            return "unexpected " + e.getClass().getName() + (m == null || m.isEmpty() ? "" : ": " + m);
        }

        private static Modern probeModern(ClassLookup lookup) throws ProbeFail {
            Class<?> valueOutput = reqClass(lookup, "net.minecraft.world.level.storage.ValueOutput");
            Class<?> valueInput = reqClass(lookup, "net.minecraft.world.level.storage.ValueInput");
            Class<?> problemReporter = reqClass(lookup, "net.minecraft.util.ProblemReporter");
            Class<?> provider = reqClass(lookup, "net.minecraft.core.HolderLookup$Provider");
            Class<?> compound = reqClass(lookup, "net.minecraft.nbt.CompoundTag");
            Class<?> tagValueOutput = reqClass(lookup, "net.minecraft.world.level.storage.TagValueOutput");
            Class<?> tagValueInput = reqClass(lookup, "net.minecraft.world.level.storage.TagValueInput");
            Class<?> entity = reqClass(lookup, "net.minecraft.world.entity.Entity");
            Class<?> blockEntity = reqClass(lookup, "net.minecraft.world.level.block.entity.BlockEntity");
            Class<?> parser = reqClass(lookup, "net.minecraft.nbt.TagParser");
            Class<?> blockPos = reqClass(lookup, "net.minecraft.core.BlockPos");

            Method entitySave = reqMethod(entity, "saveWithoutId", valueOutput);
            Method entityLoad = reqMethod(entity, "load", valueInput);
            Method createOutput = reqStatic(tagValueOutput, "createWithoutContext", problemReporter);
            Method buildResult = reqCompoundReturn(tagValueOutput, "buildResult", compound, new Class<?>[0]);
            Method createGlobal = reqStatic(tagValueInput, "createGlobal", problemReporter, compound);
            Method createWithContext = reqStatic(tagValueInput, "create", problemReporter, provider, compound);
            Method loadWithComponents = reqMethod(blockEntity, "loadWithComponents", valueInput);
            Method setChanged = reqMethod(blockEntity, "setChanged");
            Method parse = reqStatic(parser, "parseCompoundFully", String.class);
            if (!compound.isAssignableFrom(parse.getReturnType())) {
                throw new ProbeFail("method " + parser.getName() + ".parseCompoundFully(String) returns "
                    + parse.getReturnType().getName());
            }
            Method saveWithProvider = null;
            try {
                saveWithProvider = blockEntity.getMethod("saveWithFullMetadata", provider);
                if (!compound.isAssignableFrom(saveWithProvider.getReturnType())) {
                    throw new ProbeFail("method " + blockEntity.getName()
                        + ".saveWithFullMetadata(HolderLookup.Provider) returns "
                        + saveWithProvider.getReturnType().getName());
                }
            } catch (NoSuchMethodException | LinkageError ignored) {
                saveWithProvider = null;
            }
            Method saveWithOutput = null;
            try {
                saveWithOutput = blockEntity.getMethod("saveWithFullMetadata", valueOutput);
            } catch (NoSuchMethodException | LinkageError ignored) {
                saveWithOutput = null;
            }
            if (saveWithProvider == null && saveWithOutput == null) {
                throw new ProbeFail("method " + blockEntity.getName()
                    + ".saveWithFullMetadata(HolderLookup.Provider|ValueOutput)");
            }
            Method registryAccess = null;
            try {
                Class<?> level = lookup.find("net.minecraft.world.level.Level");
                Method m = level.getMethod("registryAccess");
                if (provider.isAssignableFrom(m.getReturnType())) registryAccess = m;
            } catch (ClassNotFoundException | NoSuchMethodException | LinkageError ignored) {
                registryAccess = null;
            }
            Constructor<?> pos = reqPosCtor(blockPos);
            if (saveWithOutput == null && registryAccess == null) {
                throw new ProbeFail("method " + blockEntity.getName()
                    + ".saveWithFullMetadata(ValueOutput) or net.minecraft.world.level.Level.registryAccess()");
            }
            StringBuilder limitation = new StringBuilder();
            if (registryAccess == null) {
                limitation.append("; registry context unavailable - block entities use global codecs");
            } else if (saveWithProvider == null) {
                limitation.append("; block-entity reads use ValueOutput without registry context");
            }
            return new Modern(compound, entity, blockEntity, blockPos, parse, pos, problemReporter,
                entitySave, entityLoad, createOutput, buildResult, createGlobal, createWithContext,
                loadWithComponents, setChanged, saveWithProvider, saveWithOutput, registryAccess,
                "ready - modern ValueInput/ValueOutput path (1.21.9+)" + limitation);
        }

        private static Legacy probeLegacy(ClassLookup lookup) throws ProbeFail {
            Class<?> compound = reqClass(lookup, "net.minecraft.nbt.CompoundTag");
            Class<?> entity = reqClass(lookup, "net.minecraft.world.entity.Entity");
            Class<?> blockEntity = reqClass(lookup, "net.minecraft.world.level.block.entity.BlockEntity");
            Class<?> blockPos = reqClass(lookup, "net.minecraft.core.BlockPos");
            Class<?> parser = reqClass(lookup, "net.minecraft.nbt.TagParser");

            Method entitySave = reqMethod(entity, "saveWithoutId", compound);
            Method entityLoad = reqMethod(entity, "load", compound);
            Method parse = legacyParse(parser, compound);
            Method blockSave;
            boolean saveTakesCompound;
            try {
                blockSave = blockEntity.getMethod("saveWithFullMetadata");
                if (!compound.isAssignableFrom(blockSave.getReturnType())) {
                    throw new ProbeFail("method " + blockEntity.getName()
                        + ".saveWithFullMetadata() returns " + blockSave.getReturnType().getName());
                }
                saveTakesCompound = false;
            } catch (NoSuchMethodException | LinkageError e) {
                try {
                    blockSave = blockEntity.getMethod("saveWithFullMetadata", compound);
                    saveTakesCompound = true;
                } catch (NoSuchMethodException | LinkageError e2) {
                    throw new ProbeFail("method " + blockEntity.getName()
                        + ".saveWithFullMetadata()|(CompoundTag)");
                }
            }
            Method blockLoad;
            try {
                blockLoad = blockEntity.getMethod("loadWithComponents", compound);
            } catch (NoSuchMethodException | LinkageError e) {
                try {
                    blockLoad = blockEntity.getMethod("load", compound);
                } catch (NoSuchMethodException | LinkageError e2) {
                    throw new ProbeFail("method " + blockEntity.getName()
                        + ".loadWithComponents(CompoundTag)|load(CompoundTag)");
                }
            }
            Method setChanged = null;
            try {
                setChanged = blockEntity.getMethod("setChanged");
            } catch (NoSuchMethodException | LinkageError ignored) {
                // older builds repopulate via setChanged-less paths
            }
            Constructor<?> pos = reqPosCtor(blockPos);
            return new Legacy(compound, entity, blockEntity, blockPos, parse, pos,
                entitySave, entityLoad, blockSave, saveTakesCompound, blockLoad, setChanged);
        }

        /** TagParser.parseCompoundFriendlySNBT (1.20.5+) then parseTag/parseCompound. */
        private static Method legacyParse(Class<?> parser, Class<?> compound) throws ProbeFail {
            for (String name : new String[]{"parseCompoundFriendlySNBT", "parseTag", "parseCompound"}) {
                try {
                    Method m = reqStatic(parser, name, String.class);
                    if (compound.isAssignableFrom(m.getReturnType())) return m;
                } catch (ProbeFail ignored) {
                    // try the next name
                }
            }
            throw new ProbeFail("static method " + parser.getName()
                + ".parseCompoundFriendlySNBT(String)|parseTag(String)|parseCompound(String)");
        }

        private static Constructor<?> reqPosCtor(Class<?> blockPos) throws ProbeFail {
            try {
                return blockPos.getConstructor(Integer.TYPE, Integer.TYPE, Integer.TYPE);
            } catch (NoSuchMethodException | LinkageError e) {
                throw new ProbeFail("constructor " + blockPos.getName() + "(int,int,int)");
            }
        }

        private static Class<?> reqClass(ClassLookup lookup, String name) throws ProbeFail {
            try {
                return lookup.find(name);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new ProbeFail("class " + name);
            }
        }

        private static Method reqMethod(Class<?> owner, String name, Class<?>... params) throws ProbeFail {
            try {
                return owner.getMethod(name, params);
            } catch (NoSuchMethodException | LinkageError e) {
                throw new ProbeFail("method " + describe(owner, name, params));
            }
        }

        private static Method reqStatic(Class<?> owner, String name, Class<?>... params) throws ProbeFail {
            Method m = reqMethod(owner, name, params);
            if (!Modifier.isStatic(m.getModifiers())) {
                throw new ProbeFail("static method " + describe(owner, name, params));
            }
            return m;
        }

        private static Method reqCompoundReturn(Class<?> owner, String name, Class<?> compound,
                                                Class<?>[] params) throws ProbeFail {
            Method m = reqMethod(owner, name, params);
            if (!compound.isAssignableFrom(m.getReturnType())) {
                throw new ProbeFail("method " + describe(owner, name, params)
                    + " returns " + m.getReturnType().getName());
            }
            return m;
        }

        private static String describe(Class<?> owner, String name, Class<?>[] params) {
            StringBuilder sb = new StringBuilder("method ").append(owner.getName()).append('.').append(name).append('(');
            for (int i = 0; i < params.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(params[i].getName());
            }
            return sb.append(')').toString();
        }

        /** 1.21.9+ ValueInput/ValueOutput codecs. */
        private static final class Modern extends Refl {
            private final Object reporter;
            private final Method entitySave;
            private final Method entityLoad;
            private final Method createOutput;
            private final Method buildResult;
            private final Method createGlobal;
            private final Method createWithContext;
            private final Method loadWithComponents;
            private final Method setChanged;
            private final Method saveWithProvider;
            private final Method saveWithOutput;
            private final Method registryAccess;
            final String status;

            Modern(Class<?> compoundTag, Class<?> entityClass, Class<?> blockEntityClass, Class<?> blockPosClass,
                   Method parseSnbt, Constructor<?> blockPosCtor, Class<?> reporterClass,
                   Method entitySave, Method entityLoad, Method createOutput, Method buildResult,
                   Method createGlobal, Method createWithContext, Method loadWithComponents, Method setChanged,
                   Method saveWithProvider, Method saveWithOutput, Method registryAccess, String status) {
                super(compoundTag, entityClass, blockEntityClass, blockPosClass, parseSnbt, blockPosCtor);
                this.reporter = noopProxy(reporterClass);
                this.entitySave = entitySave;
                this.entityLoad = entityLoad;
                this.createOutput = createOutput;
                this.buildResult = buildResult;
                this.createGlobal = createGlobal;
                this.createWithContext = createWithContext;
                this.loadWithComponents = loadWithComponents;
                this.setChanged = setChanged;
                this.saveWithProvider = saveWithProvider;
                this.saveWithOutput = saveWithOutput;
                this.registryAccess = registryAccess;
                this.status = status;
            }

            @Override
            Object newReporter() {
                return reporter;
            }

            @Override
            Object readEntity(Object handle, Object problemReporter) throws ReflectiveOperationException {
                Object output = createOutput.invoke(null, problemReporter);
                entitySave.invoke(handle, output);
                return buildResult.invoke(output);
            }

            @Override
            void writeEntity(Object handle, Object compound) throws ReflectiveOperationException {
                Object input = createGlobal.invoke(null, reporter, compound);
                entityLoad.invoke(handle, input);
            }

            @Override
            Object readBlockEntity(Object blockEntity, Object provider) throws ReflectiveOperationException {
                if (provider != null && saveWithProvider != null) {
                    return saveWithProvider.invoke(blockEntity, provider);
                }
                if (saveWithOutput == null) {
                    throw new IllegalStateException(
                        "block-entity NBT needs a registry provider on this server build");
                }
                Object output = createOutput.invoke(null, reporter);
                saveWithOutput.invoke(blockEntity, output);
                return buildResult.invoke(output);
            }

            @Override
            void writeBlockEntity(Object blockEntity, Object compound, Object provider)
                throws ReflectiveOperationException {
                Object input = provider != null
                    ? createWithContext.invoke(null, reporter, provider, compound)
                    : createGlobal.invoke(null, reporter, compound);
                loadWithComponents.invoke(blockEntity, input);
                setChanged.invoke(blockEntity);
            }

            @Override
            Object lookupProvider(World world) {
                if (registryAccess == null) return null;
                try {
                    Object level = world.getClass().getMethod("getHandle").invoke(world);
                    return registryAccess.invoke(level);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    return null;
                }
            }
        }

        /** Legacy CompoundTag codecs (1.20.5-1.21.8). */
        private static final class Legacy extends Refl {
            private final Method entitySave;
            private final Method entityLoad;
            private final Method blockSave;
            private final boolean saveTakesCompound;
            private final Method blockLoad;
            private final Method setChanged;

            Legacy(Class<?> compoundTag, Class<?> entityClass, Class<?> blockEntityClass, Class<?> blockPosClass,
                   Method parseSnbt, Constructor<?> blockPosCtor, Method entitySave, Method entityLoad,
                   Method blockSave, boolean saveTakesCompound, Method blockLoad, Method setChanged) {
                super(compoundTag, entityClass, blockEntityClass, blockPosClass, parseSnbt, blockPosCtor);
                this.entitySave = entitySave;
                this.entityLoad = entityLoad;
                this.blockSave = blockSave;
                this.saveTakesCompound = saveTakesCompound;
                this.blockLoad = blockLoad;
                this.setChanged = setChanged;
            }

            private Object newCompound() throws ReflectiveOperationException {
                return compoundTag.getConstructor().newInstance();
            }

            @Override
            Object newReporter() {
                return null;
            }

            @Override
            Object readEntity(Object handle, Object problemReporter) throws ReflectiveOperationException {
                Object compound = newCompound();
                entitySave.invoke(handle, compound);
                return compound;
            }

            @Override
            void writeEntity(Object handle, Object compound) throws ReflectiveOperationException {
                entityLoad.invoke(handle, compound);
            }

            @Override
            Object readBlockEntity(Object blockEntity, Object provider) throws ReflectiveOperationException {
                if (saveTakesCompound) {
                    Object compound = newCompound();
                    blockSave.invoke(blockEntity, compound);
                    return compound;
                }
                Object compound = blockSave.invoke(blockEntity);
                if (compound == null) {
                    throw new IllegalStateException("block entity saveWithFullMetadata returned null");
                }
                return compound;
            }

            @Override
            void writeBlockEntity(Object blockEntity, Object compound, Object provider)
                throws ReflectiveOperationException {
                blockLoad.invoke(blockEntity, compound);
                if (setChanged != null) setChanged.invoke(blockEntity);
            }
        }
    }

    /** Test seam for probe selection: production uses Class.forName. */
    interface ClassLookup {
        Class<?> find(String name) throws ClassNotFoundException;
    }

    static final class Probe {
        final Refl refl;
        final String path;
        final String status;

        Probe(Refl refl, String path, String status) {
            this.refl = refl;
            this.path = path;
            this.status = status;
        }
    }

    /** Internal probe failure carrying the exact class/method that did not resolve. */
    private static final class ProbeFail extends Exception {
        final String detail;

        ProbeFail(String detail) {
            super(detail, null, false, false);
            this.detail = detail;
        }
    }

    /** Dynamic no-op proxy for an interface: primitives get defaults, self-returns chain. */
    static Object noopProxy(Class<?> iface) {
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, new NoopHandler());
    }

    private static final class NoopHandler implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            Class<?> rt = method.getReturnType();
            String name = method.getName();
            if (args == null || args.length == 0) {
                if (name.equals("toString") && rt == String.class) return "mc-ai-mcp no-op";
                if (name.equals("hashCode") && rt == Integer.TYPE) return System.identityHashCode(proxy);
            }
            if (name.equals("equals") && args != null && args.length == 1 && rt == Boolean.TYPE) {
                return proxy == args[0];
            }
            if (rt == Void.TYPE) return null;
            if (rt.isPrimitive()) {
                if (rt == Boolean.TYPE) return Boolean.FALSE;
                if (rt == Character.TYPE) return Character.valueOf('\0');
                if (rt == Byte.TYPE) return Byte.valueOf((byte) 0);
                if (rt == Short.TYPE) return Short.valueOf((short) 0);
                if (rt == Integer.TYPE) return Integer.valueOf(0);
                if (rt == Long.TYPE) return Long.valueOf(0L);
                if (rt == Float.TYPE) return Float.valueOf(0f);
                if (rt == Double.TYPE) return Double.valueOf(0d);
                return null;
            }
            return rt.isInterface() && rt.isInstance(proxy) ? proxy : null;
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

    /** Dotted path projection over child tags; supports primitive tags (e.g. CustomName) and compounds. */
    private static Object project(Object compound, String path) {
        Object current = compound;
        for (String segment : path.split("\\.")) {
            if (segment.isEmpty()) throw new NbtOps.NbtError("schema", "path must not contain empty segments");
            current = childTag(current, segment);
        }
        return current;
    }

    private static Object childTag(Object compound, String segment) {
        Object child = tryChild(compound, "get", segment);
        if (child == null) child = tryChild(compound, "getCompound", segment);
        if (child == null) {
            throw new NbtOps.NbtError("path_not_found", "no tag at path segment " + segment);
        }
        return child;
    }

    private static Object tryChild(Object compound, String method, String segment) {
        try {
            Method m = compound.getClass().getMethod(method, String.class);
            Object value = m.invoke(compound, segment);
            if (value instanceof java.util.Optional<?> optional) return optional.orElse(null);
            return value;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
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
            return refl.parseSnbt.invoke(null, snbt);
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
            Method get = parsed.getClass().getMethod("get", String.class);
            Method put = compound.getClass().getMethod("put", String.class, Class.forName("net.minecraft.nbt.Tag"));
            for (Object key : keys(parsed)) {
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
            java.util.List<Object> copy = new java.util.ArrayList<>();
            for (Object key : keys(compound)) copy.add(key);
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

    /** Key enumeration for CompoundTag: keySet on 1.21.9+, getAllKeys on legacy. */
    private static Iterable<?> keys(Object tag) throws ReflectiveOperationException {
        try {
            return (Iterable<?>) tag.getClass().getMethod("keySet").invoke(tag);
        } catch (NoSuchMethodException e) {
            return (Iterable<?>) tag.getClass().getMethod("getAllKeys").invoke(tag);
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
            return refl.readEntity(handle, reporter);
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
            Object compound = refl.readBlockEntity(blockEntity, refl.lookupProvider(world));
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
                refl.writeBlockEntity(stashed[0], compound, refl.lookupProvider(world));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                throw new NbtOps.NbtError("nbt_failed", "block entity write failed: " + message(e));
            }
            return;
        }
        Entity entity = findEntity(target);
        if (entity == null) throw new NbtOps.NbtError("unknown_entity", "entity disappeared before write");
        try {
            Object handle = entity.getClass().getMethod("getHandle").invoke(entity);
            refl.writeEntity(handle, compound);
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
