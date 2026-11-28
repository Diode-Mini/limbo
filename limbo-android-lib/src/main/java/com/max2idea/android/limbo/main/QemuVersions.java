package com.max2idea.android.limbo.main;

/**
 * Helpers for the two QEMU runtimes shipped in the same APK.
 *
 * <p>11.1.1 is the default runtime. 2.9.1 is kept only because its TCG is much
 * faster for DOS-era guests.</p>
 *
 * <p>Machines are namespaced by a suffix on the machine name instead of an
 * extra database column: {@code -1111} for 11.1.1 and {@code -291} for 2.9.1.
 * Machines created before this feature existed have no suffix at all and are
 * therefore treated as 11.1.1, which is exactly the required default.</p>
 */
public final class QemuVersions {

    private QemuVersions() {
    }

    public static String current() {
        return LimboSettingsManager.getQemuVersion(LimboApplication.getInstance());
    }

    public static boolean isLegacy() {
        return Config.QEMU_VERSION_29.equals(current());
    }

    public static String suffixOf(String version) {
        return Config.QEMU_VERSION_29.equals(version)
                ? Config.QEMU_SUFFIX_29 : Config.QEMU_SUFFIX_11;
    }

    public static String suffix() {
        return suffixOf(current());
    }

    /** Appends the current runtime suffix unless the name already carries one. */
    public static String withSuffix(String baseName) {
        if (baseName == null)
            return null;
        String trimmed = baseName.trim();
        if (trimmed.endsWith(Config.QEMU_SUFFIX_11) || trimmed.endsWith(Config.QEMU_SUFFIX_29))
            return trimmed;
        return trimmed + suffix();
    }

    /** Machines without a suffix predate the feature and belong to 11.1.1. */
    public static String versionOfMachine(String machineName) {
        if (machineName != null && machineName.endsWith(Config.QEMU_SUFFIX_29))
            return Config.QEMU_VERSION_29;
        return Config.QEMU_VERSION_11;
    }

    public static boolean belongsToCurrentRuntime(String machineName) {
        return versionOfMachine(machineName).equals(current());
    }

    public static String displayName(String machineName) {
        if (machineName == null)
            return null;
        if (machineName.endsWith(Config.QEMU_SUFFIX_29))
            return machineName.substring(0, machineName.length() - Config.QEMU_SUFFIX_29.length());
        if (machineName.endsWith(Config.QEMU_SUFFIX_11))
            return machineName.substring(0, machineName.length() - Config.QEMU_SUFFIX_11.length());
        return machineName;
    }

    /** The 2.9.1 build only contains the x86_64 system emulator. */
    public static boolean supportsArch(Config.Arch arch) {
        return arch == Config.Arch.x86 || arch == Config.Arch.x86_64;
    }
}
