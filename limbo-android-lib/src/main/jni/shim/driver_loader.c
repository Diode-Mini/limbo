/*
 * Shared driver loader for the Vulkan bridge and the capability probe.
 *
 * Imported AdrenoTools / Winlator packages are Android Vulkan HAL modules:
 * their NEEDED list contains platform-private libraries (libcutils.so,
 * libhardware.so) that an app namespace cannot resolve by path.  A plain
 * dlopen() of the driver therefore fails with
 *
 *     library "libcutils.so" not found ... in namespace clns-N
 *
 * This file loads the missing dependencies into the process first: each one
 * is copied into an anonymous memfd and mapped with android_dlopen_ext(),
 * which bypasses both the W^X rule and the namespace path checks.  The
 * driver is then loaded the same way, so its NEEDED entries are already
 * satisfied by the global group.
 *
 * Everything here is deliberately self contained; it is compiled into
 * libvulkan_hal_shim.so and libgpu_probe.so separately.
 */

#include <android/dlext.h>
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/memfd.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#define TAG "LimboVkLoader"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

#define MAX_DEPTH 8
#define MAX_NEEDED 64

static char g_error[512];
static char g_driver_dir[4096];
static char g_last_dep[128];

static void set_error(const char *fmt, ...)
{
    va_list args;

    va_start(args, fmt);
    vsnprintf(g_error, sizeof(g_error), fmt, args);
    va_end(args);
}

const char *limbo_loader_error(void)
{
    return g_error[0] != '\0' ? g_error : "驱动加载失败";
}

/* ------------------------------------------------------------------------- */
/* ELF NEEDED parsing                                                        */
/* ------------------------------------------------------------------------- */

typedef struct ElfDeps {
    char names[MAX_NEEDED][128];
    int count;
} ElfDeps;

typedef struct ElfLoad {
    uint64_t vaddr;
    uint64_t offset;
    uint64_t filesz;
} ElfLoad;

static int read_file(const char *path, unsigned char **out, size_t *out_size)
{
    struct stat st;
    unsigned char *data;
    size_t done = 0;
    int fd;

    fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0)
        return -1;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return -1;
    }

    data = (unsigned char *)malloc((size_t)st.st_size);
    if (data == NULL) {
        close(fd);
        return -1;
    }

    while (done < (size_t)st.st_size) {
        ssize_t n = read(fd, data + done, (size_t)st.st_size - done);

        if (n <= 0) {
            free(data);
            close(fd);
            return -1;
        }
        done += (size_t)n;
    }

    close(fd);
    *out = data;
    *out_size = done;
    return 0;
}

/*
 * Reads DT_NEEDED from a 64-bit little-endian shared object.  Returns 0 on
 * success, -1 when the file is not a usable ELF image.
 */
