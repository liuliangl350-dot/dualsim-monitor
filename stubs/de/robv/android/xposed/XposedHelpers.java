package de.robv.android.xposed;

/** 编译期桩，不进 dex。 */
public final class XposedHelpers {
    public static java.lang.reflect.Method findMethodExact(String className, ClassLoader cl, String methodName, Object... parameterTypes) { return null; }
    public static java.lang.reflect.Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes) { return null; }
    public static void findAndHookMethod(String className, ClassLoader cl, String methodName, Object... parameterTypesAndCallback) { }
    public static void findAndHookMethod(Class<?> clazz, String methodName, Object... parameterTypesAndCallback) { }
    public static Object callMethod(Object obj, String methodName, Object... args) { return null; }
    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) { return null; }
    public static Object getObjectField(Object obj, String name) { return null; }
    public static void setObjectField(Object obj, String name, Object value) { }
    public static Class<?> findClass(String className, ClassLoader cl) { return null; }
    public static Object newInstance(Class<?> clazz, Object... args) { return null; }
}
