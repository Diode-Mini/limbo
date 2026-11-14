LOCAL_PATH:= $(call my-dir)

include $(CLEAR_VARS)

# LIMBO: AAudio addon (low latency native audio, replaces the AudioTrack/JNI path).
# APP_PLATFORM is android-29 (see android-config), which is > 26, so the legacy
# "-target $(TARGET_PREFIX)26" hack is no longer needed and breaks modern unified
# NDK toolchains (TARGET_PREFIX is not defined by ndk-build anymore).
LOCAL_LDLIBS += -laaudio -llog

LOCAL_MODULE := compat-SDL2-addons
LOCAL_SRC_FILES := SDL_limboaudio.c

include $(BUILD_SHARED_LIBRARY)
