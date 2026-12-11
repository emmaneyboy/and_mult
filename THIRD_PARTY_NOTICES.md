# Third-party notices

nzdnstt uses the components below under their upstream licenses. The Android build gathers the license and patent files for the compiled Go modules and hev-socks5-tunnel submodules under `assets/licenses/` in the APK.

| Component | License or upstream notices |
| --- | --- |
| Go runtime and `golang.org/x/*`, including the SSH package patched in `native/ssh/` | [Go license](https://go.dev/LICENSE), [patent grant](https://go.dev/PATENTS), and per-module notices |
| DNSTT | [CC0 1.0](https://www.bamsoftware.com/software/dnstt/) |
| flynn/noise, kcp-go and smux, and their dependencies | Per-module license files; versions and hashes are in `native/core/go.mod` and `native/core/go.sum` |
| hev-socks5-tunnel and its pinned submodules | [Upstream source and licenses](https://github.com/heiher/hev-socks5-tunnel); per-component notices are packaged with the APK |
| AndroidX, Jetpack Compose and Kotlin coroutines | [Apache License 2.0](licenses/Apache-2.0.txt), packaged with the APK; see [AndroidX](https://github.com/androidx/androidx) and [Kotlin coroutines](https://github.com/Kotlin/kotlinx.coroutines) |

The SSH compression code links against the platform zlib. Test-only libraries and temporary CI fixtures are not shipped with the APK.
