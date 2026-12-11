# Native components

`build-android.sh` runs in [Android CI](../.github/workflows/android-build.yml). It writes the ARM64 native libraries and license notices under `app/build/generated/native/`, which Gradle includes in the APK.

- **`libdnstt_core.so`** builds from `core/` using Go and the Android NDK. Each clone uses a separately protected UDP socket, DNSTT client ID and KCP/Noise/smux session, and password-authenticated SSH connection. The DNSTT framing follows [upstream DNSTT](https://www.bamsoftware.com/software/dnstt/), CC0-1.0. `core/go.mod` and `core/go.sum` pin and checksum Go dependencies, including DNSTT `v1.20260501.0`. The GitHub Actions tests and Android build use `ssh/prepare.sh` to add delayed SSH compression (`zlib@openssh.com`) to a temporary copy of the pinned `golang.org/x/crypto` module, using the platform zlib.
- **`libhev-socks5-tunnel.so`** builds from [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) `2.21.0` (commit `74a76b9eca60f34b72f333f8664d353a0c9adf20`) and its pinned submodules. Its JNI worker borrows the Android VPN descriptor and uses an authenticated SOCKS5 listener on loopback. The generated SOCKS credential is separate from all profile credentials.

The build checks 16 KiB ELF segment alignment and required JNI symbols. The test server and its temporary keys are used only on the GitHub runner; the APK contains the client and the TUN bridge.
