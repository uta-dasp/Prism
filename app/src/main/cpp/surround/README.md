# Prism surround encoder

This directory includes the portable, single-threaded encoder from
[Aften](https://github.com/Sound-Linux-More/aften/tree/89aee3d496bb2a89f046025402626ee12a12969f).
The upstream source revision is `89aee3d496bb2a89f046025402626ee12a12969f`.
The notices in each file apply. The app includes the upstream LGPL text
and Xiph.org attribution in `../../assets/licenses/aften.txt`.

The `aften/` directory contains the top-level `common.h` and `bswap.h`
along with the C sources and headers from `libaften/`, with whitespace
normalized. The CLI, file readers, bindings and architecture-specific
code are excluded. Prism's changes add checks for failed allocations and
frame processing, and guard against 32-bit shifts in the bit writer.

The Android Gradle build uses `Android.mk`. To build the shared object
separately with Android NDK 27, run this command from this directory
and substitute absolute paths for the three path arguments.

```sh
ndk-build NDK_PROJECT_PATH=null APP_BUILD_SCRIPT=/path/to/surround/Android.mk \
    NDK_OUT=/path/to/temp/obj NDK_LIBS_OUT=/path/to/temp/libs \
    APP_PLATFORM=android-26 "APP_ABI=armeabi-v7a arm64-v8a x86_64" APP_STL=none
```

The JNI adapter accepts 1,536 interleaved frames in native-endian float
PCM at 48 kHz. The order is FL, FR, FC, LFE, SL, SR. Each call produces
one 1,792-byte AC-3 frame at 448 kbps. Aften's transform has a 256-sample
overlap. Use an extra 256 samples of zero padding at the end of the
stream before rounding to a full frame if the final overlap must be
retained. Callers own both direct byte buffers. The writable packet
buffer must be 32-bit aligned and hold at least 3,840 bytes.
