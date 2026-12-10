# DNSTT Android — ARM64 project scaffold

Kotlin/Jetpack Compose Android project for managing independent DNSTT + SSH
clone instances and routing TCP SOCKS5 connections through a local adaptive
selector. Target ABI: `arm64-v8a`; minimum Android: API 26.

## Status: integration scaffold, not a production-ready VPN

The project establishes the Android app structure, lifecycle model, VPN
permission/service shell, adaptive endpoint-selection logic, unit tests and
GitHub Actions packaging workflow. The native DNSTT client, SSH transport,
hev TUN bridge and complete SOCKS5 stream relay still require integration.
Those pieces are marked explicitly in `native/README.md` and fail closed
rather than reporting false connectivity.

**Do not install or rely on this build for privacy/security-sensitive traffic.**
A VPN service shell without a TUN-to-proxy data plane does not tunnel traffic.

## Build

Requires JDK 17, Android SDK platform 35, Android build tools 35 and Gradle 8.9+.

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

APK output (after successful Android build):
`app/build/outputs/apk/debug/app-debug.apk`

Push to `main` or open a pull request to run CI. Create a `v0.1.0` tag to
trigger the release workflow. Configure signing secrets and a signed release
build before distributing publicly.

## Architecture

- Profile: reusable server and authentication configuration.
- Clone: independent runtime record, ports, weight and lifecycle state.
- CloneBackend: adapter boundary for native DNSTT + SSH process supervision.
- AdaptiveScheduler: chooses a healthy upstream for each new connection.
- SOCKS5 listener: localhost TCP CONNECT ingress on port 10808.
- VpnService: Android TUN ownership and permission boundary.
- Native layer: DNSTT, SSH forwarding and hev TUN-to-SOCKS bridge.

## Security model

- Store passwords using Android Keystore-backed encryption before production.
- Verify/pin SSH host keys; password authentication does not authenticate the
  server. Do not use permissive host-key callbacks.
- Keep the DNSTT server public key; SSH credentials cannot replace it.
- Never log passwords, private keys, session tokens or full connection secrets.
- Bind local SOCKS5 only to loopback.
- Existing TCP sessions cannot be migrated transparently between SSH tunnels;
  failover applies to new connections or application-level reconnects.

## Scope

This initial design is TCP-only. SOCKS5 UDP ASSOCIATE is not implemented.
Full-tunnel IPv4/IPv6, DNS leak prevention, kill switch behavior, captive portal
handling, battery/background restrictions, process isolation and real-device
network-change testing must be completed before production release.

## License

Add a license only after reviewing the licenses of every upstream native
dependency and confirming redistribution rights.
