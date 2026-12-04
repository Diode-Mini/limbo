/*
 * Vulkan capability probe.
 *
 * Limbo renders the guest through DXVK, and DXVK 3.2 refuses to initialise
 * unless the driver provides Vulkan 1.3, a set of mandatory features and a
 * handful of device extensions (see dxvk_device_info.cpp:
 * DxvkDeviceCapabilities::checkDeviceCompatibility).  On top of that the
 * vmvga output path needs VK_KHR_surface + VK_EXT_headless_surface and the
 * device needs VK_KHR_swapchain.
 *
 * Whether a given driver satisfies that cannot be guessed from the board or
 * chip name: the same SoC can ship with or without the extensions, and a
 * driver update can change it.  So the answer is queried at runtime, for the
 * platform driver and for every package the user imports.
 *
 * Two entry points:
 *   nativeProbe()        - platform driver, loaded through /system/lib64/libvulkan.so
 *   nativeProbeDriver()  - a specific library, addressed the way Limbo loads it
 *                          at render time (ICD entry or Android HAL module)
 *
 * Both return the same string array; see the IDX_* indices below.
 */

#include <android/dlext.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/memfd.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#include <vulkan/vulkan.h>

#define TAG "LimboVkProbe"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define EXPORT __attribute__((visibility("default")))

#define RESULT_LEN 15

enum {
    IDX_STATUS = 0,
    IDX_ERROR,
    IDX_DEVICE_NAME,
    IDX_API_VERSION,
    IDX_DRIVER_VERSION,
    IDX_HAS_SURFACE,
    IDX_HAS_HEADLESS,
    IDX_HAS_SWAPCHAIN,
    IDX_INSTANCE_EXT_COUNT,
    IDX_DEVICE_EXT_COUNT,
    IDX_VENDOR_ID,
    IDX_DEVICE_ID,
    IDX_INSTANCE_EXTS,
    IDX_DEVICE_EXTS,
    IDX_MISSING_CORE_FEATURES
};

/* ------------------------------------------------------------------------- */
/* Android HAL ABI, mirrored from hardware/libhardware/include/hardware.     */
/* The NDK does not expose these types to apps, but a HAL driver expects the */
/* exact layout, so keep the copies byte for byte identical.                 */
/* ------------------------------------------------------------------------- */

typedef struct hw_module_t hw_module_t;
typedef struct hw_device_t hw_device_t;

typedef struct hw_module_methods_t {
    int (*open)(const hw_module_t *module, const char *id, hw_device_t **device);
} hw_module_methods_t;

struct hw_module_t {
    uint32_t tag;
    uint16_t module_api_version;
    uint16_t hal_api_version;
    const char *id;
    const char *name;
    const char *author;
    hw_module_methods_t *methods;
    void *dso;
    uint64_t reserved[32 - 7];
};

struct hw_device_t {
    uint32_t tag;
    uint32_t version;
    hw_module_t *module;
    uint64_t reserved[12];
    int (*close)(hw_device_t *device);
};

typedef struct vulkan_device_t {
    hw_device_t common;
    PFN_vkGetInstanceProcAddr get_instance_proc_addr;
} vulkan_device_t;

_Static_assert(sizeof(hw_module_t) == 248, "hw_module_t layout mismatch");
_Static_assert(sizeof(hw_device_t) == 120, "hw_device_t layout mismatch");
_Static_assert(sizeof(vulkan_device_t) == 128, "vulkan_device_t layout mismatch");

#define HWVULKAN_DEVICE_0 "vk0"

/* ------------------------------------------------------------------------- */
/* Driver loading                                                            */
/* ------------------------------------------------------------------------- */

/* Implemented in driver_loader.c; it also preloads the platform-private
 * libraries (libcutils.so, libhardware.so) that HAL packages depend on. */
extern void *limbo_open_driver(const char *path, const char *tag);
extern const char *limbo_loader_error(void);

/* ------------------------------------------------------------------------- */
/* Probe                                                                     */
/* ------------------------------------------------------------------------- */

typedef struct ProbeData {
    char device_name[256];
    char api_version[48];
    uint32_t api_version_raw;
    uint32_t vendor_id;
    uint32_t device_id;
    uint64_t driver_version;
    int has_surface;
    int has_headless;
    int has_swapchain;
    uint32_t instance_ext_count;
    uint32_t device_ext_count;
    char *instance_exts;
    char *device_exts;
    char missing_core[1024];
    char error[512];
} ProbeData;

