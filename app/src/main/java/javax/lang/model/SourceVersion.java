package javax.lang.model;

/**
 * Narrow Android compatibility enum for ECJ 3.38 FileSystem's RELEASE_12 capability probe.
 * Android has no java.compiler module. This is not a JSR-269 implementation: the controller
 * always uses -proc:none and flat Android jars, never annotation processors or JDK modules.
 * Kept only in the controller APK, never in script compilation inputs or output bundles.
 */
public enum SourceVersion {
    RELEASE_0,
    RELEASE_1,
    RELEASE_2,
    RELEASE_3,
    RELEASE_4,
    RELEASE_5,
    RELEASE_6,
    RELEASE_7,
    RELEASE_8,
    RELEASE_9,
    RELEASE_10,
    RELEASE_11,
    RELEASE_12,
    RELEASE_13,
    RELEASE_14,
    RELEASE_15,
    RELEASE_16,
    RELEASE_17
}
