/*
 * Runtime capability check for a Vulkan driver.
 *
 * The probe reports what a driver exposes; it does not decide whether the
 * user is allowed to pick it.  Vendors word and expose the same capability
 * differently, and the Android system loader does not always surface every
 * ICD extension, so a missing name in this list is a hint, not a verdict.
 *
 * The only hard failure is a driver that cannot be loaded, cannot create a
 * Vulkan instance, or enumerates no physical device at all.  Everything
 * else - Vulkan 1.3, surface extensions, DXVK's device extensions, optional
 * core features - is reported as an advisory so the user can still try the
 * driver and fall back manually if it does not work.
 */

package com.max2idea.android.limbo.driver;

import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class DriverProbe {

    private static final String TAG = "DriverProbe";

    /* Instance extensions without which the off-screen output cannot exist. */
    private static final String EXT_SURFACE = "VK_KHR_surface";
    private static final String EXT_HEADLESS = "VK_EXT_headless_surface";

    /*
     * Device extensions that DXVK 3.2 marks as required
     * (dxvk_device_info.cpp, getFeatureList).  VK_KHR_swapchain is not in
     * that table because it is implied by the WSI setup, but DXVK cannot
     * present without it.
     */
    private static final List<String> REQUIRED_DEVICE = Arrays.asList(
            "VK_KHR_swapchain",
            "VK_EXT_depth_clip_enable",
            "VK_EXT_robustness2",
            "VK_KHR_maintenance5",
            "VK_KHR_maintenance6",
            "VK_KHR_load_store_op_none");

    /*
     * Extensions DXVK knows about but can work without.  They are reported
     * as a hint, not as a failure: missing transform feedback or a custom
     * border colour only limits some D3D9 titles.
     */
    private static final List<String> OPTIONAL_DEVICE = Arrays.asList(
            "VK_EXT_transform_feedback",
            "VK_EXT_vertex_attribute_divisor",
            "VK_EXT_custom_border_color",
            "VK_EXT_depth_bias_control",
            "VK_EXT_memory_budget",
            "VK_EXT_memory_priority",
            "VK_EXT_non_seamless_cube_map",
            "VK_EXT_shader_stencil_export",
            "VK_EXT_swapchain_maintenance1",
            "VK_EXT_attachment_feedback_loop_layout",
            "VK_EXT_border_color_swizzle",
            "VK_EXT_line_rasterization",
            "VK_EXT_multi_draw",
            "VK_EXT_shader_module_identifier",
            "VK_EXT_sample_locations",
            "VK_EXT_graphics_pipeline_library",
            "VK_EXT_hdr_metadata",
            "VK_EXT_conservative_rasterization",
            "VK_EXT_fragment_shader_interlock",
            "VK_EXT_extended_dynamic_state3",
            "VK_EXT_descriptor_buffer",
            "VK_EXT_descriptor_heap",
            "VK_EXT_dynamic_rendering_unused_attachments",
            "VK_EXT_pageable_device_local_memory",
            "VK_EXT_present_timing",
            "VK_KHR_calibrated_timestamps",
            "VK_KHR_device_fault",
            "VK_KHR_dynamic_rendering_local_read",
            "VK_KHR_incremental_present",
            "VK_KHR_maintenance7",
            "VK_KHR_maintenance8",
            "VK_KHR_maintenance9",
            "VK_KHR_maintenance10",
            "VK_KHR_maintenance11",
            "VK_KHR_pipeline_library",
            "VK_KHR_present_id",
            "VK_KHR_present_id2",
            "VK_KHR_present_wait",
            "VK_KHR_present_wait2",
            "VK_KHR_shader_float_controls2",
            "VK_KHR_shader_subgroup_uniform_control_flow",
            "VK_KHR_shader_untyped_pointers",
            "VK_KHR_swapchain_maintenance1",
            "VK_KHR_swapchain_mutable_format",
            "VK_KHR_unified_image_layouts");

    /* DXVK 3.2 requires this at instance creation time. */
    private static final int MIN_API_VERSION = 0x00403000; /* 1.3.0 */

    private static boolean loadTried;
    private static boolean loaded;

    private DriverProbe() {
    }

    public static final class Result {
        public boolean ok;
        public String error = "";
        public String deviceName = "";
        public String apiVersion = "";
        public int apiVersionRaw;
        public long driverVersion;
        public int vendorId;
        public int deviceId;
        public boolean hasSurface;
        public boolean hasHeadless;
        public boolean hasSwapchain;
        public int instanceExtensions;
        public int deviceExtensions;

        public List<String> instanceExtensionList = new ArrayList<>();
        public List<String> deviceExtensionList = new ArrayList<>();
        public List<String> missingCoreFeatures = new ArrayList<>();

        public boolean hasInstanceExtension(String name) {
            return instanceExtensionList.contains(name);
        }

        public boolean hasDeviceExtension(String name) {
            return deviceExtensionList.contains(name);
        }

        /** True when the reported API version is at least the DXVK minimum. */
        public boolean hasRequiredApiVersion() {
            if (apiVersionRaw != 0)
                return apiVersionRaw >= MIN_API_VERSION;
            return compareVersion(apiVersion, "1.3") >= 0;
        }

        public String vendorName() {
            switch (vendorId) {
                case 0x5143:
                    return "Qualcomm";
                case 0x13B5:
                    return "ARM";
                case 0x1010:
                    return "Imagination";
                case 0x1002:
                    return "AMD";
                case 0x10DE:
                    return "NVIDIA";
                case 0x8086:
                    return "Intel";
                case 0x1AE0:
                    return "Google";
                case 0x10005:
                    return "Mesa";
                default:
                    return vendorId != 0 ? String.format("0x%04X", vendorId) : "";
            }
        }

        /** True when at least one physical device was enumerated. */
        public boolean hasDevice() {
            return deviceName != null && !deviceName.isEmpty();
        }

        /**
         * Pieces that genuinely make the driver unusable: no device to
         * render on.  Extension and feature gaps are deliberately not in
         * this list - see {@link #missingAdvisory()}.
         */
        public List<String> missingRequired() {
            List<String> missing = new ArrayList<>();
            if (!ok)
                return missing;
            if (!hasDevice())
                missing.add("物理设备");
            return missing;
        }

        /**
         * Everything the probe would like to see but cannot demand.  The
         * platform loader under-reports on some vendors, and a name-level
         * mismatch does not mean the capability is absent, so these are
         * shown as a warning instead of disabling the entry.
         */
        public List<String> missingAdvisory() {
            List<String> missing = new ArrayList<>();
            if (!ok)
                return missing;
            if (!hasRequiredApiVersion())
                missing.add("Vulkan 1.3");
            if (!hasInstanceExtension(EXT_SURFACE))
                missing.add(EXT_SURFACE);
            if (!hasInstanceExtension(EXT_HEADLESS))
                missing.add(EXT_HEADLESS);
            for (String extension : REQUIRED_DEVICE) {
                if (!hasDeviceExtension(extension))
                    missing.add(extension);
            }
            missing.addAll(missingCoreFeatures);
            return missing;
        }

        public List<String> missingOptional() {
            List<String> missing = new ArrayList<>();
            for (String extension : OPTIONAL_DEVICE) {
                if (!hasDeviceExtension(extension))
                    missing.add(extension);
            }
            return missing;
        }

        /**
         * Pickable unless the probe itself failed or there is no device.
         * Advisory gaps do not disqualify a driver.
         */
        public boolean usableForVmvga() {
            return ok && hasDevice();
        }
    }

    public static synchronized boolean available() {
        if (!loadTried) {
            loadTried = true;
            try {
                System.loadLibrary("gpu_probe");
                loaded = true;
            } catch (Throwable t) {
                Log.w(TAG, "probe library unavailable: " + t);
            }
        }
        return loaded;
    }

    /** Probes the driver installed by the device firmware. */
    public static Result probePlatform() {
        return run(null);
    }

    /** Probes a library, addressed the way Limbo loads it at render time. */
    public static Result probeDriver(String path) {
        return run(path);
    }

    private static Result run(String path) {
        Result result = new Result();
        if (!available()) {
            result.error = "探测库不可用";
            return result;
        }
        try {
            String[] raw = path == null ? nativeProbe()
                    : nativeProbeDriver(path);
            if (raw == null || raw.length < 15) {
                result.error = "探测没有返回结果";
                return result;
            }
            result.ok = "ok".equals(raw[0]);
            result.error = text(raw[1]);
            result.deviceName = text(raw[2]);
            result.apiVersion = text(raw[3]);
            result.apiVersionRaw = parseApiVersion(result.apiVersion);
            result.driverVersion = parseLong(raw[4]);
            result.hasSurface = "1".equals(raw[5]);
            result.hasHeadless = "1".equals(raw[6]);
            result.hasSwapchain = "1".equals(raw[7]);
            result.instanceExtensions = parseInt(raw[8]);
            result.deviceExtensions = parseInt(raw[9]);
            result.vendorId = parseInt(raw[10]);
            result.deviceId = parseInt(raw[11]);
            result.instanceExtensionList = split(raw[12]);
            result.deviceExtensionList = split(raw[13]);
            result.missingCoreFeatures = splitComma(raw[14]);
        } catch (Throwable t) {
            result.ok = false;
            result.error = String.valueOf(t);
            Log.w(TAG, "probe failed: " + t);
        }
        return result;
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static List<String> split(String value) {
        List<String> out = new ArrayList<>();
        if (value == null || value.isEmpty())
            return out;
        for (String item : value.split("\\|")) {
            if (!item.isEmpty())
                out.add(item);
        }
        return out;
    }

    private static List<String> splitComma(String value) {
        List<String> out = new ArrayList<>();
        if (value == null || value.isEmpty())
            return out;
        for (String item : value.split(",")) {
            if (!item.isEmpty())
                out.add(item);
        }
        return out;
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return 0;
        }
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (Exception e) {
            return 0;
        }
    }

    private static int parseApiVersion(String version) {
        String[] parts = version.split("\\.");
        if (parts.length < 2)
            return 0;
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = Integer.parseInt(parts[1]);
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            return (major << 22) | (minor << 12) | patch;
        } catch (Exception e) {
            return 0;
        }
    }

    private static int compareVersion(String version, String minimum) {
        int[] left = parseParts(version);
        int[] right = parseParts(minimum);
        for (int i = 0; i < 2; i++) {
            if (left[i] != right[i])
                return left[i] < right[i] ? -1 : 1;
        }
        return 0;
    }

    private static int[] parseParts(String version) {
        int[] out = new int[]{0, 0};
        String[] parts = version.split("\\.");
        for (int i = 0; i < Math.min(2, parts.length); i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (Exception ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static native String[] nativeProbe();

    private static native String[] nativeProbeDriver(String path);
}
