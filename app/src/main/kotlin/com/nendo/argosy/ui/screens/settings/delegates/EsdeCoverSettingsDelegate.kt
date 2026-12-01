package com.nendo.argosy.ui.screens.settings.delegates

import com.nendo.argosy.data.frontend.EsdeBackfillResult
import com.nendo.argosy.data.frontend.EsdeCoverWriter
import com.nendo.argosy.data.frontend.EsdeMediaLayout
import com.nendo.argosy.data.preferences.UserPreferences
import com.nendo.argosy.data.preferences.UserPreferencesRepository
import com.nendo.argosy.ui.screens.settings.EsdeBackfillStatus
import com.nendo.argosy.ui.screens.settings.EsdeCoversState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

class EsdeCoverSettingsDelegate @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
    private val coverWriter: EsdeCoverWriter
) {
    private val _state = MutableStateFlow(EsdeCoversState())
    val state: StateFlow<EsdeCoversState> = _state.asStateFlow()

    private val _openMediaPickerEvent = MutableSharedFlow<Unit>()
    val openMediaPickerEvent: SharedFlow<Unit> = _openMediaPickerEvent.asSharedFlow()

    fun hydrate(prefs: UserPreferences) {
        _state.update {
            it.copy(
                enabled = prefs.esdeCoversEnabled,
                customMediaPath = prefs.esdeMediaPath,
                effectiveMediaPath = prefs.esdeMediaPath ?: EsdeMediaLayout.defaultMediaDir(prefs.romStoragePath)
            )
        }
    }

    fun toggleEnabled(scope: CoroutineScope) {
        scope.launch {
            val next = !_state.value.enabled
            preferencesRepository.setEsdeCoversEnabled(next)
            _state.update { it.copy(enabled = next, backfill = EsdeBackfillStatus.Idle) }
        }
    }

    fun openMediaPicker(scope: CoroutineScope) {
        scope.launch { _openMediaPickerEvent.emit(Unit) }
    }

    fun setMediaPath(scope: CoroutineScope, path: String?) {
        scope.launch {
            preferencesRepository.setEsdeMediaPath(path)
            val effective = coverWriter.mediaDir()?.path
            _state.update {
                it.copy(customMediaPath = path, effectiveMediaPath = effective, backfill = EsdeBackfillStatus.Idle)
            }
        }
    }

    fun writeAllInstalled(scope: CoroutineScope) {
        if (_state.value.backfill is EsdeBackfillStatus.Running) return
        _state.update { it.copy(backfill = EsdeBackfillStatus.Running(0, 0)) }
        scope.launch {
            try {
                val result = coverWriter.writeAllInstalled { done, total ->
                    _state.update { it.copy(backfill = EsdeBackfillStatus.Running(done, total)) }
                }
                _state.update { it.copy(backfill = result.toStatus()) }
            } finally {
                _state.update { state ->
                    if (state.backfill is EsdeBackfillStatus.Running) {
                        state.copy(backfill = EsdeBackfillStatus.Idle)
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun pruneUninstalled(scope: CoroutineScope) {
        scope.launch { coverWriter.pruneUninstalled() }
    }

    private fun EsdeBackfillResult.toStatus(): EsdeBackfillStatus = when (this) {
        is EsdeBackfillResult.Done -> EsdeBackfillStatus.Done(written, keptExisting, noCover + notPlaceable)
        EsdeBackfillResult.NothingInstalled -> EsdeBackfillStatus.NothingInstalled
        is EsdeBackfillResult.Unwritable -> EsdeBackfillStatus.Unwritable(dir)
        EsdeBackfillResult.NoMediaDir -> EsdeBackfillStatus.NoMediaDir
        EsdeBackfillResult.Disabled -> EsdeBackfillStatus.Idle
    }
}