static int collect_needed(const char *path, ElfDeps *deps)
{
    const Elf64_Ehdr *eh;
    const Elf64_Phdr *ph;
    const Elf64_Dyn *dyn = NULL;
    const Elf64_Dyn *dyn_start;
    unsigned char *data = NULL;
    size_t size = 0;
    uint64_t strtab_va = 0;
    uint64_t strsz = 0;
    const char *strtab = NULL;
    ElfLoad loads[8];
    int load_count = 0;
    int i;

    deps->count = 0;
    if (read_file(path, &data, &size) != 0)
        return -1;
    if (size < sizeof(Elf64_Ehdr))
        goto fail;

    eh = (const Elf64_Ehdr *)data;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 ||
        eh->e_ident[EI_CLASS] != ELFCLASS64 ||
        eh->e_ident[EI_DATA] != ELFDATA2LSB ||
        eh->e_machine != EM_AARCH64)
        goto fail;
    if (eh->e_phoff == 0 || eh->e_phnum == 0 ||
        (size_t)eh->e_phoff + (size_t)eh->e_phnum * sizeof(Elf64_Phdr) > size)
        goto fail;

    ph = (const Elf64_Phdr *)(data + eh->e_phoff);
    for (i = 0; i < eh->e_phnum; i++) {
        if (ph[i].p_type == PT_LOAD && load_count < 8) {
            loads[load_count].vaddr = ph[i].p_vaddr;
            loads[load_count].offset = ph[i].p_offset;
            loads[load_count].filesz = ph[i].p_filesz;
            load_count++;
        } else if (ph[i].p_type == PT_DYNAMIC) {
            dyn = (const Elf64_Dyn *)(data + ph[i].p_offset);
        }
    }
    if (dyn == NULL)
        goto fail;

    for (; dyn->d_tag != DT_NULL; dyn++) {
        if (dyn->d_tag == DT_STRTAB)
            strtab_va = dyn->d_un.d_ptr;
        else if (dyn->d_tag == DT_STRSZ)
            strsz = dyn->d_un.d_val;
    }
    if (strtab_va == 0 || strsz == 0)
        goto fail;

    for (i = 0; i < load_count; i++) {
        if (strtab_va >= loads[i].vaddr &&
            strtab_va < loads[i].vaddr + loads[i].filesz) {
            strtab = (const char *)(data + (strtab_va - loads[i].vaddr) +
                                    loads[i].offset);
            break;
        }
    }
    if (strtab == NULL)
        goto fail;

    dyn_start = dyn;
    for (dyn = dyn_start; dyn->d_tag != DT_NULL; dyn++) {
        if (dyn->d_tag != DT_NEEDED)
            continue;
        if (dyn->d_un.d_val >= strsz || deps->count >= MAX_NEEDED)
            continue;
        snprintf(deps->names[deps->count], sizeof(deps->names[0]), "%s",
                 strtab + dyn->d_un.d_val);
        deps->count++;
    }

    free(data);
    return 0;

fail:
    free(data);
    return -1;
}

/* ------------------------------------------------------------------------- */
/* Library lookup and memfd loading                                          */
/* ------------------------------------------------------------------------- */

static const char *const kSearchDirs[] = {
    "/system/lib64",
    "/system/lib64/hw",
    "/vendor/lib64",
    "/vendor/lib64/hw",
    "/odm/lib64",
    "/odm/lib64/hw",
    "/product/lib64",
    "/system_ext/lib64",
    NULL
};

/*
 * Libraries the platform loader must provide itself.  Copying libc or the
 * C++ runtime into a memfd would give the process a second, incompatible
 * copy, so these are never preloaded.
 */
static int is_platform_core(const char *name)
{
    static const char *const core[] = {
        "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so",
        "libstdc++.so", "libc++.so", "libc++_shared.so", "libandroid.so",
        "libEGL.so", "libGLESv2.so", "libvulkan.so", "libjnigraphics.so",
        "libOpenSLES.so", "libmediandk.so", NULL
    };
    int i;

    for (i = 0; core[i] != NULL; i++) {
        if (strcmp(name, core[i]) == 0)
            return 1;
    }
    return 0;
}

static int find_library(const char *name, char *out, size_t out_len)
{
    char candidate[512];
    int i;

    /* A package may bundle its own helper libraries next to the driver. */
    if (g_driver_dir[0] != '\0') {
        snprintf(candidate, sizeof(candidate), "%s/%s", g_driver_dir, name);
        if (access(candidate, R_OK) == 0) {
            snprintf(out, out_len, "%s", candidate);
            return 0;
        }
    }

    for (i = 0; kSearchDirs[i] != NULL; i++) {
        snprintf(candidate, sizeof(candidate), "%s/%s", kSearchDirs[i], name);
        if (access(candidate, R_OK) == 0) {
            snprintf(out, out_len, "%s", candidate);
            return 0;
        }
    }
    return -1;
}

