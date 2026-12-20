package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppDatabase
import com.example.data.AppSettings
import com.example.data.DisplayDialect
import com.example.data.SettingsRepository
import com.example.data.WordEntity
import com.example.data.WordRepository
import com.example.service.OverlayRuntimeState
import com.example.service.OverlayStateBus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val wordRepository = WordRepository(AppDatabase.getInstance(application).wordDao())
    private val settingsRepository = SettingsRepository(application)

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val overlayState: StateFlow<OverlayRuntimeState> = OverlayStateBus.state

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val filteredWords: StateFlow<List<WordEntity>> = _searchQuery
        .flatMapLatest { query ->
            wordRepository.searchWords(query, null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _showOnboarding = MutableStateFlow(false)
    val showOnboarding: StateFlow<Boolean> = _showOnboarding.asStateFlow()

    init {
        viewModelScope.launch {
            var checkedOnboarding = false
            settingsRepository.settings.collect { appSettings ->
                if (!checkedOnboarding) {
                    checkedOnboarding = true
                    if (!appSettings.hasCompletedOnboarding) {
                        _showOnboarding.value = true
                    }
                }
                OverlayStateBus.update {
                    it.copy(displayDialect = appSettings.defaultDialect)
                }
            }
        }
    }

    fun openOnboarding() {
        _showOnboarding.value = true
    }

    fun completeOnboarding() {
        _showOnboarding.value = false
        viewModelScope.launch {
            settingsRepository.setOnboardingCompleted(true)
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun deleteWord(id: Long) {
        viewModelScope.launch { wordRepository.deleteById(id) }
    }

    fun clearAllWords() {
        viewModelScope.launch { wordRepository.clearAll() }
    }

    fun setDefaultDialect(dialect: DisplayDialect) {
        viewModelScope.launch { settingsRepository.setDefaultDialect(dialect) }
    }

    fun toggleDialectQuick() {
        val next = settings.value.defaultDialect.toggle()
        setDefaultDialect(next)
    }

    fun setVadSensitivity(level: Int) {
        viewModelScope.launch { settingsRepository.setVadSensitivity(level) }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun startNewVideoSession() {
        OverlayStateBus.startNewVideoSession()
    }
}
