/*
 * Minimal libSDL2-2.0.so.0 ABI shim for DXVK's Vulkan WSI on headless hosts.
 *
 * DXVK's native WSI backend dlopen()s "libSDL2-2.0.so.0" at runtime and only
 * uses the sixteen entry points below.  Inside an Android app sandbox there is
 * no SDL2 with that soname, and even if there were, SDL_Vulkan_CreateSurface
 * would try to build a platform surface out of an ANativeWindow that QEMU does
 * not own.  This object therefore:
 *
 *   - carries the soname DXVK looks for, so bionic resolves its dlopen() to
 *     this already-loaded library;
 *   - answers the SDL display/window queries from the virtual framebuffer
 *     size that QEMU feeds in through limbo_dxvk_wsi_resize();
 *   - returns a VK_EXT_headless_surface from SDL_Vulkan_CreateSurface().
 *
 * QEMU (hw/display/vmware_vga_dxvk_wsi.c) loads this library, hands it the
 * Vulkan loader handle and then hands the returned window token to DXVK.
 *
 * Build:
 *   $CC -shared -fPIC -O2 -fvisibility=hidden \
 *       -Wl,-soname,libSDL2-2.0.so.0 -o libdxvk_wsi_shim.so dxvk_wsi_shim.c
 */

#define _GNU_SOURCE 1

#include <dlfcn.h>
#include <stdint.h>
#include <stddef.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>

#define SHIM_EXPORT __attribute__((visibility("default")))

#define SHIM_WINDOW_MAGIC 0x4c574d31u /* 'LWM1' */
#define SHIM_PIXELFORMAT_32BPP 0x10002004u
#define SHIM_REFRESH_RATE 60
#define SHIM_VK_KHR_SURFACE "VK_KHR_surface"
#define SHIM_VK_EXT_HEADLESS_SURFACE "VK_EXT_headless_surface"
#define SHIM_VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT 1000256000u

typedef struct {
    uint32_t format;
    int w;
    int h;
    int refresh_rate;
    void *driverdata;
} ShimDisplayMode;

typedef struct {
    int x;
    int y;
    int w;
    int h;
} ShimRect;

typedef struct {
    uint32_t magic;
    int width;
    int height;
} ShimWindow;

typedef struct {
    uint32_t sType;
    const void *pNext;
    uint32_t flags;
} ShimHeadlessSurfaceCreateInfo;

typedef int32_t (*ShimCreateHeadlessSurface)(
    void *instance, const ShimHeadlessSurfaceCreateInfo *create_info,
    const void *allocator, uint64_t *surface);

static void *shim_vulkan;
static void *shim_loader;
static void *(*shim_get_instance_proc_addr)(void *instance, const char *name);
static const char *shim_error = "";
static ShimWindow shim_window;

static int shim_valid_window(void *window)
{
    ShimWindow *candidate = window;

    return candidate == &shim_window && candidate->magic == SHIM_WINDOW_MAGIC;
}

static void shim_log(const char *format, ...)
{
    va_list args;

    fputs("DXVK-WSI: ", stderr);
    va_start(args, format);
    vfprintf(stderr, format, args);
    va_end(args);
    fputc('\n', stderr);
}

static void shim_fail(const char *message)
{
    shim_error = message != NULL ? message : "";
    shim_log("failed: %s", shim_error);
}

/*
 * dlopen() the Vulkan loader that DXVK itself uses.
 *
 * QEMU hands us the handle it opened, but that handle is only good for as
 * long as the loader keeps its namespace bookkeeping: bionic may invalidate
 * an entry point lookup on an otherwise live handle, and a handle that
 * travelled through two libraries is exactly where that happens.  Resolving
 * the loader from this module instead keeps the shim independent of how the
 * host passed the reference along.
 *
 * The APK ships the Khronos loader as libvulkan_limbo.so next to us.  It is
 * preferred over the platform loader, which cannot see the bundled Turnip ICD
 * and only advertises Vulkan 1.1 on Adreno devices.
 */
static void *shim_open_loader(void)
{
    static const char *const sonames[] = {
        "libvulkan_limbo.so",
        "libvulkan.so.1",
        "libvulkan.so",
    };
    Dl_info info;
    char path[4096];
    void *lib;
    size_t i;

    if (dladdr((void *)&shim_open_loader, &info) != 0 &&
        info.dli_fname != NULL) {
        const char *slash = strrchr(info.dli_fname, '/');

        if (slash != NULL) {
            int length = (int)(slash - info.dli_fname);

            if (length > 0 && (size_t)length + 32 < sizeof(path)) {
                snprintf(path, sizeof(path), "%.*s/libvulkan_limbo.so",
                         length, info.dli_fname);
                lib = dlopen(path, RTLD_NOW | RTLD_LOCAL);
                if (lib != NULL) {
                    shim_log("loader: %s", path);
                    return lib;
                }
                shim_log("dlopen(%s): %s", path, dlerror());
            }
        }
    }

    for (i = 0; i < sizeof(sonames) / sizeof(sonames[0]); i++) {
        lib = dlopen(sonames[i], RTLD_NOW | RTLD_LOCAL);
        if (lib != NULL) {
            shim_log("loader: %s", sonames[i]);
            return lib;
        }
    }

    return NULL;
}

