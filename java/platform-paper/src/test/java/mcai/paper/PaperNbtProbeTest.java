package mcai.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Probe selection and the no-op ProblemReporter proxy, exercised with fake
 * NMS-shaped classes so no live server (or NMS jar) is needed.
 */
class PaperNbtProbeTest {
    // ---- fake NMS types: modern shapes (1.21.9+) ----

    interface ValueOutput { }

    interface ValueInput { }

    interface ProblemReporter { }

    interface Provider { }

    public static final class CompoundTag {
        public CompoundTag() { }

        public CompoundTag merge(CompoundTag other) {
            return this;
        }

        public java.util.Optional<CompoundTag> getCompound(String key) {
            return java.util.Optional.empty();
        }

        @Override
        public String toString() {
            return "{}";
        }
    }

    public static final class TagValueOutput {
        public static TagValueOutput createWithoutContext(ProblemReporter reporter) {
            return new TagValueOutput();
        }

        public CompoundTag buildResult() {
            return new CompoundTag();
        }
    }

    public static final class TagValueInput {
        public static ValueInput createGlobal(ProblemReporter reporter, CompoundTag compound) {
            return null;
        }

        public static ValueInput create(ProblemReporter reporter, Provider provider, CompoundTag compound) {
            return null;
        }
    }

    public static final class ModernEntity {
        public void saveWithoutId(ValueOutput output) { }

        public void load(ValueInput input) { }
    }

    public static final class ModernBlockEntity {
        public CompoundTag saveWithFullMetadata(Provider provider) {
            return new CompoundTag();
        }

        public void saveWithFullMetadata(ValueOutput output) { }

        public void loadWithComponents(ValueInput input) { }

        public void setChanged() { }
    }

    public static final class ModernTagParser {
        public static CompoundTag parseCompoundFully(String snbt) {
            return new CompoundTag();
        }
    }

    public static final class Level {
        public Provider registryAccess() {
            return null;
        }
    }

    public static final class BlockPos {
        public BlockPos(int x, int y, int z) { }
    }

    // ---- fake NMS types: legacy shapes (1.20.5-1.21.8) ----

    public static final class LegacyEntity {
        public void saveWithoutId(CompoundTag tag) { }

        public void load(CompoundTag tag) { }
    }

    public static final class LegacyBlockEntity {
        public CompoundTag saveWithFullMetadata() {
            return new CompoundTag();
        }

        public void loadWithComponents(CompoundTag tag) { }

        public void setChanged() { }
    }

    public static final class LegacyTagParser {
        public static CompoundTag parseCompoundFriendlySNBT(String snbt) {
            return new CompoundTag();
        }
    }

    // ---- mixed shapes used by the fallback test ----

    public static final class DualEntity {
        public void saveWithoutId(ValueOutput output) { }

        public void saveWithoutId(CompoundTag tag) { }

        public void load(ValueInput input) { }

        public void load(CompoundTag tag) { }
    }

    public static final class DualBlockEntity {
        public CompoundTag saveWithFullMetadata(Provider provider) {
            return new CompoundTag();
        }

        public CompoundTag saveWithFullMetadata() {
            return new CompoundTag();
        }

        public void loadWithComponents(ValueInput input) { }

        public void loadWithComponents(CompoundTag tag) { }

        public void setChanged() { }
    }

    public static final class DualTagParser {
        public static CompoundTag parseCompoundFully(String snbt) {
            return new CompoundTag();
        }

        public static CompoundTag parseCompoundFriendlySNBT(String snbt) {
            return new CompoundTag();
        }
    }

    /** Modern-only class missing buildResult so the modern probe must fail. */
    public static final class BrokenTagValueOutput {
        public static BrokenTagValueOutput createWithoutContext(ProblemReporter reporter) {
            return new BrokenTagValueOutput();
        }
    }

    private static PaperNbt.ClassLookup lookup(Map<String, Class<?>> classes) {
        return name -> {
            Class<?> type = classes.get(name);
            if (type == null) throw new ClassNotFoundException(name);
            return type;
        };
    }

    private static Map<String, Class<?>> modernClasses() {
        Map<String, Class<?>> map = new HashMap<>();
        map.put("net.minecraft.world.level.storage.ValueOutput", ValueOutput.class);
        map.put("net.minecraft.world.level.storage.ValueInput", ValueInput.class);
        map.put("net.minecraft.util.ProblemReporter", ProblemReporter.class);
        map.put("net.minecraft.core.HolderLookup$Provider", Provider.class);
        map.put("net.minecraft.nbt.CompoundTag", CompoundTag.class);
        map.put("net.minecraft.world.level.storage.TagValueOutput", TagValueOutput.class);
        map.put("net.minecraft.world.level.storage.TagValueInput", TagValueInput.class);
        map.put("net.minecraft.world.entity.Entity", ModernEntity.class);
        map.put("net.minecraft.world.level.block.entity.BlockEntity", ModernBlockEntity.class);
        map.put("net.minecraft.nbt.TagParser", ModernTagParser.class);
        map.put("net.minecraft.world.level.Level", Level.class);
        map.put("net.minecraft.core.BlockPos", BlockPos.class);
        return map;
    }

    private static Map<String, Class<?>> legacyClasses() {
        Map<String, Class<?>> map = new HashMap<>();
        map.put("net.minecraft.nbt.CompoundTag", CompoundTag.class);
        map.put("net.minecraft.world.entity.Entity", LegacyEntity.class);
        map.put("net.minecraft.world.level.block.entity.BlockEntity", LegacyBlockEntity.class);
        map.put("net.minecraft.nbt.TagParser", LegacyTagParser.class);
        map.put("net.minecraft.core.BlockPos", BlockPos.class);
        return map;
    }

