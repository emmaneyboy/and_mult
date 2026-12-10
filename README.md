# DNSTT Android

An Android VPN for independent DNSTT-over-UDP + SSH clones. Targets `arm64-v8a` phones and tablets on Android 8.0 (API 26) or later.

```text
Android apps → VpnService TUN → hev-socks5-tunnel → SOCKS5 127.0.0.1:10808
                                                   ├─ SSH 1 over DNSTT 1 → UDP resolver
                                                   ├─ SSH 2 over DNSTT 2 → UDP resolver
                                                   └─ SSH N over DNSTT N → UDP resolver
```

## Build on GitHub

1. Upload or push the source tree, including `.github/workflows/`, to GitHub. Pushing to `main` or `master` starts **Android CI**. You can also select **Actions → Android CI → Run workflow** on the default branch.
2. Open the completed run and download the **`dnstt-android-debug-arm64`** artifact. Extract and install `app-debug.apk` on an ARM64 Android device. The workflow builds and includes both native libraries; no local build or Windows drivers are required.

For a distributable APK, set repository Actions secrets `ANDROID_KEYSTORE_BASE64` (base64 of the signing keystore file), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Push a `v*` tag, such as `v0.1.0`, to publish the signed `dnstt-android-arm64.apk` under **Releases**. Keep the same release signing key for updates and increment `versionCode` in `app/build.gradle.kts`. Debug APKs signed on different runners may require a fresh install, which removes the existing app's saved profiles.

## Connect and manage clones

1. Create a profile with a **UDP resolver IP** (IPv4 or IPv6, port 53 by default), the **DNSTT tunnel domain** such as `t.example.com`, its **64-character hex public key** from `server.pub`, and your **SSH username and password**. For a custom port use `8.8.8.8:53` or `[2001:4860:4860::8888]:53` format. The DNSTT server must forward to the SSH server; the SSH account must allow TCP forwarding, including TCP access to `1.1.1.1:53` for the VPN's DNS relay.
2. Choose **Add clones**, enter how many to create, and use **Connect VPN (all clones)** or **Start** on a single clone. Grant Android VPN permission. On first use, choose **Verify key** on a clone, compare the displayed SSH fingerprint with your provider, and trust it. The app then resumes clones waiting for that profile's key. The fingerprint verifies the server; your password logs in. Standard DNSTT also needs its own public key, even when logging into SSH with a password.
3. Use a clone's **Stop**, **Restart**, **Duplicate**, **Weight**, or **Delete** controls while other clones continue to run. **Start clones** on a profile starts its saved clones without restarting any already running. You can keep up to 32 clones across profiles. Changes to connection settings apply on the next start or reconnect; clone weight updates apply immediately. Profiles and clone definitions are encrypted on the device and can be reused after restarting the app.

Each new TCP flow is assigned to a live clone using its configured weight, channel-open latency, active flow count, and recent transport failures. The balancer can try another clone when a new connection fails. Established TCP streams are tied to their original clone. If the VPN is established and all clones stop, traffic stays paused until a clone starts or you disconnect the VPN.

## Traffic support and verification

- The VPN captures IPv4 and IPv6 app traffic and forwards TCP through SSH. Android DNS sent to the VPN's DNS address is relayed as TCP through SSH. The outer DNSTT transport uses only UDP. Other app UDP traffic (including QUIC) is unsupported.
- CI exercises SSH host verification, TCP forwarding, clone isolation, failover, DNS relay, and cancellation against an upstream DNSTT server and a local SSH test server. It also verifies that both native libraries are packaged in the APK. Confirm Android VPN routing and reconnect behavior on an ARM64 device with your DNSTT-to-SSH server.
- [Native dependencies and build details](native/README.md).