/*
 * Make sure shim_get_instance_proc_addr() is usable.  Returns 0 on success.
 */
static int shim_ensure_proc_addr(void)
{
    void *entry;

    if (shim_get_instance_proc_addr != NULL) {
        return 0;
    }

    if (shim_vulkan != NULL) {
        entry = dlsym(shim_vulkan, "vkGetInstanceProcAddr");
        if (entry != NULL) {
            memcpy(&shim_get_instance_proc_addr, &entry, sizeof(entry));
            shim_log("resolved vkGetInstanceProcAddr=%p from host loader %p",
                     entry, shim_vulkan);
            return 0;
        }
        shim_log("host loader %p is unusable: %s", shim_vulkan, dlerror());
    }

    if (shim_loader == NULL) {
        shim_loader = shim_open_loader();
    }

    if (shim_loader == NULL) {
        shim_fail("no Vulkan loader could be opened");
        return -1;
    }

    if (dlsym(shim_loader, "vkCreateHeadlessSurfaceEXT") == NULL) {
        shim_log("loader %p does not carry VK_EXT_headless_surface",
                 shim_loader);
    }

    entry = dlsym(shim_loader, "vkGetInstanceProcAddr");
    if (entry == NULL) {
        shim_fail("Vulkan loader has no vkGetInstanceProcAddr");
        return -1;
    }

    memcpy(&shim_get_instance_proc_addr, &entry, sizeof(entry));
    shim_log("resolved vkGetInstanceProcAddr=%p from loader %p",
             entry, shim_loader);

    return 0;
}

static void shim_fill_mode(ShimDisplayMode *mode, int width, int height,
                           int refresh_rate)
{
    mode->format = SHIM_PIXELFORMAT_32BPP;
    mode->w = width > 0 ? width : shim_window.width;
    mode->h = height > 0 ? height : shim_window.height;
    mode->refresh_rate = refresh_rate > 0 ? refresh_rate : SHIM_REFRESH_RATE;
    mode->driverdata = NULL;
}

/*
 * QEMU entry points.  These are not part of the SDL2 ABI; they are resolved
 * with dlsym() by the virtual SVGA device.
 */

SHIM_EXPORT void limbo_dxvk_wsi_set_vulkan(void *loader, void *get_proc_addr)
{
    shim_vulkan = loader;
    shim_get_instance_proc_addr = NULL;
    memcpy(&shim_get_instance_proc_addr, &get_proc_addr,
           sizeof(shim_get_instance_proc_addr));

    shim_log("loader=%p vkGetInstanceProcAddr=%p", loader, get_proc_addr);
}

SHIM_EXPORT void *limbo_dxvk_wsi_create(int width, int height)
{
    shim_window.magic = SHIM_WINDOW_MAGIC;
    shim_window.width = width > 0 ? width : 640;
    shim_window.height = height > 0 ? height : 480;
    shim_error = "";

    return &shim_window;
}

SHIM_EXPORT void limbo_dxvk_wsi_resize(void *window, int width, int height)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
        return;
    }

    if (width > 0) {
        shim_window.width = width;
    }
    if (height > 0) {
        shim_window.height = height;
    }
}

SHIM_EXPORT void limbo_dxvk_wsi_destroy(void *window)
{
    if (shim_valid_window(window)) {
        shim_window.magic = 0;
    }
}

SHIM_EXPORT const char *limbo_dxvk_wsi_last_error(void)
{
    return shim_error;
}

/* SDL2 video API. */

SHIM_EXPORT const char *SDL_GetError(void)
{
    return shim_error;
}

SHIM_EXPORT int SDL_GetNumVideoDisplays(void)
{
    return 1;
}

SHIM_EXPORT int SDL_GetCurrentDisplayMode(int display_index,
                                          ShimDisplayMode *mode)
{
    if (display_index != 0 || mode == NULL) {
        shim_fail("invalid synthetic display");
        return -1;
    }

    shim_fill_mode(mode, 0, 0, 0);

    return 0;
}

SHIM_EXPORT int SDL_GetDesktopDisplayMode(int display_index,
                                          ShimDisplayMode *mode)
{
    return SDL_GetCurrentDisplayMode(display_index, mode);
}

SHIM_EXPORT int SDL_GetDisplayMode(int display_index, int mode_index,
                                   ShimDisplayMode *mode)
{
    if (mode_index != 0) {
        return -1;
    }

    return SDL_GetCurrentDisplayMode(display_index, mode);
}

