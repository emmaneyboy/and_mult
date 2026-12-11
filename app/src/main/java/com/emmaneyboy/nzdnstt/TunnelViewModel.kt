package com.emmaneyboy.nzdnstt

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.emmaneyboy.nzdnstt.clones.CloneManager
import com.emmaneyboy.nzdnstt.model.TunnelProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed interface TunnelDialog {
    data class Profile(val profile: TunnelProfile, val editing: Boolean) : TunnelDialog
    data class Number(val title: String, val label: String, val value: String, val save: suspend (Int) -> Unit) : TunnelDialog
    data class Confirm(val title: String, val detail: String, val label: String, val confirm: suspend () -> Unit) : TunnelDialog
    data object ChooseProfile : TunnelDialog
    data object ChooseBalancing : TunnelDialog
}

// The application repository is also used by the VPN and the tile; only screen state lives here.
internal class TunnelViewModel(val manager: CloneManager) : ViewModel() {
    var dialog by mutableStateOf<TunnelDialog?>(null)
    var error by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    val snackbar = SnackbarHostState()

    fun dismiss() {
        if (!busy) clearDialog()
    }

    private fun clearDialog() {
        dialog = null
        error = null
    }

    fun message(text: String) {
        viewModelScope.launch { snackbar.showSnackbar(text) }
    }

    fun submit(fallback: String = "Could not save changes on this device.", action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        val submittedFrom = dialog
        fun showFailure(text: String) {
            if (submittedFrom != null && dialog === submittedFrom) error = text else message(text)
        }
        viewModelScope.launch {
            try {
                action()
                if (dialog === submittedFrom) clearDialog()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                showFailure(failure.message ?: fallback)
            } catch (_: Exception) {
                showFailure(fallback)
            } finally {
                busy = false
            }
        }
    }
}