static int list_contains(const VkExtensionProperties *props, uint32_t count,
                         const char *name)
{
    uint32_t i;

    for (i = 0; i < count; i++) {
        if (strcmp(props[i].extensionName, name) == 0)
            return 1;
    }
    return 0;
}

/* Joins the names with '|' so one JNI string carries the whole list. */
static char *join_extensions(const VkExtensionProperties *props, uint32_t count)
{
    size_t total = 1;
    uint32_t i;
    char *buffer;
    char *out;

    if (props == NULL || count == 0)
        return NULL;

    for (i = 0; i < count; i++)
        total += strlen(props[i].extensionName) + 1;

    buffer = (char *)malloc(total);
    if (buffer == NULL)
        return NULL;

    out = buffer;
    for (i = 0; i < count; i++) {
        size_t length = strlen(props[i].extensionName);

        if (i != 0)
            *out++ = '|';
        memcpy(out, props[i].extensionName, length);
        out += length;
    }
    *out = '\0';
    return buffer;
}

static VkExtensionProperties *enumerate_extensions(
        PFN_vkEnumerateInstanceExtensionProperties instance_fn,
        PFN_vkEnumerateDeviceExtensionProperties device_fn,
        VkPhysicalDevice physical_device,
        uint32_t *out_count)
{
    uint32_t count = 0;
    VkExtensionProperties *props;
    VkResult result;

    *out_count = 0;
    if (instance_fn != NULL)
        result = instance_fn(NULL, &count, NULL);
    else if (device_fn != NULL)
        result = device_fn(physical_device, NULL, &count, NULL);
    else
        return NULL;

    if (result != VK_SUCCESS || count == 0)
        return NULL;

    props = (VkExtensionProperties *)calloc(count, sizeof(*props));
    if (props == NULL)
        return NULL;

    if (instance_fn != NULL)
        result = instance_fn(NULL, &count, props);
    else
        result = device_fn(physical_device, NULL, &count, props);

    if (result != VK_SUCCESS && result != VK_INCOMPLETE) {
        free(props);
        return NULL;
    }

    *out_count = count;
    return props;
}

/*
 * The mandatory core features from DXVK's getFeatureList().  Only the
 * entries marked "true" there are checked; optional ones would produce
 * noise for drivers that are perfectly usable.
 */
static void collect_missing_core(const VkPhysicalDeviceFeatures *features,
                                 char *out, size_t out_size)
{
    struct CoreFeature {
        const char *name;
        VkBool32 supported;
    } items[] = {
            {"depthBiasClamp", features->depthBiasClamp},
            {"depthClamp", features->depthClamp},
            {"dualSrcBlend", features->dualSrcBlend},
            {"fillModeNonSolid", features->fillModeNonSolid},
            {"fragmentStoresAndAtomics", features->fragmentStoresAndAtomics},
            {"fullDrawIndexUint32", features->fullDrawIndexUint32},
            {"geometryShader", features->geometryShader},
            {"imageCubeArray", features->imageCubeArray},
            {"independentBlend", features->independentBlend},
            {"multiDrawIndirect", features->multiDrawIndirect},
            {"multiViewport", features->multiViewport},
            {"occlusionQueryPrecise", features->occlusionQueryPrecise},
            {"robustBufferAccess", features->robustBufferAccess},
            {"sampleRateShading", features->sampleRateShading},
            {"samplerAnisotropy", features->samplerAnisotropy},
            {"shaderClipDistance", features->shaderClipDistance},
            {"shaderCullDistance", features->shaderCullDistance},
            {"shaderImageGatherExtended", features->shaderImageGatherExtended},
            {"shaderInt16", features->shaderInt16},
            {"shaderInt64", features->shaderInt64},
            {"shaderSampledImageArrayDynamicIndexing",
             features->shaderSampledImageArrayDynamicIndexing},
            {"textureCompressionBC", features->textureCompressionBC},
    };
    size_t used = 0;
    size_t i;
    size_t count = sizeof(items) / sizeof(items[0]);

    out[0] = '\0';
    for (i = 0; i < count; i++) {
        size_t length;

        if (items[i].supported)
            continue;

        length = strlen(items[i].name);
        if (used + length + 2 >= out_size)
            break;
        if (used != 0)
            out[used++] = ',';
        memcpy(out + used, items[i].name, length);
        used += length;
        out[used] = '\0';
    }
}

