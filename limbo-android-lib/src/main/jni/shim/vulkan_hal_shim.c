/*
 * Adreno driver bridge for Limbo.
 *
 * Winlator/Eden style driver packages ("adpkg"/"wcp") ship a Vulkan HAL
 * library: it exports the "HMI" hardware module symbol and nothing else.
 * Limbo's bundled Khronos loader (libvulkan_limbo.so) on the other hand
 * loads ICDs, i.e. it resolves vk_icdGetInstanceProcAddr.  This shim
 * presents the ICD entry points and forwards them to whatever interface
 * the selected driver actually implements.
 *
 * The driver is loaded lazily, when the loader asks for the first entry
 * point.  Its path is taken from LIMBO_VULKAN_DRIVER, which the Java side
 * exports before QEMU starts.
 */

#include <android/dlext.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/memfd.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#define TAG "LimboVkShim"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#if defined(__GNUC__)
#define VK_EXPORT __attribute__((visibility("default")))
#else
#define VK_EXPORT
#endif

typedef void (*PFN_vkVoidFunction)(void);
typedef void *VkInstance;
typedef int32_t VkResult;

typedef PFN_vkVoidFunction (*PFN_vkGetInstanceProcAddr)(VkInstance instance,
                                                       const char *pName);
typedef PFN_vkVoidFunction (*PFN_vk_icdGetInstanceProcAddr)(VkInstance instance,
                                                           const char *pName);

#define VK_SUCCESS 0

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

static void *g_handle;
static PFN_vk_icdGetInstanceProcAddr g_icd_gipa;
static PFN_vkGetInstanceProcAddr g_hal_gipa;
static int g_state; /* 0 = untouched, 1 = ready, -1 = failed */

/*
 * The driver itself is opened by driver_loader.c, which also preloads the
 * platform-private libraries (libcutils.so, libhardware.so) that imported
 * HAL packages link against.
 */
extern void *limbo_open_driver(const char *path, const char *tag);
extern const char *limbo_loader_error(void);

static void ensure_loaded(void)
{
    const char *path;
    void *handle;
    hw_module_t *module;
    vulkan_device_t *device = NULL;
    int err;

    if (g_state != 0)
        return;

    path = getenv("LIMBO_VULKAN_DRIVER");
    if (path == NULL || path[0] == '\0') {
        LOGE("LIMBO_VULKAN_DRIVER is not set");
        g_state = -1;
        return;
    }

    handle = limbo_open_driver(path, "libvulkan_imported_driver.so");
    if (handle == NULL) {
        LOGE("could not load Vulkan driver %s: %s", path,
             limbo_loader_error());
        g_state = -1;
        return;
    }
    g_handle = handle;

    /* Prefer the ICD interface when the package provides one; imported
     * Mesa builds and Limbo's own Turnip library take this branch. */
    g_icd_gipa = (PFN_vk_icdGetInstanceProcAddr)
        dlsym(handle, "vk_icdGetInstanceProcAddr");
    if (g_icd_gipa != NULL) {
        LOGI("driver %s speaks ICD", path);
        g_state = 1;
        return;
    }

    /* Other packages, including all AdrenoTools builds, only export the
     * hardware module.  Open device "vk0" and use its proc address. */
    module = (hw_module_t *)dlsym(handle, "HMI");
    if (module == NULL || module->methods == NULL ||
        module->methods->open == NULL) {
        LOGE("driver %s has neither ICD nor HMI entry points", path);
        g_state = -1;
        return;
    }

    err = module->methods->open(module, HWVULKAN_DEVICE_0,
                                (hw_device_t **)&device);
    if (err != 0 || device == NULL) {
        LOGE("HMI open(vk0) failed: %d", err);
        g_state = -1;
        return;
    }

    g_hal_gipa = device->get_instance_proc_addr;
    if (g_hal_gipa == NULL) {
        LOGE("HAL device has no get_instance_proc_addr");
        g_state = -1;
        return;
    }

    LOGI("driver %s speaks HAL (%s)", path,
         module->name != NULL ? module->name : "?");
    g_state = 1;
}

/* ------------------------------------------------------------------------- */
/* ICD entry points                                                          */
/* ------------------------------------------------------------------------- */

VK_EXPORT PFN_vkVoidFunction vk_icdGetInstanceProcAddr(VkInstance instance,
                                                      const char *pName)
{
    ensure_loaded();

    if (g_icd_gipa != NULL)
        return g_icd_gipa(instance, pName);
    if (g_hal_gipa != NULL)
        return g_hal_gipa(instance, pName);
    return NULL;
}

VK_EXPORT VkResult vk_icdNegotiateLoaderICDInterfaceVersion(uint32_t *pVersion)
{
    /* Interface version 5 is understood by every loader Limbo ships, and
     * the HAL path does not care about the number. */
    if (pVersion != NULL)
        *pVersion = 5;
    return VK_SUCCESS;
}

VK_EXPORT PFN_vkVoidFunction vk_icdGetPhysicalDeviceProcAddr(
        VkInstance instance, const char *pName)
{
    (void)instance;
    (void)pName;
    /* Returning NULL makes the loader fall back to
     * vk_icdGetInstanceProcAddr, which both backends implement. */
    return NULL;
}
