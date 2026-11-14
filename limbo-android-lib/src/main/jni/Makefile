include android-limbo-build.mak

ifeq ($(NDK_ENV), windows)
	NDK_BUILD = ndk-build.cmd
else ifeq ($(NDK_ENV), windows-x86_64)
	NDK_BUILD = ndk-build.cmd
else
	NDK_BUILD = ndk-build
endif

ndkbuild=cd $(NDK_PROJECT_PATH) && $(NDK_BUILD) -j $(BUILD_THREADS)
ndkclean=cd $(NDK_PROJECT_PATH) && $(NDK_BUILD) clean
ndkcleanobj=rm -rf $(NDK_PROJECT_PATH)/obj/

CREATE_OBJDIR=mkdir -p $(NDK_PROJECT_PATH)/obj/local/$(APP_ABI)/
CREATE_LIBSDIR=mkdir -p $(NDK_PROJECT_PATH)/libs/$(APP_ABI_DIR)/
DEL_LIBSDIR=rm -rf $(NDK_PROJECT_PATH)/libs/* \
	$(NDK_PROJECT_PATH)/jniLibs/* \
	$(LIMBO_APP_X86)/jniLibs/*

# ---------------------------------------------------------------------------
# Paths shared by the Meson based dependency and QEMU builds
# ---------------------------------------------------------------------------
LIMBO_PRJ_ROOT=../../../..
LIMBO_APP_X86=$(LIMBO_PRJ_ROOT)/limbo-android-x86/src/main
DEPS_PREFIX=$(LIMBO_JNI_ROOT)/deps-prefix
MESON_CROSS_FILE=$(LIMBO_JNI_ROOT)/android-config/meson-cross-android-arm64.ini
MESON_ENV=PKG_CONFIG_PATH=$(DEPS_PREFIX)/lib/pkgconfig PKG_CONFIG_LIBDIR=$(DEPS_PREFIX)/lib/pkgconfig
NDK_BIN=$(NDK_ROOT)/toolchains/llvm/prebuilt/linux-x86_64/bin
CROSS_PREFIX=/root/ndk-cross/bin/aarch64-linux-android-
QEMU_BUILD_DIR=$(LIMBO_JNI_ROOT)/qemu/build
QEMU_TARGET=qemu-system-x86_64
QEMU_SO=libqemu-system-x86_64.so

MESON_BUILD_GLIB=$(LIMBO_JNI_ROOT)/build-glib
MESON_BUILD_PIXMAN=$(LIMBO_JNI_ROOT)/build-pixman
MESON_BUILD_SLIRP=$(LIMBO_JNI_ROOT)/build-slirp
MESON_BUILD_LIBFFI=$(LIMBO_JNI_ROOT)/build-libffi
MESON_BUILD_PCRE2=$(LIMBO_JNI_ROOT)/build-pcre2
MESON_BUILD_EPOXY=$(LIMBO_JNI_ROOT)/build-epoxy
EPOXY_SRC=$(LIMBO_JNI_ROOT)/libepoxy-1.5.10

MESON_COMMON=--prefix=$(DEPS_PREFIX) --default-library=shared --buildtype=release
MESON_GLIB_FLAGS=$(MESON_COMMON) --wrap-mode=nodownload \
	-Dintrospection=disabled -Dselinux=disabled -Dlibmount=disabled -Ddtrace=disabled \
	-Dsystemtap=disabled -Dtests=false -Dman-pages=disabled -Ddocumentation=false \
	-Dgtk_doc=false -Dbsymbolic_functions=false -Dglib_debug=disabled
MESON_PIXMAN_FLAGS=$(MESON_COMMON) \
	-Dtests=disabled -Ddemos=disabled -Dgtk=disabled -Dlibpng=disabled -Dopenmp=disabled \
	-Dmmx=disabled -Dsse2=disabled -Dssse3=disabled -Dvmx=disabled -Dloongson-mmi=disabled \
	-Dmips-dspr2=disabled -Drvv=disabled -Dgnu-inline-asm=disabled -Dneon=disabled \
	-Darm-simd=disabled -Da64-neon=enabled

# QEMU 11 has no autotools build anymore. We still follow Limbo's approach of
# linking the system emulator as a shared object (-shared) that the JNI layer
# dlopen()s and drives through qemu_init()/qemu_main_loop().
QEMU_CONFIGURE_FLAGS= \
	--cross-prefix=$(CROSS_PREFIX) \
	--target-list=x86_64-softmmu \
	--cpu=aarch64 \
	--disable-pie \
	--enable-sdl \
	--audio-drv-list=sdl \
	--enable-slirp \
	--enable-opengl \
	--disable-curses \
	--disable-tools \
	--disable-docs \
	--disable-werror \
	--disable-vhost-user \
	--disable-vhost-vdpa \
	--disable-vhost-net \
	--disable-vhost-user-blk-server \
	--disable-vduse-blk-export \
	--disable-plugins \
	--disable-dbus-display \
	--disable-guest-agent \
	--extra-cflags="-fPIC -DSDL_MAIN_HANDLED -fno-semantic-interposition -O3 -mtune=cortex-a76 -fno-plt" \
	--extra-ldflags="-shared -Wl,-Bsymbolic-functions"

# ---------------------------------------------------------------------------
# Install helpers
# ---------------------------------------------------------------------------
DEPS_LIBS=libglib-2.0.so libgobject-2.0.so libgio-2.0.so libgmodule-2.0.so \
	libintl.so libpixman-1.so libslirp.so libepoxy.so

INSTALL_DEPS_LIBS=mkdir -p ../libs/$(APP_ABI_DIR) && \
	cp -f $(addprefix $(DEPS_PREFIX)/lib/,$(DEPS_LIBS)) ../libs/$(APP_ABI_DIR)/

INSTALL_QEMU_LIB=cp -f $(QEMU_BUILD_DIR)/$(QEMU_TARGET) \
	../libs/$(APP_ABI_DIR)/$(QEMU_SO) && \
	$(NDK_BIN)/llvm-strip --strip-unneeded ../libs/$(APP_ABI_DIR)/$(QEMU_SO)

# QEMU may not have been built yet (first "make ndk"), so never fail on it.
INSTALL_QEMU_LIB_IF_BUILT=if [ -f $(QEMU_BUILD_DIR)/$(QEMU_TARGET) ]; then \
	cp -f $(QEMU_BUILD_DIR)/$(QEMU_TARGET) ../libs/$(APP_ABI_DIR)/$(QEMU_SO) && \
	$(NDK_BIN)/llvm-strip --strip-unneeded ../libs/$(APP_ABI_DIR)/$(QEMU_SO); \
	else echo "qemu not built yet, skipping"; fi

# ndk-build already emits into <project>/libs, which is src/main/libs

COPY_ROMS=mkdir -p ../assets/roms && cp -rf ./qemu/pc-bios/*.rom \
	./qemu/pc-bios/*.bin \
	./qemu/pc-bios/*.img \
	./qemu/pc-bios/*.bmp \
	./qemu/pc-bios/*.ico \
	./qemu/pc-bios/*.svg \
	./qemu/pc-bios/*.rsrc \
	../assets/roms/ 2>/dev/null || true

# QEMU ships the x86 UEFI firmware bzip2-compressed, split into a code image
# and a variables template.  Keep them apart: OVMF wants CODE read-only at
# 0xFFC84000 and VARS writable at 0xFFC00000, which maps 1:1 onto a pair of
# pflash drives (unit=0 / unit=1).  QEMU 11 only ships an edk2-i386-vars
# template; it is architecture neutral and upstream uses it for x86_64 too.
EDK2_CODE=edk2-x86_64-code
EDK2_VARS=edk2-i386-vars

COPY_ROMS_EDK2=mkdir -p ../assets/roms && \
	bzip2 -dc ./qemu/pc-bios/$(EDK2_CODE).fd.bz2 > ../assets/roms/ovmf-code.fd && \
	bzip2 -dc ./qemu/pc-bios/$(EDK2_VARS).fd.bz2 > ../assets/roms/ovmf-vars.fd && \
	cp -f ./qemu/pc-bios/edk2-licenses.txt ../assets/roms/ && \
	rm -f ../assets/roms/edk2-*.fd ../assets/roms/ovmf-x86_64.fd

COPY_KEYMAPS=cp -rf ./qemu/pc-bios/keymaps ../assets/roms/

COPY_QEMU_VERSION=cp -f ./qemu/VERSION ../assets/QEMU_VERSION

COPY_RESOLV_CONF=mkdir -p ../assets/roms/etc/ && printf "nameserver 8.8.8.8\n\n" > ../assets/roms/etc/resolv.conf

COPY_ASSETS_X86=mkdir -p $(LIMBO_APP_X86)/assets/ && cp -rf ../assets/* $(LIMBO_APP_X86)/assets/

# The app module packages no jniLibs at all: everything (QEMU included) ships in
# the library module's src/main/libs. Copying the emulator into
# limbo-android-x86/src/main/jniLibs as well made Gradle emit the 30 MB library
# twice, so this sync is deliberately gone. Run "make package-check" instead if
# you want to confirm the APK carries the library that was just built.
SYNC_LIBS_X86=@echo "jniLibs are packaged by limbo-android-lib; nothing to sync"

export

.PHONY: default limbo ndk deps deps-libffi deps-pcre2 deps-pixman deps-glib deps-slirp deps-epoxy \
	config-qemu qemu install clean clean-ndk clean-deps clean-qemu createdirs

default: limbo

createdirs:
	$(CREATE_OBJDIR)
	$(DEL_LIBSDIR)
	$(CREATE_LIBSDIR)

# ndk-build wipes libs/<abi>/* at every run (clean-installed-binaries), so the
# dependency libraries installed by "make deps" have to be put back afterwards.
ndk:
	$(ndkbuild)
	-$(INSTALL_DEPS_LIBS)
	-$(INSTALL_QEMU_LIB_IF_BUILT)

clean-ndk:
	$(ndkclean)
	$(ndkcleanobj)

# ---------------------------------------------------------------------------
# Dependencies (Meson / autotools out of tree)
# ---------------------------------------------------------------------------
deps-libffi:
	mkdir -p $(MESON_BUILD_LIBFFI) && cd $(MESON_BUILD_LIBFFI) && \
	CC=$(NDK_BIN)/aarch64-linux-android29-clang \
	AR=$(NDK_BIN)/llvm-ar RANLIB=$(NDK_BIN)/llvm-ranlib \
	CFLAGS="-fPIC -O2" LDFLAGS="-fuse-ld=lld" \
	../libffi/configure --host=aarch64-linux-android \
		--prefix=$(DEPS_PREFIX) --enable-static --disable-shared --disable-docs
	$(MAKE) -C $(MESON_BUILD_LIBFFI) -j $(BUILD_THREADS)
	$(MAKE) -C $(MESON_BUILD_LIBFFI) install

deps-pcre2:
	mkdir -p $(MESON_BUILD_PCRE2) && cd $(MESON_BUILD_PCRE2) && \
	CC=$(NDK_BIN)/aarch64-linux-android29-clang \
	AR=$(NDK_BIN)/llvm-ar RANLIB=$(NDK_BIN)/llvm-ranlib \
	CFLAGS="-fPIC -O2" LDFLAGS="-fuse-ld=lld" \
	../pcre2/configure --host=aarch64-linux-android \
		--prefix=$(DEPS_PREFIX) --enable-static --disable-shared \
		--enable-pcre2-8 --disable-pcre2-16 --disable-pcre2-32 \
		--enable-unicode --disable-pcre2grep --disable-pcre2test
	$(MAKE) -C $(MESON_BUILD_PCRE2) -j $(BUILD_THREADS)
	$(MAKE) -C $(MESON_BUILD_PCRE2) install

deps-pixman:
	$(MESON_ENV) meson setup $(MESON_BUILD_PIXMAN) $(LIMBO_JNI_ROOT)/pixman \
		--cross-file $(MESON_CROSS_FILE) $(MESON_PIXMAN_FLAGS) \
		|| $(MESON_ENV) meson setup --reconfigure $(MESON_BUILD_PIXMAN) $(LIMBO_JNI_ROOT)/pixman \
		--cross-file $(MESON_CROSS_FILE) $(MESON_PIXMAN_FLAGS)
	ninja -C $(MESON_BUILD_PIXMAN) install

deps-glib:
	$(MESON_ENV) meson setup $(MESON_BUILD_GLIB) $(LIMBO_JNI_ROOT)/glib \
		--cross-file $(MESON_CROSS_FILE) $(MESON_GLIB_FLAGS) \
		|| $(MESON_ENV) meson setup --reconfigure $(MESON_BUILD_GLIB) $(LIMBO_JNI_ROOT)/glib \
		--cross-file $(MESON_CROSS_FILE) $(MESON_GLIB_FLAGS)
	ninja -C $(MESON_BUILD_GLIB) install

deps-slirp:
	$(MESON_ENV) meson setup $(MESON_BUILD_SLIRP) $(LIMBO_JNI_ROOT)/slirp \
		--cross-file $(MESON_CROSS_FILE) $(MESON_COMMON) \
		|| $(MESON_ENV) meson setup --reconfigure $(MESON_BUILD_SLIRP) $(LIMBO_JNI_ROOT)/slirp \
		--cross-file $(MESON_CROSS_FILE) $(MESON_COMMON)
	ninja -C $(MESON_BUILD_SLIRP) install

# libepoxy is only needed by QEMU's OpenGL display path (-display sdl,gl=on).
# Only EGL/GLES is built: Android has no GLX/X11, and virglrenderer is not used.
MESON_EPOXY_FLAGS=$(MESON_COMMON) -Ddocs=false -Dtests=false -Dx11=false -Dglx=no -Degl=yes

deps-epoxy:
	$(MESON_ENV) meson setup $(MESON_BUILD_EPOXY) $(EPOXY_SRC) \
		--cross-file $(MESON_CROSS_FILE) $(MESON_EPOXY_FLAGS) \
		|| $(MESON_ENV) meson setup --reconfigure $(MESON_BUILD_EPOXY) $(EPOXY_SRC) \
		--cross-file $(MESON_CROSS_FILE) $(MESON_EPOXY_FLAGS)
	ninja -C $(MESON_BUILD_EPOXY) install
	@printf 'Name: egl\nDescription: EGL 1.5 (Android NDK)\nVersion: 1.5\nLibs: -lEGL\n' \
		> $(DEPS_PREFIX)/lib/pkgconfig/egl.pc
	@printf 'Name: gl\nDescription: OpenGL ES 2.0/3.0 (Android NDK, epoxy EGL backend)\nVersion: 3.0\nLibs: -lGLESv2\n' \
		> $(DEPS_PREFIX)/lib/pkgconfig/gl.pc

deps: deps-libffi deps-pcre2 deps-pixman deps-glib deps-slirp deps-epoxy
	$(INSTALL_DEPS_LIBS)

# ---------------------------------------------------------------------------
# QEMU
# ---------------------------------------------------------------------------
# The toolchain variables above are exported for ndk-build; QEMU must not see
# them or it would use the bare NDK clang (no --target) instead of the
# aarch64-linux-android wrapper derived from --cross-prefix.
QEMU_CONFIGURE_ENV=env -u CC -u CXX -u CPP -u AR -u AS -u LD -u NM -u RANLIB \
	-u STRIP -u OBJCOPY -u CFLAGS -u CPPFLAGS -u LDFLAGS -u CXXFLAGS \
	PKG_CONFIG_PATH=$(DEPS_PREFIX)/lib/pkgconfig \
	PKG_CONFIG_LIBDIR=$(DEPS_PREFIX)/lib/pkgconfig

config-qemu:
	cd $(LIMBO_JNI_ROOT)/qemu && $(QEMU_CONFIGURE_ENV) ./configure $(QEMU_CONFIGURE_FLAGS)
	# ThinLTO: the TCG engine is a pile of small cross-file helpers, letting the
	# linker inline them removes a measurable amount of call overhead.
	cd $(QEMU_BUILD_DIR) && ./pyvenv/bin/meson configure . -Db_lto=true

qemu: ndk config-qemu
	ninja -C $(QEMU_BUILD_DIR) $(QEMU_TARGET)
	$(INSTALL_DEPS_LIBS)
	$(INSTALL_QEMU_LIB)
	$(SYNC_LIBS_X86)
	$(COPY_ROMS)
	$(COPY_ROMS_EDK2)
	$(COPY_KEYMAPS)
	$(COPY_QEMU_VERSION)
	$(COPY_RESOLV_CONF)

install: qemu
	$(CREATE_LIBSDIR)
	$(SYNC_LIBS_X86)
	$(COPY_ASSETS_X86)

limbo: ndk deps qemu install

clean-deps:
	-rm -rf $(MESON_BUILD_GLIB) $(MESON_BUILD_PIXMAN) $(MESON_BUILD_SLIRP) \
		$(MESON_BUILD_LIBFFI) $(MESON_BUILD_PCRE2) $(MESON_BUILD_EPOXY) $(DEPS_PREFIX)

clean-qemu:
	-rm -rf $(QEMU_BUILD_DIR)
	-rm -rf ../assets/roms/*
	-rm -rf $(LIMBO_APP_X86)/assets/roms/*

clean: clean-ndk clean-deps clean-qemu
