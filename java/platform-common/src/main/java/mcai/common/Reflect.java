package mcai.common;

import java.lang.reflect.Method;

/**
 * Minimal reflective call bridge for version-floored code (Yarn/Mojmap renames).
 * Args are matched by assignability; primitive parameters are matched via
 * wrappers. Returns null when no overload matches.
 */
public final class Reflect {
    private Reflect() {}

    public static Object call(Object target, String[] names, Object... args) {
        if (target == null) return null;
        for (String name : names) {
            for (Method m : target.getClass().getMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] types = m.getParameterTypes();
                if (types.length != args.length) continue;
                boolean ok = true;
                for (int i = 0; i < args.length && ok; i++) {
                    if (args[i] == null) {
                        ok = !types[i].isPrimitive();
                    } else {
                        ok = wrap(types[i]).isInstance(args[i]);
                    }
                }
                if (!ok) continue;
                try {
                    m.setAccessible(true);
                    return m.invoke(target, args);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e.getMessage());
                }
            }
        }
        return null;
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == long.class) return Long.class;
        if (type == int.class) return Integer.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == boolean.class) return Boolean.class;
        if (type == char.class) return Character.class;
        return type;
    }
}
