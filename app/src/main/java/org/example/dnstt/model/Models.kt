package org.example.dnstt.model

import java.util.UUID

data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Profile",
    val host: String,
    val sshPort: Int = 22,
    val sshUser: String,
    val sshPassword: String,
    val dnsttServerPublicKey: String = "",
    val dnsttResolver: String = "",
    val weight: Int = 1
)

enum class CloneState { CREATED, STARTING, RUNNING, STOPPING, STOPPED, FAILED }

data class CloneInstance(
    val id: String = UUID.randomUUID().toString(),
    val profileId: String,
    val ordinal: Int,
    val dnsttPort: Int,
    val socksPort: Int,
    val weight: Int,
    val state: CloneState = CloneState.CREATED,
    val latencyMs: Long? = null,
    val failureRate: Double = 0.0,
    val activeConnections: Int = 0
)
