# nzdnstt

An Android VPN for independent DNSTT-over-UDP + SSH clones. Targets `arm64-v8a` phones and tablets on Android 8.0 (API 26) or later.

```text
Android apps → VpnService TUN → hev-socks5-tunnel → SOCKS5 127.0.0.1:10808
                                                   ├─ SSH 1 over DNSTT 1 → UDP resolver
                                                   ├─ SSH 2 over DNSTT 2 → UDP resolver
                                                   └─ SSH N over DNSTT N → UDP resolver
```

The VPN establishes the TUN only after a clone authenticates and can open a TCP channel to a configured VPN DNS server. Each clone owns its UDP socket and DNSTT, Noise and SSH sessions. The service supervises retries and keep-alive, and the local SOCKS proxy reserves a clone for each new TCP flow. Stopping a clone releases its upstream sessions; draining it leaves established flows in place until they finish. DNS queries to the virtual VPN addresses travel as DNS-over-TCP through SSH. UDP DNS to other port-53 addresses is redirected to configured DNS 1/DNS 2, also over SSH; DNS-over-TCP to the virtual addresses uses the same fallback, while TCP DNS to an app-selected server is forwarded to that server. The UDP resolver in each profile carries the outer DNSTT tunnel.

### App identity and migration

The application ID is `com.emmaneyboy.nzdnstt`. Android treats the ID change as a separate install. Export profiles from the previous app before switching, then import them, re-enter SSH credentials, verify the host keys, and recreate clones. The new app cannot access the old app's Keystore, settings or traffic totals.

## Build on GitHub

1. Upload or push the source tree, including `.github/workflows/`, to GitHub. Pushing to `main` or `master` starts **Android CI**. You can also select **Actions → Android CI → Run workflow** on the default branch.
2. Open the completed run and download the **`dnstt-android-debug-arm64`** artifact. Extract and install `app-debug.apk` on an ARM64 Android device. The workflow builds and includes both native libraries; no local build or Windows drivers are required.

For a distributable APK, set these repository secrets in **Settings → Secrets and variables → Actions**:

- `ANDROID_KEYSTORE_BASE64`: standard base64 of the complete JKS or PKCS#12 signing keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: the password that opens the keystore.
- `ANDROID_KEY_ALIAS`: the alias of the signing key in that keystore.
- `ANDROID_KEY_PASSWORD`: the password for that key entry.

Push a `v*` tag to publish the signed `dnstt-android-arm64.apk` under **Releases**. CI builds an unsigned APK, then the signing job verifies the signed APK and its zip alignment before publishing. Keep a secure backup of the keystore and use the same signing key for upgrades of this app ID. Debug builds signed with different keys may require a fresh install.

### Local build prerequisites

GitHub Actions is the default build and test path. The matching local toolchain is Linux x86-64, Go 1.26, JDK 17, Gradle 8.9, Android SDK/API 35 with build-tools 35.0.0, and NDK 27.3.13750724. The workflow installs host zlib development headers for native tests. It runs `native/build-android.sh` before Gradle; the Android build expects both generated ARM64 libraries and their notices. See [native build details](native/README.md).

## Connect and manage clones

1. In **Profiles**, enter one or more **UDP resolver IPs**, the **DNSTT tunnel domain** such as `t.example.com`, its **64-character hex public key** from `server.pub`, and your **SSH username**. Choose **Password** or import an **OpenSSH or PEM private key** up to 32 KB with its passphrase if encrypted. Install the corresponding public key on the SSH server. Separate resolvers with commas or newlines; port 53 is the default. Custom ports use `8.8.8.8:53` or `[2001:4860:4860::8888]:53` format. The DNSTT server must forward to SSH, which needs TCP access to the configured VPN DNS servers (`1.1.1.1:53` by default).
2. Choose **Add clones**, then **Connect VPN** on the overview or **Start** on one clone. The overview selects clones whose profiles have credentials, according to **Settings → DNSTT tunnels**. Grant Android VPN permission. On first use, choose **Verify key** on a clone and compare the displayed SSH fingerprint with your provider. After you trust it, the app resumes clones waiting for that profile's key.
3. In **Clones**, use **Select clones** to manage several clones at once. The profile filter scopes **Select all shown**. **Drain and stop** gives a clone's existing connections up to two minutes to finish while new ones use other clones. If every clone is draining, new connections fail until a clone accepts traffic again. **Cancel drain** lets the clone accept new connections again; **Stop** closes its connections immediately. Restart skips clones that are still draining. In **Profiles**, use **Select profiles** to delete multiple profiles and their clones together. Long-press and drag a profile by its handle to reorder the list. A profile's actions can duplicate its settings. Duplicating copies credentials and trusted host identity on this device but does not copy its clones. Up to 32 clones can be saved across profiles.