static int copy_to_memfd(const char *path, const char *name, int *out_fd)
{
    char buffer[65536];
    char memfd_name[128];
    ssize_t n;
    int fd, mfd;

    fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0)
        return -1;

    snprintf(memfd_name, sizeof(memfd_name), "%s", name);
    mfd = (int)syscall(SYS_memfd_create, memfd_name, MFD_CLOEXEC);
    if (mfd < 0) {
        close(fd);
        return -1;
    }

    while ((n = read(fd, buffer, sizeof(buffer))) > 0) {
        ssize_t off = 0;

        while (off < n) {
            ssize_t written = write(mfd, buffer + off, (size_t)(n - off));

            if (written <= 0) {
                close(fd);
                close(mfd);
                return -1;
            }
            off += written;
        }
    }

    close(fd);
    if (n < 0) {
        close(mfd);
        return -1;
    }

    lseek(mfd, 0, SEEK_SET);
    *out_fd = mfd;
    return 0;
}

static void *dlopen_memfd(const char *path, const char *name, int global)
{
    android_dlextinfo info;
    void *handle;
    int fd = -1;
    int flags = RTLD_NOW | (global ? RTLD_GLOBAL : RTLD_LOCAL);

    if (copy_to_memfd(path, name, &fd) != 0)
        return NULL;

    memset(&info, 0, sizeof(info));
    info.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
    info.library_fd = fd;
    handle = android_dlopen_ext(name, flags, &info);
    close(fd);
    return handle;
}

/*
 * Makes sure <name> is resolvable, preloading it from the platform
 * directories when the app namespace does not expose it.
 */
static int ensure_library(const char *name, int depth)
{
    char path[512];
    ElfDeps deps;
    void *handle;
    int i;

    if (name[0] == '\0' || is_platform_core(name))
        return 0;
    if (depth > MAX_DEPTH)
        return -1;

    handle = dlopen(name, RTLD_NOW | RTLD_GLOBAL);
    if (handle != NULL)
        return 0;

    if (find_library(name, path, sizeof(path)) != 0) {
        snprintf(g_last_dep, sizeof(g_last_dep), "%s", name);
        LOGW("dependency %s is not on the device", name);
        return -1;
    }

    /* Resolve this library's own dependencies before mapping it. */
    if (collect_needed(path, &deps) == 0) {
        for (i = 0; i < deps.count; i++)
            (void)ensure_library(deps.names[i], depth + 1);
    }

    handle = dlopen_memfd(path, name, 1);
    if (handle == NULL) {
        const char *why = dlerror();
        snprintf(g_last_dep, sizeof(g_last_dep), "%s", name);
        LOGW("could not preload %s from %s: %s", name, path,
             why != NULL ? why : "dlopen failed");
        return -1;
    }
    LOGI("preloaded %s from %s", name, path);
    return 0;
}

/* ------------------------------------------------------------------------- */
/* Namespace fallback                                                        */
/* ------------------------------------------------------------------------- */

typedef struct android_namespace_t android_namespace_t;

typedef android_namespace_t *(*create_namespace_fn)(const char *name,
                                                    const char *ld_library_path,
                                                    const char *default_library_path,
                                                    uint64_t type,
                                                    const char *permitted_when_isolated_path,
                                                    android_namespace_t *parent);
typedef bool (*link_namespaces_fn)(android_namespace_t *namespace_from,
                                   android_namespace_t *namespace_to,
                                   const char *shared_libs);

#define ANDROID_NAMESPACE_TYPE_SHARED 2

/*
 * Directories a Vulkan HAL driver needs at load time.  A SHARED namespace
 * inherits its parent's search paths, but the parent here is the app's
 * classloader namespace, whose default path deliberately excludes the
 * platform-private libraries (libcutils, libhardware, libnativewindow,
 * libsync) that a HAL module links against.  Passing them as the namespace's
 * own default path is what makes those NEEDED entries resolvable.
 */
static const char *const kPlatformSearchPath =
    "/system/lib64:/system_ext/lib64:/product/lib64:"
    "/vendor/lib64:/odm/lib64";

