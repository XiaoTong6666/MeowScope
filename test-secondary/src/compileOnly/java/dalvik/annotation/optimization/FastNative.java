package dalvik.annotation.optimization;

/** Compile-only descriptor; Android's boot class supplies the runtime annotation. */
@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
@java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
public @interface FastNative {}