### Resolver assignment and load balancing

**Even distribution** assigns new clones to the least-used resolver in their profile. **Random** picks a resolver independently for each clone. Assignments are saved with the clones. Editing the pool or choosing **Reassign resolvers** updates assignments for the next connection; active tunnels keep their current resolver. Existing profiles with one resolver keep using it after the upgrade.

In Multiple mode, change the routing policy under **Overview → Load balancing**. Mode changes affect new connections. Every mode selects from the same available clones, and the balancer can try another clone when a connection fails.

- **Adaptive:** Samples in proportion to weight adjusted for active connections, latency, and recent transport failures.
- **Adaptive (Desktop):** Uses the desktop app's deterministic score: 50% projected load relative to weight, 30% normalized latency, and 20% recent failure rate. Missing latency uses a 250 ms midpoint.
- **Round robin (Desktop):** Cycles through eligible clones in stable pool order.
- **Least connections (Desktop):** Selects the clone with the fewest active connections, without adjusting for weight.
- **Least latency (Desktop):** Selects the lowest measured latency, then the clone with fewer active connections; unmeasured latency sorts last.
- **Weighted round robin (Desktop):** Uses the desktop app's smooth current-weight algorithm and resets its progress when eligible clones or their weights change.
- **Power of two choices (Desktop):** Samples two distinct eligible clones and selects the one with fewer active connections.
- **Weighted least connections:** Favors the lightest current load relative to clone weight.
- **Weighted round robin:** Cycles through clones proportionally to weight, interleaving selections.
- **Lowest latency:** Prefers the fastest channel opens, adjusted for recent transport failures.
- **Power of two choices (P2C):** Samples two distinct available clones and picks the one with the better Adaptive score.
- **Weighted random:** Draws a clone with odds proportional to its weight.
- **Random:** Gives each available clone equal odds.
- **Priority / failover:** Uses clone weight as priority, with higher weights first. Equal weights share a tier, where the clone with fewer active connections goes first. Lower tiers are used when higher tiers are unavailable or at their active-connection or pending-open limits. Use **Change weight** on a clone to set its priority.
- **Least response time:** Uses a separate moving average that gives the latest successful channel open or keep-alive probe half the weight. It also accounts for recent transport failures.

### VPN settings and notification controls

- **Back button:** Choose **Minimize app**, **Stay in app**, **Exit app**, or **Ask every time** under Settings. On other screens, Back returns to Overview. Exit closes the app task but leaves an active VPN tunnel running; stop the tunnel from Overview or its notification.
- **VPN notifications:** Allow notifications on Android 13 or later to see the VPN state and the **Stop** and **Restart** actions in the notification area. Restart reconnects the selected clones. **Keep disconnected status** leaves a dismissible notification that can restart the same selection, without leaving the VPN running.
- **Quick Settings:** Add the **nzdnstt** tile using Android's Quick Settings editor. It disconnects an active VPN or reconnects the previous selection while the app process is running. After a fresh process start it uses the Overview selection.
- **Battery and background activity:** **Ignore battery optimizations** is off unless you grant the optional Android system exemption. Requesting it is user-initiated; Android shows its confirmation, and the switch reflects the system's actual state. Without the exemption, Android may defer probes and reconnect attempts during Doze. This does not guarantee every manufacturer's unrestricted mode or override Battery Saver and data policies. The VPN remains a foreground service with a low-importance ongoing notification; polling backs off to 15 seconds with the screen off and 60 seconds in Doze, and resumes promptly when the power state changes.
- **DNSTT tunnels:** **Single** keeps one clone active; select a clone's **Start** button to switch to it. **Multiple** runs the selected clones together. Set 0–20 automatic retries per clone after a retryable failure (default 3; 0 disables retries). Android's VPN interface closes and normal routing resumes after the last clone stops or runs out of retries. Waiting for SSH verification does not keep an otherwise idle VPN interface open.
- **VPN DNS:** Set **DNS 1** and an optional **DNS 2** for Android DNS over SSH. Both accept numeric IPv4 or IPv6 addresses with port 53 by default. DNS 2 is tried if DNS 1 times out, returns SERVFAIL/REFUSED, or cannot be opened. With only one distinct upstream, the request is retried once after a failure. UDP port 53 requests sent to an app-selected resolver are redirected to these configured servers. The VPN applies new DNS settings when you disconnect and reconnect.
- **SSH transport:** Use **Automatic** cipher negotiation or select ChaCha20-Poly1305 or an AES cipher supported by your SSH server. **Enable SSH compression** (off by default) negotiates compression after login when supported. Cipher and compression changes apply on the next clone connection or **Restart**.
- **Keep alive:** Checks SSH every 120 seconds by default, with a 20-second timeout. This is the recommended interval without the optional battery exemption and reduces probes at the cost of slower failure detection. You can choose a shorter 5–900-second interval. Set an optional numeric forwarding target such as `1.1.1.1:443` (or `[2001:db8::1]:443`) to check TCP forwarding. The probe sends no application data. A failed check follows the configured retry policy. While Android restricts network access in Doze, the app pauses new SSH probes and reconnect attempts until restrictions lift. Existing saved intervals are retained on upgrade.
- **DNSTT socket buffers:** Send and receive sizes can each be set from 4 KiB to 1 MiB, with a default of 32 KiB. Android may adjust the effective sizes. Buffer and keep-alive changes apply on the next clone connection or **Restart**.
- **Clone capacity:** Adjust **Maximum flows per clone** from 1 to 192 (default 192). It applies on the next connection. The native pool also caps simultaneous pending channel opens at 16 per clone, with up to three available clones tried per flow.