static VkResult create_instance(PFN_vkCreateInstance create,
                                uint32_t api_version, VkInstance *out)
{
    VkApplicationInfo app;
    VkInstanceCreateInfo info;

    memset(&app, 0, sizeof(app));
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "Limbo";
    app.applicationVersion = 1;
    app.pEngineName = "Limbo";
    app.engineVersion = 1;
    app.apiVersion = api_version;

    memset(&info, 0, sizeof(info));
    info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    info.pApplicationInfo = &app;

    return create(&info, NULL, out);
}

/*
 * Enumerates everything through an already resolved get_instance_proc_addr.
 * Used for the platform loader and for imported drivers alike.
 */
static void probe_with_proc(PFN_vkGetInstanceProcAddr get_proc, ProbeData *out)
{
    PFN_vkCreateInstance create;
    PFN_vkDestroyInstance destroy = NULL;
    PFN_vkEnumerateInstanceExtensionProperties enum_instance;
    PFN_vkEnumeratePhysicalDevices enum_devices;
    PFN_vkGetPhysicalDeviceProperties get_properties;
    PFN_vkGetPhysicalDeviceFeatures get_features;
    PFN_vkEnumerateDeviceExtensionProperties enum_device_ext;
    VkInstance instance = VK_NULL_HANDLE;
    VkExtensionProperties *instance_ext = NULL;
    VkExtensionProperties *device_ext = NULL;
    VkPhysicalDevice *devices = NULL;
    VkResult result;
    uint32_t count = 0;

    create = (PFN_vkCreateInstance)get_proc(NULL, "vkCreateInstance");
    if (create == NULL) {
        snprintf(out->error, sizeof(out->error),
                 "驱动没有 vkCreateInstance");
        return;
    }

    result = create_instance(create, VK_API_VERSION_1_1, &instance);
    if (result != VK_SUCCESS)
        result = create_instance(create, VK_API_VERSION_1_0, &instance);
    if (result != VK_SUCCESS) {
        snprintf(out->error, sizeof(out->error),
                 "vkCreateInstance 失败 (VkResult %d)", (int)result);
        return;
    }

    destroy = (PFN_vkDestroyInstance)get_proc(instance, "vkDestroyInstance");
    enum_instance = (PFN_vkEnumerateInstanceExtensionProperties)
            get_proc(instance, "vkEnumerateInstanceExtensionProperties");
    enum_devices = (PFN_vkEnumeratePhysicalDevices)
            get_proc(instance, "vkEnumeratePhysicalDevices");
    get_properties = (PFN_vkGetPhysicalDeviceProperties)
            get_proc(instance, "vkGetPhysicalDeviceProperties");
    get_features = (PFN_vkGetPhysicalDeviceFeatures)
            get_proc(instance, "vkGetPhysicalDeviceFeatures");
    enum_device_ext = (PFN_vkEnumerateDeviceExtensionProperties)
            get_proc(instance, "vkEnumerateDeviceExtensionProperties");

    if (enum_instance != NULL) {
        instance_ext = enumerate_extensions(enum_instance, NULL, NULL, &count);
        out->instance_ext_count = count;
        out->instance_exts = join_extensions(instance_ext, count);
        out->has_surface = list_contains(instance_ext, count, "VK_KHR_surface");
        out->has_headless = list_contains(instance_ext, count,
                                          "VK_EXT_headless_surface");
    }

    if (enum_devices != NULL &&
        enum_devices(instance, &count, NULL) == VK_SUCCESS && count > 0) {
        devices = (VkPhysicalDevice *)calloc(count, sizeof(*devices));
        if (devices != NULL && enum_devices(instance, &count, devices) == VK_SUCCESS) {
            VkPhysicalDeviceProperties props;
            VkPhysicalDeviceFeatures features;

            memset(&props, 0, sizeof(props));
            memset(&features, 0, sizeof(features));
            if (get_properties != NULL) {
                get_properties(devices[0], &props);
                snprintf(out->device_name, sizeof(out->device_name), "%s",
                         props.deviceName);
                out->api_version_raw = props.apiVersion;
                out->vendor_id = props.vendorID;
                out->device_id = props.deviceID;
                out->driver_version = props.driverVersion;
                snprintf(out->api_version, sizeof(out->api_version),
                         "%u.%u.%u",
                         VK_API_VERSION_MAJOR(props.apiVersion),
                         VK_API_VERSION_MINOR(props.apiVersion),
                         VK_API_VERSION_PATCH(props.apiVersion));
            }
            if (get_features != NULL) {
                get_features(devices[0], &features);
                collect_missing_core(&features, out->missing_core,
                                     sizeof(out->missing_core));
            }

            if (enum_device_ext != NULL) {
                uint32_t ext_count = 0;

                device_ext = enumerate_extensions(NULL, enum_device_ext,
                                                  devices[0], &ext_count);
                out->device_ext_count = ext_count;
                out->device_exts = join_extensions(device_ext, ext_count);

                if (list_contains(device_ext, ext_count,
                                  "VK_EXT_headless_surface"))
                    out->has_headless = 1;
                if (list_contains(device_ext, ext_count, "VK_KHR_swapchain"))
                    out->has_swapchain = 1;
            }
        }
    }

    if (devices != NULL)
        free(devices);
    if (instance_ext != NULL)
        free(instance_ext);
    if (device_ext != NULL)
        free(device_ext);
    if (instance != VK_NULL_HANDLE && destroy != NULL)
        destroy(instance, NULL);
}

