package com.emmaneyboy.nzdnstt

import android.app.Application
import com.emmaneyboy.nzdnstt.clones.CloneManager

class TunnelApplication : Application() {
    val clones by lazy { CloneManager(this) }
}
