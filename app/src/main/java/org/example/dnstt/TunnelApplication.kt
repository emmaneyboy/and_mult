package org.example.dnstt

import android.app.Application
import org.example.dnstt.clones.CloneManager

class TunnelApplication : Application() {
    val clones by lazy { CloneManager(this) }
}