static jobjectArray make_result(JNIEnv *env, ProbeData *probe)
{
    jclass string_class;
    jobjectArray result;
    char number[32];

    string_class = (*env)->FindClass(env, "java/lang/String");
    if (string_class == NULL)
        return NULL;
    result = (*env)->NewObjectArray(env, RESULT_LEN, string_class, NULL);
    if (result == NULL)
        return NULL;

    if (probe->error[0] != '\0') {
        jstring status = (*env)->NewStringUTF(env, "error");
        jstring error = (*env)->NewStringUTF(env, probe->error);

        if (status != NULL)
            (*env)->SetObjectArrayElement(env, result, IDX_STATUS, status);
        if (error != NULL)
            (*env)->SetObjectArrayElement(env, result, IDX_ERROR, error);
        LOGW("%s", probe->error);
        return result;
    }

    #define PUT(idx, value) do {                                  \
        jstring s_ = (*env)->NewStringUTF(env, (value));           \
        if (s_ != NULL) {                                          \
            (*env)->SetObjectArrayElement(env, result, (idx), s_); \
            (*env)->DeleteLocalRef(env, s_);                       \
        }                                                          \
    } while (0)

    PUT(IDX_STATUS, "ok");
    PUT(IDX_ERROR, "");
    PUT(IDX_DEVICE_NAME, probe->device_name);
    PUT(IDX_API_VERSION, probe->api_version);
    snprintf(number, sizeof(number), "%llu",
             (unsigned long long)probe->driver_version);
    PUT(IDX_DRIVER_VERSION, number);
    PUT(IDX_HAS_SURFACE, probe->has_surface ? "1" : "0");
    PUT(IDX_HAS_HEADLESS, probe->has_headless ? "1" : "0");
    PUT(IDX_HAS_SWAPCHAIN, probe->has_swapchain ? "1" : "0");
    snprintf(number, sizeof(number), "%u", probe->instance_ext_count);
    PUT(IDX_INSTANCE_EXT_COUNT, number);
    snprintf(number, sizeof(number), "%u", probe->device_ext_count);
    PUT(IDX_DEVICE_EXT_COUNT, number);
    snprintf(number, sizeof(number), "%u", probe->vendor_id);
    PUT(IDX_VENDOR_ID, number);
    snprintf(number, sizeof(number), "%u", probe->device_id);
    PUT(IDX_DEVICE_ID, number);
    PUT(IDX_INSTANCE_EXTS, probe->instance_exts != NULL
            ? probe->instance_exts : "");
    PUT(IDX_DEVICE_EXTS, probe->device_exts != NULL
            ? probe->device_exts : "");
    PUT(IDX_MISSING_CORE_FEATURES, probe->missing_core);

    #undef PUT

    LOGI("driver: %s, api %s, vendor 0x%04x, headless=%d surface=%d "
         "swapchain=%d, missing core: %s",
         probe->device_name, probe->api_version, probe->vendor_id,
         probe->has_headless, probe->has_surface, probe->has_swapchain,
         probe->missing_core[0] != '\0' ? probe->missing_core : "none");
    return result;
}

