# EOS 3DS Test

A separate app that answers one question: how fast do 3DS games run on a given phone? It has its own app ID and shares nothing with EOS. It is also the example for the two modules it is built from, [`threeds-core`](../../modules/threeds-core/README.md) and [`zip-import`](../../modules/zip-import/README.md).

- **Build:** run `modules/threeds-core/fetch-core.ps1` once, then `build.ps1`. It uses EOS's own `.android-toolchain`.
- **Virtual phone:** it offers only OpenGL ES 3.1. Use Android's ANGLE for this app with `debug.angle.feature_overrides_enabled=exposeES32ForTesting`, and tick Compatibility graphics, because geometry shaders do not work there.
