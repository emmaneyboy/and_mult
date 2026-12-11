package com.emmaneyboy.nzdnstt.vpn

import com.emmaneyboy.nzdnstt.model.SshAuthentication

internal enum class NativeFailure(val code: String, val message: String, val retryable: Boolean = false) {
    RESOLVER("resolver", "Could not reach the profile's UDP resolver. Check the resolver and your network.", true),
    RESOLVER_CONFIG("resolver_config", "The UDP resolver address is invalid. Edit the resolver in Profiles."),
    RESOLVER_SOCKET("resolver_socket", "Android could not open a UDP socket for DNSTT. Check your network and try again.", true),
    VPN_PROTECTION("vpn_protect", "Android could not protect the DNSTT socket. Reconnect and grant VPN permission if prompted."),
    DNSTT_CONFIG("config", "Check the DNSTT domain and public key in Profiles."),
    SETTINGS("settings", "A connection option is invalid. Check the keep-alive, UDP buffers and SSH transport in Settings."),
    BUFFER("buffers", "Android rejected a UDP socket buffer size. Check DNSTT socket buffers in Settings."),
    DNSTT("dnstt", "DNSTT did not respond. Check its UDP resolver, domain and public key.", true),
    ALGORITHMS("algorithms", "No compatible SSH algorithm. Try Automatic under Settings → SSH transport."),
    SSH("ssh", "SSH did not respond or could not finish login. Check that the DNSTT server forwards to SSH.", true),
    AUTH("auth", "SSH rejected password login. Check the username, password and server settings."),
    CREDENTIALS("credentials", "Add the selected type of SSH credential in Profiles."),
    PRIVATE_KEY("key", "SSH could not read the private key. Import a valid OpenSSH or PEM key in Profiles."),
    PASSPHRASE_REQUIRED("key_passphrase_required", "This SSH private key is encrypted. Add its passphrase in Profiles."),
    PASSPHRASE("key_passphrase", "The SSH key passphrase was rejected. Check it in Profiles."),
    FORWARD("forward", "The SSH server refused TCP forwarding to VPN DNS. Check the SSH account's forwarding permissions."),
    DNS_UNREACHABLE("dns_unreachable", "SSH connected, but none of the configured VPN DNS servers could be reached. Check VPN DNS and SSH forwarding.", true),
    CHANGED("changed", "The SSH host key changed. Verify the new key with your provider before forgetting the saved key."),
    KEEPALIVE("keepalive", "The keep-alive check failed. Check the network and any configured forwarding target.", true),
    DOWN("down", "The SSH tunnel disconnected.", true),
    STOPPED("stopped", "The tunnel was stopped."),
    NATIVE("native", "The native VPN library did not start. Reinstall the APK built for this device."),
    UNKNOWN("", "The SSH tunnel could not connect.");

    fun detail(auth: SshAuthentication): String = when {
        this == AUTH && auth == SshAuthentication.PRIVATE_KEY ->
            "SSH rejected public-key login. Check the username and install the matching public key on the SSH server."
        this == CREDENTIALS -> auth.missingCredential
        else -> message
    }

    companion object {
        private val trustStatus = Regex("trust:(SHA256:[A-Za-z0-9+/]{43})")

        fun fromCode(code: String): NativeFailure = entries.firstOrNull { it.code == code } ?: UNKNOWN

        fun fingerprint(status: String): String? = trustStatus.matchEntire(status)?.groupValues?.get(1)
    }
}
