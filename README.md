# nzdnstt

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

For a distributable APK, set repository Actions secrets `ANDROID_KEYSTORE_BASE64` (base64 of the signing keystore file), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD`. Push a `v*` tag, such as `v0.3.0`, to publish the signed `dnstt-android-arm64.apk` under **Releases**. The app ID is unchanged; install an APK signed with the same key to retain your saved profiles and clones. Debug APKs signed with different keys may require a fresh install.

## Connect and manage clones

1. In **Profiles**, create a profile with one or more **UDP resolver IPs**, the **DNSTT tunnel domain** such as `t.example.com`, its **64-character hex public key** from `server.pub`, and your **SSH username and password**. Separate resolvers with commas or newlines; port 53 is the default. Custom ports use `8.8.8.8:53` or `[2001:4860:4860::8888]:53` format. The DNSTT server must forward to SSH, which needs TCP access to the configured VPN DNS servers (`1.1.1.1:53` by default).
2. Choose **Add clones**, then **Connect VPN** on the overview or **Start** on one clone. The overview selects clones whose profiles have passwords, according to **Settings → DNSTT tunnels**. Grant Android VPN permission. On first use, choose **Verify key** on a clone and compare the displayed SSH fingerprint with your provider. After you trust it, the app resumes clones waiting for that profile's key. The fingerprint verifies the SSH server; your password logs in.
3. In **Clones**, use **Select clones** to start, stop, restart, or delete several clones at once. The profile filter scopes **Select all shown**. The menu on each clone offers **Restart**, **Duplicate**, **Change weight**, and **Delete clone**. In **Profiles**, the profile menu's **Clear all clones** stops and removes that profile's clones after confirmation. Up to 32 clones can be saved across profiles.

### Resolver assignment and load balancing

**Even distribution** assigns new clones to the least-used resolver in their profile. **Random** picks a resolver independently for each clone. Assignments are saved with the clones. Editing the pool or choosing **Reassign resolvers** updates assignments for the next connection; active tunnels keep their current resolver. Existing profiles with one resolver keep using it after the upgrade.

In Multiple mode, change the routing policy under **Overview → Load balancing**. Mode changes affect new connections. Every mode selects from the same available clones, and the balancer can try another clone when a connection fails.

Alongside **Adaptive**, **Weighted least connections**, **Weighted round robin**, and **Lowest latency**, you can choose:

- **Power of two choices (P2C):** Samples two distinct available clones and picks the one with the better Adaptive score.
- **Weighted random:** Draws a clone with odds proportional to its weight.
- **Random:** Gives each available clone equal odds.
- **Priority / failover:** Uses clone weight as priority, with higher weights first. Equal weights share a tier, where the clone with fewer active connections goes first. Lower tiers are used when higher tiers are unavailable or at their active-connection or pending-open limits. Use **Change weight** on a clone to set its priority.
- **Least response time:** Uses a separate moving average that gives the latest successful channel open or keep-alive probe half the weight. It also accounts for recent transport failures.

### VPN settings and notification controls

- **VPN notifications:** Allow notifications on Android 13 or later to see the VPN state and the **Stop** and **Restart** actions in the notification area. Restart reconnects the selected clones. **Keep disconnected status** leaves a dismissible notification that can restart the same selection, without leaving the VPN running.
- **DNSTT tunnels:** **Single** keeps one clone active; select a clone's **Start** button to switch to it. **Multiple** runs the selected clones together. Set how many automatic retries each clone gets after a retryable failure (default 3, `0` disables retries). Android's VPN interface closes and normal routing resumes after the last clone stops or runs out of retries. Waiting for SSH verification does not keep an otherwise idle VPN interface open.
- **VPN DNS:** Set **DNS 1** and an optional **DNS 2** for Android DNS over SSH. Both accept numeric IPv4 or IPv6 addresses with port 53 by default. The VPN applies new DNS settings when you disconnect and reconnect.
- **SSH transport:** Use **Automatic** cipher negotiation or select ChaCha20-Poly1305 or an AES cipher supported by your SSH server. **Enable SSH compression** (off by default) negotiates compression after login when supported. Cipher and compression changes apply on the next clone connection or **Restart**.
- **Keep alive:** Checks SSH every 25 seconds by default, with a 20-second timeout. Set an optional numeric forwarding target such as `1.1.1.1:443` (or `[2001:db8::1]:443`) to check whether the clone can open a TCP forward through SSH. The probe sends no application data. A failed check triggers the configured retry policy. Settings and running clone cards show successful checks.
- **DNSTT socket buffers:** Send and receive sizes default to **32,768 bytes each**. These are the UDP socket buffer requests for each clone; Android may adjust the effective sizes. Buffer and keep-alive changes apply on the next clone connection or **Restart**.

### Profile files, logs, and traffic

- **Profiles → Import / Export all**, or **Export profile** from a profile's menu, opens Android's file picker. Profile JSON contains connection settings, the resolver pool, its assignment policy, and the default weight. SSH passwords and trusted SSH fingerprints stay on the device. Imports create new profiles; add their passwords before connecting. Saved profiles and clone definitions are encrypted on-device.
- **Logs** shows the latest 250 connection and management events while the app process is running. **Capture activity** disables new entries, and **Clear logs** removes existing ones. Logs exclude credentials, keys, and traffic destinations.
- **Overview → Traffic** shows download and upload totals for the current or most recent session and for all sessions combined. **Reset traffic** clears both sets of totals and can be used while connected. The app counts bytes at the Android VPN interface and saves totals periodically and on disconnect.

## Traffic support and verification

- The VPN captures IPv4 and IPv6 app traffic and forwards TCP through SSH. Android DNS sent to the VPN's DNS address is relayed as TCP through SSH. The outer DNSTT transport uses only UDP. Other app UDP traffic (including QUIC) is unsupported.
- CI tests profile-file contents, upgrade defaults, single/multiple selection, retry exhaustion, and load-balancing selection. It checks forwarded keep alive, SSH verification, TCP forwarding, clone isolation, failover, DNS relay, and cancellation using local test servers, and verifies that both native libraries are packaged in the APK.
- [Native dependencies and build details](native/README.md).