### Split tunneling

In **Settings → Split tunneling**, choose **Include selected apps** to route only those apps through the VPN, or **Exclude selected apps** to let those apps connect directly. Each mode has its own saved app selection; changing one does not change the other. **Off** is the default and routes all apps through the VPN without clearing either selection. In the mode-specific app picker, search by app name or package name, select all matching installed apps, or clear that mode's selection with **Select none**. Choose **Done**, then **Save**. Disconnect and reconnect to apply the new rules.

The picker lists apps with a launcher activity visible to the current Android user. Android applies the rules by app UID, so apps sharing a UID are routed together. Uninstalled selections are skipped. If none of the apps in Include mode can be added, the VPN reports an error and does not start. Apps outside the VPN use normal Android routing, and the VPN is not a kill switch. Apps routed through it are still subject to the [traffic limitations](#traffic-support-and-verification) below.

### Profile files, logs, and traffic

- **Profiles → Import / Export all**, or **Export profile** from a profile's menu, opens Android's file picker. Portable JSON contains connection settings, resolver assignments and the selected SSH authentication method. SSH passwords, private keys, passphrases and trusted SSH fingerprints stay on the device. Imports create new profiles; add their credentials before connecting. See [security assumptions](docs/security.md).
- **Logs** shows the latest 250 connection and management events while the app process is running. **Capture activity** disables new entries, and **Clear logs** removes existing ones. Logs exclude credentials, keys, and traffic destinations.
- **Overview → Traffic** shows download and upload totals for the current or most recent session and for all sessions combined. **Reset traffic** clears both sets of totals and can be used while connected. The app counts bytes at the Android VPN interface and saves totals periodically and on disconnect.

## Traffic support and verification

- The VPN captures IPv4 and IPv6 traffic from apps covered by its routing policy and forwards TCP through SSH. DNS requests are relayed to configured upstreams using DNS-over-TCP through SSH; there is no direct DNS fallback. Apps using DNS-over-HTTPS or DNS-over-TLS over TCP can use ordinary TCP forwarding, but this app does not intercept their encrypted DNS. Other app UDP traffic, including QUIC and DNS-over-QUIC, is unsupported. A UDP DNS response that is too large is marked truncated so Android can retry the virtual DNS address over TCP.
- CI tests profile files, settings and upgrade defaults, selection and retry behavior, and the native routing policies. Local runner-only servers exercise passwords and encrypted SSH keys, host trust, compression, forwards and keep-alive, draining, failover, DNS relay, and cancellation. APK checks verify the app ID, both ARM64 libraries, notices, and 16 KiB alignment.
- [Manual VPN checklist](docs/manual-testing.md) · [Native build details](native/README.md) · [Third-party notices](THIRD_PARTY_NOTICES.md)
