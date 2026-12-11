# Security assumptions

## Saved profiles and clones

Profiles, credentials, clone definitions, VPN settings, and trusted SSH fingerprints share an authenticated AES-256-GCM record. Android Keystore holds the non-exportable key. Each write uses a fresh provider-generated IV and authenticates the record's storage context. The record is written atomically under Android's app-private no-backup directory. Backup is disabled, and Android 12 and later have explicit backup and device-transfer exclusions for the legacy preferences.

Upgrades of the same app can read both previous encrypted formats. After a successful read, the app writes the new record and verifies that it was stored before removing the old copy. Older app builds cannot read the migrated record. A missing Keystore key or an unreadable or unauthenticated record stops loading without overwriting the saved data. A new installation cannot decrypt another installation's record. Portable profile files carry connection settings and the DNSTT public key; they omit SSH credentials and trusted fingerprints.

The storage protects against reading or editing the record at rest. It does not prevent replacing it with a previously saved valid copy. A compromised or rooted device, a live memory dump, and an attacker able to operate the unlocked app are outside this protection. The Keystore key is available to the app for background reconnects without an authentication prompt.

## SSH credentials in use

Password authentication remains available without a private key. If you import an SSH private key, the original file stays where you selected it. The app stores its copy and any passphrase in the encrypted record. A saved passphrase and encrypted key are available together to the app during login.

Credential fields are masked, and the profile-editing dialog blocks Android screen capture. Draft credentials are kept out of saved UI state. Credential buffers used for file import, profile encryption and the Kotlin/JNI/Go handoff are cleared after use. Go clears the input key and passphrase as soon as the signer has been parsed. Profile strings, input components and cryptographic library objects can still hold credentials in memory; this does not guarantee process-wide erasure.

## Network trust and logs

DNSTT authenticates the tunnel server using the saved DNSTT public key. SSH then checks the saved SHA-256 host fingerprint before offering either login method. On first use, compare the displayed fingerprint with an independent value from your provider before trusting it. A changed host key blocks authentication. The SSH server sees forwarded destinations and any traffic that is not independently encrypted, so use HTTPS where available.

Activity logs and notifications use fixed diagnostic messages and omit SSH passwords, client private keys, passphrases and fingerprints. The SSH and DNSTT paths do not log raw protocol errors. The loopback SOCKS proxy uses a fresh random credential for each VPN session.
