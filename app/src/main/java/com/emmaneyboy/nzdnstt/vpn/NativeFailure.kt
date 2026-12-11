package com.emmaneyboy.nzdnstt.vpn

import com.emmaneyboy.nzdnstt.model.SshAuthentication

internal enum class NativeFailure(val code: String, val message: String, val retryable: Boolean = false) {
    RESOLVER("resolver", "Could not reach the profile's UDP resolver. Check the resolver and your network.", true),
    DNSTT_CONFIG("config", "Check the DNSTT domain and public key in Profiles."),
    SETTINGS("settings", "Check the resolver in Profiles and the connection options in Settings."),
    BUFFER("buffers", "Android rejected a UDP socket buffer size. Check DNSTT socket buffers in Settings."),
    DNSTT("dnstt", "DNSTT did not respond. Check its UDP resolver, domain and public key.", true),
    ALGORITHMS("algorithms", "No compatible SSH algorithm. Try Automatic under Settings → SSH transport."),
    SSH("ssh", "SSH did not respond or could not finish login. Check that the DNSTT server forwards to SSH.", true),
    AUTH("auth", "SSH rejected password login. Check the username, password and server settings."),
    CREDENTIALS("credentials", "Add the selected type of SSH credential in Profiles."),
    PRIVATE_KEY("key", "SSH could not read the private key. Import a valid OpenSSH or PEM key in Profiles."),
    PASSPHRASE("key_passphrase", "Enter the correct passphrase for the encrypted SSH key in Profiles."),
    FORWARD("forward", "SSH could not reach a VPN DNS server. Check DNS settings and allow TCP forwarding on the SSH server."),
    CHANGED("changed", "The SSH host key changed. Verify the new key with your provider before forgetting the saved key."),
    KEEPALIVE("keepalive", "The keep-alive check failed. Check the network and any configured forwarding target.", true),
    DOWN("down", "The SSH tunnel disconnected.", true),
    NATIVE("native", "The native VPN library did not start. Reinstall the APK built for this device."),
    UNKNOWN("", "The SSH tunnel could not connect.");

    fun detail(auth: SshAuthentication): String = if (this == AUTH && auth == SshAuthentication.PRIVATE_KEY) {
        "SSH rejected public-key login. Check the username and install the matching public key on the SSH server."
    } else message

    companion object {
        private val trustStatus = Regex("trust:(SHA256:[A-Za-z0-9+/]{43})")

        fun fromCode(code: String): NativeFailure = entries.firstOrNull { it.code == code } ?: UNKNOWN

        fun fingerprint(status: String): String? = trustStatus.matchEntire(status)?.groupValues?.get(1)
    }
}