static android_namespace_t *create_driver_namespace(const char *dir,
                                                    const char *name)
{
    create_namespace_fn create;
    link_namespaces_fn link;
    android_namespace_t *ns;

    create = (create_namespace_fn)dlsym(RTLD_DEFAULT, "android_create_namespace");
    link = (link_namespaces_fn)dlsym(RTLD_DEFAULT, "android_link_namespaces");
    if (create == NULL) {
        LOGW("android_create_namespace is not exported by this linker");
        return NULL;
    }

    ns = create(name, dir, kPlatformSearchPath, ANDROID_NAMESPACE_TYPE_SHARED,
                NULL, NULL);
    if (ns != NULL && link != NULL) {
        link(ns, NULL,
             "libhardware.so:libcutils.so:libandroid.so:"
             "liblog.so:libnativewindow.so:libsync.so:"
             "libm.so:libz.so:libdl.so:libc.so");
    }
    if (ns == NULL)
        LOGW("android_create_namespace(%s) returned NULL", name);
    return ns;
}

/* ------------------------------------------------------------------------- */
/* Public entry                                                              */
/* ------------------------------------------------------------------------- */

/*
 * Loads <path> as a driver.  Tries plain dlopen first (works when the
 * package lives on a read-only path), then the imported dependencies plus a
 * namespace, then the fully preloaded memfd route.
 */
void *limbo_open_driver(const char *path, const char *tag)
{
    char dir[4096];
    char ns_error[256] = "";
    const char *slash;
    android_namespace_t *ns = NULL;
    android_dlextinfo info;
    ElfDeps deps;
    void *handle;
    int i;

    g_error[0] = '\0';
    g_last_dep[0] = '\0';

    slash = strrchr(path, '/');
    if (slash != NULL && slash != path)
        snprintf(dir, sizeof(dir), "%.*s", (int)(slash - path), path);
    else
        snprintf(dir, sizeof(dir), ".");
    snprintf(g_driver_dir, sizeof(g_driver_dir), "%s", dir);

    handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (handle != NULL) {
        LOGI("loaded driver with dlopen: %s", path);
        return handle;
    }
    {
        const char *why = dlerror();

        LOGW("dlopen(%s) failed: %s", path, why != NULL ? why : "dlopen failed");
    }

    /*
     * The expected route for an AdrenoTools package: open it in a namespace
     * that also searches the platform directories.  The driver's NEEDED
     * entries are HAL-private libraries (libcutils, libhardware, ...), and
     * the app's own classloader namespace cannot resolve them by name.
     * Keeping this before the memfd preload matters: a memfd-loaded library
     * is only visible to its own namespace, and loading the driver that way
     * leaves its NEEDED list to be resolved by clns, which is exactly the
     * lookup that fails.
     */
    ns = create_driver_namespace(dir, tag);
    if (ns != NULL) {
        memset(&info, 0, sizeof(info));
        info.flags = ANDROID_DLEXT_USE_NAMESPACE;
        info.library_namespace = ns;
        handle = android_dlopen_ext(path, RTLD_NOW | RTLD_LOCAL, &info);
        if (handle != NULL) {
            LOGI("loaded driver with namespace: %s", path);
            return handle;
        }
        {
            const char *why = dlerror();

            snprintf(ns_error, sizeof(ns_error), "%s",
                     why != NULL ? why : "namespace dlopen failed");
            LOGW("namespace dlopen failed: %s", ns_error);
        }
    }

    /* Fallback: pull in whatever the package links against, then map the
     * driver itself from a memfd. */
    if (collect_needed(path, &deps) == 0) {
        for (i = 0; i < deps.count; i++)
            (void)ensure_library(deps.names[i], 0);
    } else {
        LOGW("could not read the ELF headers of %s", path);
    }

    handle = dlopen_memfd(path, tag, 0);
    if (handle != NULL) {
        LOGI("loaded driver from memfd: %s (deps preloaded)", path);
        return handle;
    }

    {
        const char *why = dlerror();

        if (why != NULL)
            set_error("%s", why);
        else if (ns_error[0] != '\0')
            set_error("%s", ns_error);
        else if (g_last_dep[0] != '\0')
            set_error("依赖 %s 无法加载", g_last_dep);
        else
            set_error("无法读取或映射 %s", path);
    }
    LOGW("memfd dlopen failed: %s", limbo_loader_error());
    return NULL;
}