    @Test
    void modernPathIsSelectedWhenValueCodecsResolve() {
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(modernClasses()));
        assertEquals("modern", probe.path);
        assertNotNull(probe.refl);
        assertTrue(probe.status.startsWith("ready - modern"), probe.status);
        assertFalse(probe.status.contains("registry context unavailable"), probe.status);
    }

    @Test
    void legacyPathIsSelectedWhenValueCodecsAreMissing() {
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(legacyClasses()));
        assertEquals("legacy", probe.path);
        assertNotNull(probe.refl);
        assertTrue(probe.status.contains("legacy CompoundTag path"), probe.status);
        assertTrue(probe.status.contains("class net.minecraft.world.level.storage.ValueOutput"), probe.status);
    }

    @Test
    void unavailableReportsTheExactMissingClass() {
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(Map.of()));
        assertNull(probe.refl);
        assertNull(probe.path);
        assertTrue(probe.status.contains("class net.minecraft.world.level.storage.ValueOutput"), probe.status);
        assertTrue(probe.status.contains("class net.minecraft.nbt.CompoundTag"), probe.status);
    }

    @Test
    void modernMethodFailureFallsBackToLegacyWithDetail() {
        Map<String, Class<?>> map = modernClasses();
        map.put("net.minecraft.world.level.storage.TagValueOutput", BrokenTagValueOutput.class);
        map.put("net.minecraft.world.entity.Entity", DualEntity.class);
        map.put("net.minecraft.world.level.block.entity.BlockEntity", DualBlockEntity.class);
        map.put("net.minecraft.nbt.TagParser", DualTagParser.class);
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(map));
        assertEquals("legacy", probe.path);
        assertTrue(probe.status.contains("buildResult"), probe.status);
    }

    @Test
    void modernPathRecordsMissingRegistryContext() {
        Map<String, Class<?>> map = modernClasses();
        map.remove("net.minecraft.world.level.Level");
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(map));
        assertEquals("modern", probe.path);
        assertTrue(probe.status.contains("registry context unavailable"), probe.status);
    }

    @Test
    void missingValueInputMethodIsReportedAsExactMethod() {
        Map<String, Class<?>> map = modernClasses();
        map.put("net.minecraft.world.entity.Entity", LegacyEntity.class);
        map.put("net.minecraft.world.level.block.entity.BlockEntity", DualBlockEntity.class);
        map.put("net.minecraft.nbt.TagParser", DualTagParser.class);
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup(map));
        assertEquals("legacy", probe.path);
        assertTrue(probe.status.contains("saveWithoutId"), probe.status);
        assertTrue(probe.status.contains("ValueOutput"), probe.status);
    }

    @Test
    void probeDegradesWhenTheLookupThrowsLinkageErrors() {
        PaperNbt.ClassLookup lookup = name -> {
            throw new LinkageError("broken " + name);
        };
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup);
        assertNull(probe.refl);
        assertTrue(probe.status.contains("class net.minecraft.world.level.storage.ValueOutput"), probe.status);
        assertTrue(probe.status.contains("class net.minecraft.nbt.CompoundTag"), probe.status);
    }

    @Test
    void probeDegradesWhenTheLookupThrowsRuntimeExceptions() {
        PaperNbt.ClassLookup lookup = name -> {
            throw new IllegalStateException("boom " + name);
        };
        PaperNbt.Probe probe = PaperNbt.Refl.probe(lookup);
        assertNull(probe.refl);
        assertTrue(probe.status.contains("unexpected java.lang.IllegalStateException"), probe.status);
    }

    interface TestReported {
        int count();

        boolean ok();

        long total();

        double ratio();

        String name();

        TestReported child();

        Object payload();

        void report(String problem);
    }

    @Test
    void noopProxyReturnsTypeDefaultsAndChainsSelf() {
        Object proxy = PaperNbt.noopProxy(TestReported.class);
        TestReported reported = (TestReported) proxy;
        assertEquals(0, reported.count());
        assertFalse(reported.ok());
        assertEquals(0L, reported.total());
        assertEquals(0d, reported.ratio(), 0d);
        assertNull(reported.name());
        assertSame(proxy, reported.child());
        assertNull(reported.payload());
        reported.report("never thrown");
        assertNotNull(proxy.toString());
        assertEquals(proxy, proxy);
        assertEquals(proxy.hashCode(), proxy.hashCode());
    }

    static final class FakeTag {
        @Override
        public String toString() {
            return "\"Boss\"";
        }
    }

    static final class FakeCompound {
        public Object get(String key) {
            return "CustomName".equals(key) ? new FakeTag() : null;
        }

        public java.util.Optional<FakeCompound> getCompound(String key) {
            return "Child".equals(key) ? java.util.Optional.of(new FakeCompound()) : java.util.Optional.empty();
        }

        @Override
        public String toString() {
            return "{}";
        }
    }

    @Test
    void projectSupportsPrimitiveAndCompoundTags() throws Exception {
        java.lang.reflect.Method project = PaperNbt.class.getDeclaredMethod("project", Object.class, String.class);
        project.setAccessible(true);
        Object tag = project.invoke(null, new FakeCompound(), "CustomName");
        assertEquals("\"Boss\"", tag.toString());
        Object child = project.invoke(null, new FakeCompound(), "Child");
        assertTrue(child instanceof FakeCompound);
        java.lang.reflect.InvocationTargetException missing = org.junit.jupiter.api.Assertions.assertThrows(
            java.lang.reflect.InvocationTargetException.class,
            () -> project.invoke(null, new FakeCompound(), "Missing"));
        assertTrue(missing.getCause() instanceof mcai.core.control.NbtOps.NbtError);
        assertEquals("path_not_found", ((mcai.core.control.NbtOps.NbtError) missing.getCause()).code());
    }
}
