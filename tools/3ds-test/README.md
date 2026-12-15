# EOS 3DS Test

A separate app that answers one question: how fast do 3DS games run on a given phone? It has its own app ID and shares nothing with EOS.

- **Core:** `azahar_libretro.so` from Azahar's official `azahar-libretro-android-arm64-v8a` release (2127.1.1 used). Put it in `app/src/main/jniLibs/arm64-v8a/` as `libazahar_libretro.so`. It is not kept in Git.
- **Build:** run `build.ps1`. It uses EOS's own `.android-toolchain`.
- **Graphics:** OpenGL ES 3.2, drawn straight to the window. The core prefers Vulkan, which this app does not support.
- **Virtual phone:** it offers only ES 3.1. Use Android's ANGLE for this app with `debug.angle.feature_overrides_enabled=exposeES32ForTesting`, and tick Compatibility graphics, because geometry shaders do not work there.
- **Closing:** call the core's `context_destroy` before `retro_unload_game`, or it aborts.