SHIM_EXPORT const ShimDisplayMode *SDL_GetClosestDisplayMode(
    int display_index, const ShimDisplayMode *wanted,
    ShimDisplayMode *closest)
{
    if (display_index != 0 || wanted == NULL || closest == NULL) {
        shim_fail("invalid synthetic display mode request");
        return NULL;
    }

    shim_fill_mode(closest, wanted->w, wanted->h, wanted->refresh_rate);
    if (wanted->format != 0) {
        closest->format = wanted->format;
    }

    return closest;
}

SHIM_EXPORT int SDL_GetDisplayBounds(int display_index, ShimRect *rect)
{
    if (display_index != 0 || rect == NULL) {
        shim_fail("invalid synthetic display");
        return -1;
    }

    rect->x = 0;
    rect->y = 0;
    rect->w = shim_window.width;
    rect->h = shim_window.height;

    return 0;
}

SHIM_EXPORT int SDL_GetWindowDisplayIndex(void *window)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
        return -1;
    }

    return 0;
}

SHIM_EXPORT int SDL_SetWindowDisplayMode(void *window,
                                         const ShimDisplayMode *mode)
{
    if (!shim_valid_window(window) || mode == NULL) {
        shim_fail("invalid synthetic window mode");
        return -1;
    }

    limbo_dxvk_wsi_resize(window, mode->w, mode->h);

    return 0;
}

SHIM_EXPORT int SDL_SetWindowFullscreen(void *window, uint32_t flags)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
        return -1;
    }

    (void)flags;
    return 0;
}

SHIM_EXPORT uint32_t SDL_GetWindowFlags(void *window)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
    }

    return 0;
}

SHIM_EXPORT void SDL_GetWindowSize(void *window, int *width, int *height)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
        if (width != NULL) {
            *width = 0;
        }
        if (height != NULL) {
            *height = 0;
        }
        return;
    }

    if (width != NULL) {
        *width = shim_window.width;
    }
    if (height != NULL) {
        *height = shim_window.height;
    }
}

SHIM_EXPORT void SDL_SetWindowSize(void *window, int width, int height)
{
    if (!shim_valid_window(window)) {
        shim_fail("invalid synthetic window");
        return;
    }

    limbo_dxvk_wsi_resize(window, width, height);
}

SHIM_EXPORT int SDL_Vulkan_LoadLibrary(const char *path)
{
    if (path != NULL && path[0] != '\0') {
        shim_fail("custom Vulkan loader paths are unsupported");
        return -1;
    }

    if (shim_ensure_proc_addr() != 0) {
        return -1;
    }

    return 0;
}

SHIM_EXPORT int SDL_Vulkan_GetInstanceExtensions(void *window,
                                                 unsigned int *count,
                                                 const char **names)
{
    static const char *extensions[] = {
        SHIM_VK_KHR_SURFACE,
        SHIM_VK_EXT_HEADLESS_SURFACE,
    };
    const unsigned int extension_count =
        (unsigned int)(sizeof(extensions) / sizeof(extensions[0]));

    (void)window;
    if (count == NULL) {
        shim_fail("Vulkan extension count is NULL");
        return 0;
    }

    if (names == NULL) {
        *count = extension_count;
        return 1;
    }

    if (*count < extension_count) {
        *count = extension_count;
        shim_fail("Vulkan extension array is too small");
        return 0;
    }

    for (unsigned int i = 0; i < extension_count; i++) {
        names[i] = extensions[i];
    }
    *count = extension_count;

    return 1;
}

SHIM_EXPORT int SDL_Vulkan_CreateSurface(void *window, void *instance,
                                         uint64_t *surface)
{
    ShimHeadlessSurfaceCreateInfo create_info = {
        .sType = SHIM_VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT,
        .pNext = NULL,
        .flags = 0,
    };
    ShimCreateHeadlessSurface create_surface = NULL;
    void *create_surface_ptr;

    if (!shim_valid_window(window) || instance == NULL || surface == NULL) {
        shim_fail("invalid headless Vulkan surface request");
        return 0;
    }

    /*
     * The loader handle is enough to recover the entry point, so a host that
     * forgot to hand us the resolved pointer cannot wedge the renderer.  When
     * even that handle is dead the shim opens the loader on its own.
     */
    if (shim_ensure_proc_addr() != 0) {
        return 0;
    }

    create_surface_ptr =
        shim_get_instance_proc_addr(instance, "vkCreateHeadlessSurfaceEXT");
    memcpy(&create_surface, &create_surface_ptr, sizeof(create_surface));
    if (create_surface == NULL) {
        shim_log("instance=%p has no vkCreateHeadlessSurfaceEXT",
                 instance);
        shim_fail("Vulkan instance has no VK_EXT_headless_surface");
        return 0;
    }

    {
        int32_t result = create_surface(instance, &create_info, NULL, surface);

        if (result != 0) {
            shim_log("vkCreateHeadlessSurfaceEXT(instance=%p) -> VkResult %d",
                     instance, result);
            shim_fail("vkCreateHeadlessSurfaceEXT failed");
            return 0;
        }
        shim_log("surface=%p created on instance=%p", (void *)(uintptr_t)*surface,
                 instance);
    }

    return 1;
}
