LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := prismsurround
LOCAL_C_INCLUDES := $(LOCAL_PATH)/aften
# No architecture-specific assembly or worker threads. Keep IEEE NaN/Inf handling.
LOCAL_CFLAGS := -std=gnu11 -fvisibility=hidden -fno-strict-aliasing -fno-fast-math \
    -DHAVE_INTTYPES_H -DHAVE_POSIX_MEMALIGN -DMAX_NUM_THREADS=1
LOCAL_SRC_FILES := ac3_encoder.c aften/a52.c aften/a52enc.c aften/a52tab.c \
    aften/bitalloc.c aften/bitio.c aften/convert.c aften/crc.c aften/dynrng.c \
    aften/exponent.c aften/filter.c aften/mdct.c aften/util.c aften/window.c
LOCAL_LDLIBS := -lm
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
