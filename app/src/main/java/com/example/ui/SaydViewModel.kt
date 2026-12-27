package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.SaydAiPipeline
import com.example.data.CandidateCodec
import com.example.data.CandidateLink
import com.example.data.HuntEntity
import com.example.data.HuntRepository
import com.example.data.HuntStatus
import com.example.data.SaydDatabase
import com.example.data.SaydSettings
import com.example.data.SettingsRepository
import com.example.eye.EyeControlSnapshot
import com.example.eye.EyeControlStateBus
import com.example.media.BitmapUtils
import com.example.service.SaydNotificationManager
import com.example.service.ServiceSnapshot
import com.example.service.ServiceStateBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LibraryFilter {
    ALL,
    HIGH,
    AMBIGUOUS,
    MISSING
}

sealed interface GalleryScanState {
    data object Idle : GalleryScanState
    data object Scanning : GalleryScanState
    data class Completed(val huntId: Long) : GalleryScanState
    data class Error(val message: String) : GalleryScanState
}

class SaydViewModel(application: Application) : AndroidViewModel(application) {

    private val db = SaydDatabase.getInstance(application)
    private val huntRepository = HuntRepository(application, db.huntDao())
    private val settingsRepository = SettingsRepository(application)
    private val aiPipeline = SaydAiPipeline()

