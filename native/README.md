# Native integration (required before a functional release)

This repository intentionally does not bundle unverified or unaudited native
executables. The Kotlin app contains explicit adapter boundaries, not fake
successful tunnel states.

## Required native deliverables

1. Build a DNSTT client for Android `arm64-v8a` using the upstream DNSTT source
   and its documented client CLI. Pin an immutable upstream commit and verify
   checksums/signatures in CI.
2. Build `hev-socks5-tunnel` for Android `arm64-v8a` using its upstream Android
   build instructions / JNI interface. Integrate the resulting `.so` under
   `app/src/main/jniLibs/arm64-v8a/`.
3. Implement an SSH client adapter with password authentication, strict host
   key verification (TOFU/pinned fingerprint), and one isolated dynamic
   forward per clone. Never disable host-key checking globally.
4. Implement a supervisor that owns each child process, stdout/stderr, exit
   code, restart backoff, and termination. Do not share process handles.
5. Bridge `VpnService`'s TUN file descriptor to hev's JNI API and route its
   SOCKS5 upstream to `127.0.0.1:10808`.
6. Add integration tests on a real ARM64 Android device/emulator with a
   controlled DNSTT + SSH server.

The DNSTT server public key is separate from SSH user/password credentials.
The DNSTT key remains mandatory for authenticating the DNSTT server.
