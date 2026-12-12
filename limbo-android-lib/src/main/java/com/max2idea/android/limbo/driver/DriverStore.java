/*
 * Driver package store for Limbo.
 *
 * Eden/Winlator style GPU driver packages are ordinary zip files with a
 * meta.json descriptor and one shared object next to it:
 *
 *   meta.json
 *   vulkan.ad07xx.so
 *
 * This class imports such a package into the app's private directory,
 * keeps the descriptor for display, and remembers which driver the user
 * selected.  The built-in Turnip library and the platform driver are
 * exposed as virtual entries so the driver screen can list one uniform
 * set of choices.
 */

package com.max2idea.android.limbo.driver;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import com.max2idea.android.limbo.files.FileUtils;
import com.max2idea.android.limbo.machine.ArchDefinitions;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public final class DriverStore {

    private static final String TAG = "DriverStore";

    /** Virtual entry: the driver installed in /vendor. */
    public static final String ID_SYSTEM = "system";
    /** Virtual entry: the Turnip build shipped inside the APK. */
    public static final String ID_BUILTIN = "builtin";

    private static final String PREFS = "limbo_drivers";
    private static final String KEY_SELECTED = "selected";
    private static final String DIR_NAME = "drivers";

    private DriverStore() {
    }

    public static final class DriverInfo {
        public String id;
        public String name;
        public String version;
        public String vendor;
        public String description;
        public String author;
        public String libraryName;
        public int minApi;
        public boolean removable;
        /** Set by the runtime probe: vmvga needs a headless surface. */
        public boolean usableForVmvga;
        public boolean system;
        public boolean builtin;
        public File library;
        /** True once this entry has an actual probe result behind it. */
        public boolean probed;
        public List<String> missingRequired = new ArrayList<>();
        public List<String> missingOptional = new ArrayList<>();
        /** Extension/feature names the probe did not see, but which do not
         * disqualify the driver: vendors expose the same capability under
         * different names and the platform loader may hide ICD extensions. */
        public List<String> missingAdvisory = new ArrayList<>();

        public boolean isUser() {
            return !system && !builtin;
        }
    }

    /* --------------------------------------------------------------------- */
    /* Paths                                                                 */
    /* --------------------------------------------------------------------- */

    public static File rootDir(Context context) {
        File dir = new File(context.getFilesDir(), DIR_NAME);
        if (!dir.exists())
            dir.mkdirs();
        return dir;
    }

    public static File driverDir(Context context, String id) {
        return new File(rootDir(context), id);
    }

    private static File descriptorFile(Context context, String id) {
        return new File(driverDir(context, id), "driver.json");
    }

    /* --------------------------------------------------------------------- */
    /* Listing                                                               */
    /* --------------------------------------------------------------------- */

    public static List<DriverInfo> list(Context context) {
        List<DriverInfo> result = new ArrayList<>();
        result.add(systemDriver(context));
        result.add(builtinDriver(context));

        File[] dirs = rootDir(context).listFiles();
        if (dirs != null) {
            List<DriverInfo> users = new ArrayList<>();
            for (File dir : dirs) {
                if (!dir.isDirectory())
                    continue;
                DriverInfo info = load(context, dir.getName());
                if (info != null)
                    users.add(info);
            }
            Collections.sort(users, (a, b) -> {
                long ta = driverDir(context, a.id).lastModified();
                long tb = driverDir(context, b.id).lastModified();
                return Long.compare(tb, ta);
            });
            result.addAll(users);
        }
        return result;
    }

    /**
     * Virtual entry for the driver that ships with the device.
     *
     * <p>Whether it can feed vmvga is decided by an actual Vulkan probe
     * (see {@link DriverProbe}), never by the board or chip name: the same
     * SoC family can ship drivers with or without the headless surface, and
     * a system update can change the answer.</p>
     */
    public static DriverInfo systemDriver(Context context) {
        DriverInfo info = new DriverInfo();
        info.id = ID_SYSTEM;
        info.system = true;
        info.removable = false;
        info.library = findSystemVulkanLibrary();

        DriverProbe.Result probe = cachedSystemProbe(context);
        info.name = probe != null && !TextUtils.isEmpty(probe.deviceName)
                ? probe.deviceName : "系统 GPU 驱动";

        if (info.library == null) {
            info.version = "未找到";
            info.description = "系统里没有可用的 Vulkan 驱动";
            info.usableForVmvga = false;
            return info;
        }

        if (probe == null) {
            info.version = "Vulkan 未知";
            info.description = "系统 Vulkan 驱动，vmvga 自动使用";
            info.usableForVmvga = true;
            return info;
        }

        if (!probe.ok) {
            info.version = "Vulkan 未知";
            info.description = "检测失败：" + probe.error;
            info.usableForVmvga = false;
            return info;
        }

        info.version = "Vulkan " + probe.apiVersion;
        info.vendor = probe.vendorName();
        info.probed = true;
        info.missingRequired = probe.missingRequired();
        info.missingOptional = probe.missingOptional();
        List<String> advisory = probe.missingAdvisory();
        info.missingAdvisory = advisory;
        if (!probe.usableForVmvga()) {
            info.description = "检测失败：驱动没有可用的物理设备";
            info.usableForVmvga = false;
        } else if (advisory.isEmpty()) {
            info.description = "扩展齐全，可用于 vmvga";
            info.usableForVmvga = true;
        } else {
            /*
             * Vendors expose the same capability under different names and
             * the platform loader under-reports on some ROMs.  Do not turn
             * a name-level gap into "unusable": tell the user what the probe
             * did not see and let them decide.
             */
            info.description = "可用（探测未列出 " + summarize(advisory)
                    + "，如出现异常可切回内置驱动）";
            info.usableForVmvga = true;
        }
        return info;
    }

    public static DriverInfo builtinDriver(Context context) {
        DriverInfo info = new DriverInfo();
        info.id = ID_BUILTIN;
        info.name = "Mesa Turnip Driver";
        info.version = "Vulkan 1.4";
        info.vendor = "Mesa";
        info.description = "Limbo 内置驱动，随应用分发";
        info.builtin = true;
        info.removable = false;
        info.usableForVmvga = true;
        info.library = new File(FileUtils.getNativeLibDir(context),
                "libvulkan_freedreno.so");
        return info;
    }

    public static DriverInfo find(Context context, String id) {
        if (id == null)
            return null;
        if (ID_SYSTEM.equals(id))
            return systemDriver(context);
        if (ID_BUILTIN.equals(id))
            return builtinDriver(context);
        return load(context, id);
    }

    private static DriverInfo load(Context context, String id) {
        File descriptor = descriptorFile(context, id);
        if (!descriptor.isFile())
            return null;
        try {
            JSONObject json = new JSONObject(readAll(descriptor));
            DriverInfo info = new DriverInfo();
            info.id = id;
            info.name = json.optString("name", "Imported driver");
            info.version = json.optString("version", "");
            info.vendor = json.optString("vendor", "");
            info.description = json.optString("description", "");
            info.author = json.optString("author", "");
            info.libraryName = json.optString("libraryName", "driver.so");
            info.minApi = json.optInt("minApi", 0);
            info.removable = true;
            info.usableForVmvga = Build.VERSION.SDK_INT >= info.minApi;
            info.library = new File(driverDir(context, id),
                    new File(info.libraryName).getName());
            if (!info.library.isFile())
                return null;

            /* A driver package is only trusted after the device reported its
             * Vulkan surface; without that, a package that looks fine can
             * still leave DXVK without a swapchain. */
            DriverProbe.Result probe = cachedDriverProbe(context, id);
            if (probe != null) {
                info.probed = true;
                info.missingRequired = probe.missingRequired();
                info.missingOptional = probe.missingOptional();
                List<String> advisory = probe.missingAdvisory();
                info.missingAdvisory = advisory;
                if (!probe.ok) {
                    info.description = "检测失败：" + probe.error;
                    info.usableForVmvga = false;
                } else if (!probe.usableForVmvga()) {
                    info.description = "检测失败：驱动没有可用的物理设备";
                    info.usableForVmvga = false;
                } else if (advisory.isEmpty()) {
                    info.description = "扩展齐全，可用于 vmvga";
                    info.usableForVmvga = true;
                } else {
                    info.description = "可用（探测未列出 " + summarize(advisory)
                            + "，如出现异常可切回内置驱动）";
                    info.usableForVmvga = true;
                }
            } else if (TextUtils.isEmpty(info.description)) {
                info.description = "尚未检测";
            }
            return info;
        } catch (Exception e) {
            Log.w(TAG, "could not read driver " + id + ": " + e);
            return null;
        }
    }

    /* --------------------------------------------------------------------- */
    /* Selection                                                             */
    /* --------------------------------------------------------------------- */

    public static String getSelectedId(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = prefs.getString(KEY_SELECTED, ID_BUILTIN);
        if (find(context, id) == null)
            id = ID_BUILTIN;
        return id;
    }

    public static DriverInfo getSelected(Context context) {
        return find(context, getSelectedId(context));
    }

    public static void select(Context context, String id) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SELECTED, id).apply();
    }

    /* --------------------------------------------------------------------- */
    /* Import / removal                                                      */
    /* --------------------------------------------------------------------- */

    /*
     * Packages may bundle helper libraries (libdrm, libc++_shared) next to
     * the driver.  Without meta.json the first .so is not necessarily the
     * Vulkan driver, so prefer the names every package family uses.
     */
    private static String pickLibrary(List<String> libraries) {
        for (String name : libraries) {
            String lower = name.toLowerCase();
            if (lower.contains("vulkan") && !lower.contains("limbo"))
                return name;
        }
        for (String name : libraries) {
            String lower = name.toLowerCase();
            if (lower.contains("freedreno") || lower.contains("adreno"))
                return name;
        }
        return libraries.get(0);
    }

    public static DriverInfo importPackage(Context context, Uri uri) throws IOException {
        File temp = File.createTempFile("driver-", ".zip", context.getCacheDir());
        try {
            try (InputStream in = context.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(temp)) {
                if (in == null)
                    throw new IOException("无法读取所选文件");
                copy(in, out);
            }
            return importPackage(context, temp);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        }
    }

    public static DriverInfo importPackage(Context context, File zip) throws IOException {
        JSONObject meta = null;
        String wantedLibrary = null;
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        File target = driverDir(context, id);
        List<String> libraries = new ArrayList<>();

        try (ZipInputStream zin = new ZipInputStream(new java.io.BufferedInputStream(
                new java.io.FileInputStream(zip)))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (entry.isDirectory())
                    continue;
                String base = new File(entry.getName()).getName();
                if ("meta.json".equalsIgnoreCase(base)) {
                    meta = new JSONObject(readAll(zin));
                    wantedLibrary = meta.optString("libraryName", null);
                } else if (base.toLowerCase().endsWith(".so")) {
                    if (!target.exists())
                        target.mkdirs();
                    File library = new File(target, base);
                    try (OutputStream out = new FileOutputStream(library)) {
                        copy(zin, out);
                    }
                    libraries.add(base);
                }
            }
        } catch (Exception e) {
            deleteRecursive(target);
            throw new IOException("驱动包解析失败: " + e.getMessage(), e);
        }

        if (libraries.isEmpty()) {
            deleteRecursive(target);
            throw new IOException("驱动包里没有 .so 文件");
        }

        if (meta == null) {
            meta = new JSONObject();
            try {
                meta.put("name", zip.getName());
            } catch (org.json.JSONException ignored) {
                /* JSONObject with a single string key cannot fail here. */
            }
        }

        String libraryName = wantedLibrary != null
                ? new File(wantedLibrary).getName() : pickLibrary(libraries);
        if (!libraries.contains(libraryName))
            libraryName = libraries.get(0);

        try {
            JSONObject descriptor = new JSONObject();
            descriptor.put("name", meta.optString("name", zip.getName()));
            descriptor.put("version", meta.optString("driverVersion",
                    meta.optString("version", "")));
            descriptor.put("vendor", meta.optString("vendor", ""));
            descriptor.put("description", meta.optString("description", ""));
            descriptor.put("author", meta.optString("author", ""));
            descriptor.put("libraryName", libraryName);
            descriptor.put("minApi", meta.optInt("minApi", 0));
            descriptor.put("source", zip.getName());
            writeAll(descriptorFile(context, id), descriptor.toString(2));
            writeAll(new File(target, "meta.json"), meta.toString(2));
        } catch (Exception e) {
            deleteRecursive(target);
            throw new IOException("驱动描述写入失败: " + e.getMessage(), e);
        }

        DriverInfo info = load(context, id);
        if (info == null) {
            deleteRecursive(target);
            throw new IOException("驱动安装失败");
        }

        /*
         * Check the package immediately so an incompatible driver is marked
         * before the user boots a VM with it.  This runs on the import worker
         * thread; the probe loads the library into this process the same way
         * the renderer will.
         */
        DriverProbe.Result probe = DriverProbe.probeDriver(
                info.library.getAbsolutePath());
        saveDriverProbe(context, info, probe);
        DriverInfo checked = load(context, id);
        return checked != null ? checked : info;
    }

    public static void remove(Context context, String id) {
        DriverInfo info = find(context, id);
        if (info == null || !info.removable)
            return;
        deleteRecursive(driverDir(context, id));
        if (id.equals(getSelectedId(context)))
            select(context, ID_BUILTIN);
    }

    /* --------------------------------------------------------------------- */
    /* Environment                                                           */
    /* --------------------------------------------------------------------- */

    /**
     * Chooses the renderer driver from the GPU itself, with no user input:
     * Qualcomm Adreno runs the bundled Mesa Turnip build, everything else
     * (Mali, PowerVR, ...) goes through the platform Vulkan HAL.
     *
     * <p>Turnip is freedreno: it talks to kgsl and has no support for any
     * other kernel driver, so it is pointless on a non-Adreno part.  The
     * platform HAL on an Adreno device is the vendor blob, which on most
     * ROMs lacks the headless surface DXVK needs, hence the split.</p>
     */
    public static DriverInfo autoDriver(Context context) {
        if (ArchDefinitions.isAdrenoGpu()) {
            DriverInfo turnip = builtinDriver(context);
            if (turnip.library != null && turnip.library.isFile())
                return turnip;
            /* Broken install (stripped ABI): fall through to the platform
             * driver instead of leaving vmvga without an ICD. */
        }
        return systemDriver(context);
    }

    /**
     * Writes the ICD manifest consumed by the bundled Khronos loader and
     * exports LIMBO_VULKAN_DRIVER for the HAL bridge.  Returns the selected
     * driver, or null when nothing usable is configured.
     */
    public static DriverInfo prepareVulkan(Context context) {
        DriverInfo selected = autoDriver(context);
        if (selected == null)
            selected = builtinDriver(context);

        File manifest = new File(new File(context.getCacheDir(), "limbo"),
                "vulkan_icd.json");
        try {
            String libraryPath = null;
            String apiVersion = "1.4.0";
            boolean useShim = false;

            if (selected.builtin) {
                File library = new File(FileUtils.getNativeLibDir(context),
                        "libvulkan_freedreno.so");
                if (library.isFile())
                    libraryPath = library.getAbsolutePath();
                apiVersion = "1.4.354";
            } else if (selected.isUser()) {
                File shim = new File(FileUtils.getNativeLibDir(context),
                        "libvulkan_hal_shim.so");
                if (shim.isFile() && selected.library != null && selected.library.isFile()) {
                    libraryPath = shim.getAbsolutePath();
                    apiVersion = normalizeApiVersion(selected.version);
                    useShim = true;
                } else {
                    /* The imported package disappeared behind our back; fall
                     * back to the bundled build instead of leaving DXVK
                     * without an ICD. */
                    File library = new File(FileUtils.getNativeLibDir(context),
                            "libvulkan_freedreno.so");
                    if (library.isFile())
                        libraryPath = library.getAbsolutePath();
                    apiVersion = "1.4.354";
                }
            } else {
                /*
                 * Platform driver.  It is a HAL library just like the
                 * AdrenoTools packages, so it goes through the same bridge.
                 * This is the path every non-Adreno device takes; missing
                 * extension names in the probe are not a reason to override
                 * it, because vendors name the same capability differently
                 * and the platform loader is not a faithful mirror of the
                 * ICD.
                 */
                File shim = new File(FileUtils.getNativeLibDir(context),
                        "libvulkan_hal_shim.so");
                DriverProbe.Result probe = cachedSystemProbe(context);
                if (shim.isFile() && selected.library != null
                        && selected.library.isFile()) {
                    libraryPath = shim.getAbsolutePath();
                    useShim = true;
                    apiVersion = probe != null && probe.ok
                            && !TextUtils.isEmpty(probe.apiVersion)
                            ? probe.apiVersion : "1.3.0";
                } else {
                    /* No platform HAL to bridge to.  Do not fall back to
                     * Turnip here: this branch is only reached on a
                     * non-Adreno part, where freedreno cannot open a
                     * device at all.  Leaving libraryPath null clears the
                     * ICD instead of pointing it at a driver that will
                     * fail to enumerate. */
                    Log.w(TAG, "no platform Vulkan HAL available to bridge to");
                }
            }

            /* The bundled Turnip build only speaks Adreno.  Everything else
             * (imported packages, the platform driver) is vendor neutral. */
            if (libraryPath == null
                    || (selected.builtin && !ArchDefinitions.isAdrenoGpu())) {
                manifest.delete();
                android.system.Os.unsetenv("LIMBO_VULKAN_ICD");
                android.system.Os.unsetenv("LIMBO_VULKAN_DRIVER");
                return null;
            }

            JSONObject icd = new JSONObject();
            icd.put("file_format_version", "1.0.0");
            JSONObject entry = new JSONObject();
            entry.put("library_path", libraryPath);
            entry.put("api_version", apiVersion);
            icd.put("ICD", entry);

            File dir = manifest.getParentFile();
            if (dir != null && !dir.exists())
                dir.mkdirs();
            writeAll(manifest, icd.toString(2));
            Log.i(TAG, "Vulkan ICD -> " + libraryPath + " (api " + apiVersion
                    + (useShim ? ", HAL bridge" : ", direct") + ", gpu "
                    + (ArchDefinitions.isAdrenoGpu() ? "adreno" : "other")
                    + ")");
            android.system.Os.setenv("LIMBO_VULKAN_ICD",
                    manifest.getAbsolutePath(), true);

            if (useShim) {
                android.system.Os.setenv("LIMBO_VULKAN_DRIVER",
                        selected.library.getAbsolutePath(), true);
            } else {
                android.system.Os.unsetenv("LIMBO_VULKAN_DRIVER");
            }
            return selected;
        } catch (Throwable t) {
            Log.w(TAG, "could not prepare the Vulkan configuration: " + t);
            return null;
        }
    }

    /**
     * Points the bundled Vulkan loader at the software driver shipped in the
     * APK (Mesa lavapipe, the Vulkan front end of llvmpipe).
     *
     * <p>This is the "software rendering" switch of the VMware SVGA 3D
     * adapter.  It ignores the GPU completely: the ICD is always the copy of
     * lavapipe in the native library directory, so it works on phones whose
     * Turnip build is too old, whose vendor driver lacks
     * {@code VK_EXT_headless_surface}, or which have no usable Vulkan driver
     * at all.  The guest still sees the same SVGA II device; only the host
     * side of DXVK changes.</p>
     *
     * @return true when the manifest was written; false when the library is
     *         missing (then the caller falls back to the normal selection).
     */
    public static boolean prepareSoftwareVulkan(Context context) {
        File library = new File(FileUtils.getNativeLibDir(context),
                "libvulkan_lvp.so");
        if (!library.isFile()) {
            Log.w(TAG, "software Vulkan requested, but libvulkan_lvp.so is missing");
            return false;
        }

        File manifest = new File(new File(context.getCacheDir(), "limbo"),
                "vulkan_icd.json");
        try {
            JSONObject icd = new JSONObject();
            icd.put("file_format_version", "1.0.0");
            JSONObject entry = new JSONObject();
            entry.put("library_path", library.getAbsolutePath());
            entry.put("api_version", "1.4.0");
            icd.put("ICD", entry);

            writeAll(manifest, icd.toString(2));
            android.system.Os.setenv("LIMBO_VULKAN_ICD",
                    manifest.getAbsolutePath(), true);
            android.system.Os.unsetenv("LIMBO_VULKAN_DRIVER");
            Log.i(TAG, "Vulkan ICD -> " + library.getAbsolutePath()
                    + " (software, lavapipe)");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "could not prepare the software Vulkan driver: " + t);
            return false;
        }
    }

    private static String normalizeApiVersion(String version) {
        if (version == null)
            return "1.4.0";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?").matcher(version);
        if (!m.find())
            return "1.4.0";
        String patch = m.group(3) != null ? m.group(3) : "0";
        return m.group(1) + "." + m.group(2) + "." + patch;
    }

    /* --------------------------------------------------------------------- */
    /* Platform driver discovery and probing                                 */
    /* --------------------------------------------------------------------- */

    private static final String KEY_SYSTEM_PROBE = "system_probe";
    private static final String KEY_SYSTEM_PROBE_TIME = "system_probe_time";

    /*
     * Vendors disagree on both the directory and the file name of the
     * Vulkan HAL (vulkan.adreno.so, vulkan.mali.so, ...), so scan instead of
     * assuming one path.  The hardware name from ro.hardware.vulkan is only
     * used to pick between several candidates.
     */
    private static final String[] VULKAN_DIRS = {
            "/vendor/lib64/hw",
            "/odm/lib64/hw",
            "/vendor/lib64",
            "/system/lib64/hw",
    };

    public static File findSystemVulkanLibrary() {
        String preferred = systemProperty("ro.hardware.vulkan");
        File fallback = null;

        /*
         * Directory listing is not guaranteed: on some builds the app can
         * read /vendor/lib64/hw but cannot enumerate it.  When the platform
         * names its Vulkan HAL, probe that file directly first.
         */
        if (!TextUtils.isEmpty(preferred)) {
            for (String dir : VULKAN_DIRS) {
                File candidate = new File(dir, "vulkan." + preferred + ".so");
                if (candidate.isFile())
                    return candidate;
            }
        }

        for (String dir : VULKAN_DIRS) {
            File[] files = new File(dir).listFiles();
            if (files == null)
                continue;
            for (File file : files) {
                String name = file.getName();
                if (!name.startsWith("vulkan.") || !name.endsWith(".so")
                        || !file.isFile())
                    continue;
                if (!TextUtils.isEmpty(preferred)
                        && name.equals("vulkan." + preferred + ".so"))
                    return file;
                if (fallback == null)
                    fallback = file;
            }
            if (fallback != null)
                return fallback;
        }
        return fallback;
    }

    private static String systemProperty(String key) {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = cls.getMethod("get", String.class,
                    String.class);
            Object value = get.invoke(null, key, "");
            return value instanceof String ? (String) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final int PROBE_CACHE_VERSION = 2;

    private static JSONObject probeToJson(DriverProbe.Result probe) throws Exception {
        JSONObject json = new JSONObject();
        json.put("v", PROBE_CACHE_VERSION);
        json.put("ok", probe.ok);
        json.put("error", probe.error);
        json.put("device", probe.deviceName);
        json.put("api", probe.apiVersion);
        json.put("driverVersion", probe.driverVersion);
        json.put("vendorId", probe.vendorId);
        json.put("deviceId", probe.deviceId);
        json.put("surface", probe.hasSurface);
        json.put("headless", probe.hasHeadless);
        json.put("swapchain", probe.hasSwapchain);
        json.put("missingCore", TextUtils.join(",", probe.missingCoreFeatures));
        json.put("instanceList", TextUtils.join("|", probe.instanceExtensionList));
        json.put("deviceList", TextUtils.join("|", probe.deviceExtensionList));
        return json;
    }

    private static DriverProbe.Result probeFromJson(JSONObject json) {
        /* Entries written by an older build carry a different verdict
         * model, and some only cached counters.  Treat them as absent so
         * the driver is probed again with the current rules. */
        if (!json.has("instanceList") || !json.has("deviceList")
                || json.optInt("v", 0) < PROBE_CACHE_VERSION)
            return null;

        DriverProbe.Result probe = new DriverProbe.Result();
        probe.ok = json.optBoolean("ok", false);
        probe.error = json.optString("error", "");
        probe.deviceName = json.optString("device", "");
        probe.apiVersion = json.optString("api", "");
        probe.apiVersionRaw = parseApiVersionString(probe.apiVersion);
        probe.driverVersion = json.optLong("driverVersion", 0);
        probe.vendorId = json.optInt("vendorId", 0);
        probe.deviceId = json.optInt("deviceId", 0);
        probe.hasSurface = json.optBoolean("surface", false);
        probe.hasHeadless = json.optBoolean("headless", false);
        probe.hasSwapchain = json.optBoolean("swapchain", false);
        probe.missingCoreFeatures = splitList(json.optString("missingCore", ""), ",");
        probe.instanceExtensionList = splitList(
                json.optString("instanceList", ""), "\\|");
        probe.deviceExtensionList = splitList(
                json.optString("deviceList", ""), "\\|");
        probe.instanceExtensions = probe.instanceExtensionList.size();
        probe.deviceExtensions = probe.deviceExtensionList.size();
        return probe;
    }

    private static List<String> splitList(String raw, String separator) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty())
            return out;
        for (String item : raw.split(separator)) {
            if (!item.isEmpty())
                out.add(item);
        }
        return out;
    }

    private static int parseApiVersionString(String version) {
        String[] parts = version.split("\\.");
        if (parts.length < 2)
            return 0;
        try {
            return (Integer.parseInt(parts[0]) << 22)
                    | (Integer.parseInt(parts[1]) << 12)
                    | (parts.length > 2 ? Integer.parseInt(parts[2]) : 0);
        } catch (Exception e) {
            return 0;
        }
    }

    /** Short, readable form of a missing-piece list for the card text. */
    public static String summarize(List<String> items) {
        if (items == null || items.isEmpty())
            return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < items.size() && i < 3; i++) {
            if (i != 0)
                out.append("、");
            out.append(items.get(i));
        }
        if (items.size() > 3)
            out.append(" 等 ").append(items.size()).append(" 项");
        return out.toString();
    }

    public static void saveSystemProbe(Context context, DriverProbe.Result probe) {
        if (probe == null)
            return;
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_SYSTEM_PROBE, probeToJson(probe).toString())
                    .putLong(KEY_SYSTEM_PROBE_TIME, System.currentTimeMillis())
                    .apply();
        } catch (Exception e) {
            Log.w(TAG, "could not cache the probe result: " + e);
        }
    }

    /** Last probe result, or null when the platform driver was never probed. */
    public static DriverProbe.Result cachedSystemProbe(Context context) {
        String raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SYSTEM_PROBE, null);
        if (raw == null || raw.isEmpty())
            return null;
        try {
            return probeFromJson(new JSONObject(raw));
        } catch (Exception e) {
            return null;
        }
    }

    /** Milliseconds since the platform driver was last probed, 0 if never. */
    public static long systemProbeAge(Context context) {
        long last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_SYSTEM_PROBE_TIME, 0);
        return last == 0 ? 0 : System.currentTimeMillis() - last;
    }

    private static File probeFile(Context context, String id) {
        return new File(driverDir(context, id), "probe.json");
    }

    /** Stores the probe result next to an imported driver. */
    public static void saveDriverProbe(Context context, DriverInfo info,
                                       DriverProbe.Result probe) {
        if (info == null || probe == null || !info.isUser())
            return;
        try {
            writeAll(probeFile(context, info.id), probeToJson(probe).toString(2));
        } catch (Exception e) {
            Log.w(TAG, "could not cache the driver probe: " + e);
        }
    }

    private static DriverProbe.Result cachedDriverProbe(Context context, String id) {
        File file = probeFile(context, id);
        if (!file.isFile())
            return null;
        try {
            return probeFromJson(new JSONObject(readAll(file)));
        } catch (Exception e) {
            return null;
        }
    }

    /* --------------------------------------------------------------------- */
    /* Helpers                                                               */
    /* --------------------------------------------------------------------- */

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        int read;
        while ((read = in.read(buffer)) > 0)
            out.write(buffer, 0, read);
    }

    private static String readAll(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            return readAll(in);
        }
    }

    private static String readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        copy(in, out);
        return out.toString("UTF-8");
    }

    private static void writeAll(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists())
            parent.mkdirs();
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes("UTF-8"));
        }
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists())
            return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children)
                deleteRecursive(child);
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