static void free_probe(ProbeData *probe)
{
    free(probe->instance_exts);
    free(probe->device_exts);
}

/* ---- platform driver ---------------------------------------------------- */

JNIEXPORT jobjectArray JNICALL
Java_com_max2idea_android_limbo_driver_DriverProbe_nativeProbe(
        JNIEnv *env, jclass clazz)
{
    ProbeData probe;
    void *library;
    PFN_vkGetInstanceProcAddr get_proc;
    jobjectArray result;

    (void)clazz;
    memset(&probe, 0, sizeof(probe));

    library = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (library == NULL)
        library = dlopen("/system/lib64/libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (library == NULL) {
        snprintf(probe.error, sizeof(probe.error),
                 "无法加载系统 Vulkan loader: %s", dlerror());
        return make_result(env, &probe);
    }

    get_proc = (PFN_vkGetInstanceProcAddr)
            dlsym(library, "vkGetInstanceProcAddr");
    if (get_proc == NULL) {
        snprintf(probe.error, sizeof(probe.error),
                 "loader 没有 vkGetInstanceProcAddr");
    } else {
        probe_with_proc(get_proc, &probe);
    }

    dlclose(library);
    result = make_result(env, &probe);
    free_probe(&probe);
    return result;
}

/* ---- imported driver ---------------------------------------------------- */

JNIEXPORT jobjectArray JNICALL
Java_com_max2idea_android_limbo_driver_DriverProbe_nativeProbeDriver(
        JNIEnv *env, jclass clazz, jstring path_string)
{
    ProbeData probe;
    const char *path;
    void *handle;
    PFN_vkGetInstanceProcAddr get_proc = NULL;
    jobjectArray result;

    (void)clazz;
    memset(&probe, 0, sizeof(probe));

    if (path_string == NULL) {
        snprintf(probe.error, sizeof(probe.error), "驱动路径为空");
        return make_result(env, &probe);
    }

    path = (*env)->GetStringUTFChars(env, path_string, NULL);
    if (path == NULL) {
        snprintf(probe.error, sizeof(probe.error), "无法读取驱动路径");
        return make_result(env, &probe);
    }

    handle = limbo_open_driver(path, "libvulkan_probe_driver.so");
    if (handle == NULL) {
        snprintf(probe.error, sizeof(probe.error), "无法加载驱动: %s",
                 limbo_loader_error());
        (*env)->ReleaseStringUTFChars(env, path_string, path);
        return make_result(env, &probe);
    }

    /* Same preference order as the render path: ICD first, HAL second. */
    get_proc = (PFN_vkGetInstanceProcAddr)
            dlsym(handle, "vk_icdGetInstanceProcAddr");
    if (get_proc == NULL)
        get_proc = (PFN_vkGetInstanceProcAddr)
                dlsym(handle, "vkGetInstanceProcAddr");

    if (get_proc == NULL) {
        hw_module_t *module = (hw_module_t *)dlsym(handle, "HMI");
        vulkan_device_t *device = NULL;

        if (module == NULL || module->methods == NULL ||
            module->methods->open == NULL) {
            snprintf(probe.error, sizeof(probe.error),
                     "驱动既没有 ICD 入口也没有 HAL 入口");
        } else if (module->methods->open(module, HWVULKAN_DEVICE_0,
                                         (hw_device_t **)&device) != 0 ||
                   device == NULL) {
            snprintf(probe.error, sizeof(probe.error),
                     "HAL open(vk0) 失败");
        } else {
            get_proc = device->get_instance_proc_addr;
            if (get_proc == NULL)
                snprintf(probe.error, sizeof(probe.error),
                         "HAL 没有 get_instance_proc_addr");
        }
    }

    if (get_proc != NULL)
        probe_with_proc(get_proc, &probe);

    (*env)->ReleaseStringUTFChars(env, path_string, path);
    dlclose(handle);

    result = make_result(env, &probe);
    free_probe(&probe);
    return result;
}