    val settings: StateFlow<SaydSettings> = settingsRepository.settings
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SaydSettings()
        )

    val allHunts: StateFlow<List<HuntEntity>> = huntRepository.allHunts
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val serviceState: StateFlow<ServiceSnapshot> = ServiceStateBus.state

    val eyeControlState: StateFlow<EyeControlSnapshot> = EyeControlStateBus.state

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedFilter = MutableStateFlow(LibraryFilter.ALL)
    val selectedFilter: StateFlow<LibraryFilter> = _selectedFilter.asStateFlow()

    private val _galleryScanState = MutableStateFlow<GalleryScanState>(GalleryScanState.Idle)
    val galleryScanState: StateFlow<GalleryScanState> = _galleryScanState.asStateFlow()

    private val _isReSearching = MutableStateFlow(false)
    val isReSearching: StateFlow<Boolean> = _isReSearching.asStateFlow()

    val filteredHunts: StateFlow<List<HuntEntity>> = combine(
        allHunts,
        _selectedFilter,
        _searchQuery
    ) { hunts, filter, query ->
        val q = query.trim().lowercase()
        hunts.filter { hunt ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.HIGH -> hunt.statusEnum == HuntStatus.HIGH_CONFIDENCE
                LibraryFilter.AMBIGUOUS -> hunt.statusEnum == HuntStatus.AMBIGUOUS
                LibraryFilter.MISSING -> hunt.statusEnum == HuntStatus.NOT_FOUND || hunt.statusEnum == HuntStatus.ERROR
            }
            val matchesQuery = q.isBlank() ||
                hunt.title.lowercase().contains(q) ||
                hunt.url.lowercase().contains(q) ||
                hunt.domain.lowercase().contains(q) ||
                hunt.ocrText.lowercase().contains(q) ||
                hunt.searchQuery.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    fun observeHunt(id: Long): Flow<HuntEntity?> = huntRepository.observeHunt(id)

    fun setSearchQuery(value: String) {
        _searchQuery.value = value
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _selectedFilter.value = filter
    }

    fun consumeGalleryScanState() {
        _galleryScanState.value = GalleryScanState.Idle
    }

    fun huntFromGalleryUri(uri: Uri) {
        if (_galleryScanState.value is GalleryScanState.Scanning) return
        _galleryScanState.value = GalleryScanState.Scanning

        viewModelScope.launch {
            val ctx = getApplication<Application>()
            var bitmap = BitmapUtils.decodeFromUri(ctx, uri, maxEdge = 1024)
            if (bitmap == null) {
                _galleryScanState.value = GalleryScanState.Error("تعذّر فتح الصورة المختارة.")
                return@launch
            }
            try {
                val saveThumb = settings.value.saveThumbnails
                val allowHeadsUp = settings.value.headsUpForHigh
                val thumbnailPath = if (saveThumb) {
                    BitmapUtils.saveThumbnail(ctx, bitmap)
                } else {
                    null
                }

                if (BitmapUtils.isLikelyBlackOrProtected(bitmap)) {
                    val entity = HuntEntity(
                        title = "صورة مظلمة أو فارغة",
                        summary = "الصورة المختارة سوداء بالكامل ولا تحتوي على نص قابل للقراءة.",
                        status = HuntStatus.ERROR.name,
                        thumbnailPath = thumbnailPath,
                        frameCount = 1
                    )
                    val id = huntRepository.insertHunt(entity)
                    SaydNotificationManager.showHuntResultNotification(ctx, entity.copy(id = id), allowHeadsUp)
                    _galleryScanState.value = GalleryScanState.Completed(id)
                    return@launch
                }

                val outcome = withContext(Dispatchers.IO) {
                    aiPipeline.huntFromFrames(listOf(bitmap))
                }
                val now = System.currentTimeMillis()
                val entity = HuntEntity(
                    title = outcome.title,
                    url = outcome.url,
                    domain = outcome.domain,
                    ocrText = outcome.ocrText,
                    searchQuery = outcome.searchQuery,
                    summary = outcome.summary,
                    status = outcome.status.name,
                    candidatesJson = CandidateCodec.encode(outcome.candidates),
                    httpStatus = outcome.httpStatus,
                    sourceType = outcome.sourceType,
                    thumbnailPath = thumbnailPath,
                    frameCount = 1,
                    errorMessage = outcome.errorMessage,
                    createdAt = now,
                    updatedAt = now
                )
                // Save to Room FIRST before posting notification
                val savedId = huntRepository.insertHunt(entity)
                SaydNotificationManager.showHuntResultNotification(ctx, entity.copy(id = savedId), allowHeadsUp)
                _galleryScanState.value = GalleryScanState.Completed(savedId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _galleryScanState.value = GalleryScanState.Error(
                    e.localizedMessage ?: "حصل خطأ أثناء فحص الصورة."
                )
            } finally {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
                bitmap = null
            }
        }
    }

    fun chooseCandidate(huntId: Long, candidate: CandidateLink) {
        viewModelScope.launch {
            huntRepository.chooseCandidate(huntId, candidate)
        }
    }

    fun renameHunt(huntId: Long, newTitle: String) {
        viewModelScope.launch {
            huntRepository.renameHunt(huntId, newTitle)
        }
    }

    fun reSearchHunt(hunt: HuntEntity) {
        if (_isReSearching.value) return
        _isReSearching.value = true
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    aiPipeline.reSearchFromText(
                        targetName = hunt.title,
                        ocrText = hunt.ocrText,
                        query = hunt.searchQuery
                    )
                }
                val updated = hunt.copy(
                    title = outcome.title,
                    url = outcome.url,
                    domain = outcome.domain,
                    searchQuery = outcome.searchQuery.ifBlank { hunt.searchQuery },
                    summary = outcome.summary,
                    status = outcome.status.name,
                    candidatesJson = CandidateCodec.encode(outcome.candidates),
                    httpStatus = outcome.httpStatus,
                    sourceType = outcome.sourceType,
                    errorMessage = outcome.errorMessage,
                    updatedAt = System.currentTimeMillis()
                )
                huntRepository.updateHunt(updated)
            } catch (e: CancellationException) {
                throw e
            } finally {
                _isReSearching.value = false
            }
        }
    }

    fun deleteHunt(id: Long) {
        viewModelScope.launch {
            huntRepository.deleteHunt(id)
        }
    }

    fun clearLibrary() {
        viewModelScope.launch {
            huntRepository.clearAll()
        }
    }

    fun setBurstCount(count: Int) {
        viewModelScope.launch { settingsRepository.setBurstCount(count) }
    }

    fun setSaveThumbnails(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSaveThumbnails(enabled) }
    }

    fun setButtonSizeDp(sizeDp: Int) {
        viewModelScope.launch { settingsRepository.setButtonSizeDp(sizeDp) }
    }

    fun setButtonOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepository.setButtonOpacity(opacity) }
    }

    fun setHeadsUpForHigh(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setHeadsUpForHigh(enabled) }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setEyeSensitivity(level: String) {
        viewModelScope.launch { settingsRepository.setEyeSensitivity(level) }
    }

    fun setEyeSwapEyes(swap: Boolean) {
        viewModelScope.launch { settingsRepository.setEyeSwapEyes(swap) }
    }

    fun setEyeYoutubeHighQuality(quality: Int) {
        viewModelScope.launch { settingsRepository.setEyeYoutubeHighQuality(quality) }
    }
}
