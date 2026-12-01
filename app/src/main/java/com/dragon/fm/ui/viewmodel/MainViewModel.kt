package com.dragon.fm.ui.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dragon.fm.DragonFmApp
import com.dragon.fm.data.api.IpLocationService
import com.dragon.fm.data.api.RadioBrowserApi
import com.dragon.fm.data.local.FavoritesRepository
import com.dragon.fm.data.local.PresetsData
import com.dragon.fm.data.local.DedicatedSourceManager
import com.dragon.fm.data.model.PlaybackStatus
import com.dragon.fm.data.model.PlayerState
import com.dragon.fm.data.model.RadioStation
import com.dragon.fm.data.model.StreamLine
import com.dragon.fm.data.model.RecognitionMode
import com.dragon.fm.data.model.RecognitionState
import com.dragon.fm.data.model.RecognizedSong
import com.dragon.fm.player.DragonRadioPlayer
import com.dragon.fm.player.MusicRecognitionManager
import com.dragon.fm.player.RecordedFile
import com.dragon.fm.player.RecorderManager
import com.dragon.fm.player.SleepTimerManager
import com.dragon.fm.ui.theme.ThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.dragon.fm.data.api.AppUpdateManager
import com.dragon.fm.data.local.ExclusionFilterManager
import com.dragon.fm.data.model.AppUpdateInfo
import com.dragon.fm.data.model.CustomScenarioMode
import com.dragon.fm.data.model.DownloadState
import com.dragon.fm.data.model.UpdateCheckResult
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as DragonFmApp
    val player: DragonRadioPlayer = app.radioPlayer
    val favoritesRepo: FavoritesRepository = app.favoritesRepository
    val recorderManager: RecorderManager = app.recorderManager
    val recognitionManager: MusicRecognitionManager = app.musicRecognitionManager
    val sleepTimer: SleepTimerManager = app.sleepTimerManager
    val localRecordingPlayer = com.dragon.fm.player.LocalRecordingPlayer(application)
    private val api = RadioBrowserApi()
    val exclusionManager = ExclusionFilterManager(application)
    private val json = Json { ignoreUnknownKeys = true }

    val playerState: StateFlow<PlayerState> = player.playerState
    val favoriteIds: StateFlow<Set<String>> = favoritesRepo.favoriteIds
    val favoriteStations: StateFlow<List<RadioStation>> = favoritesRepo.favoriteStations
    val historyList: StateFlow<List<RadioStation>> = favoritesRepo.history
    val historyStations: StateFlow<List<RadioStation>> = historyList
    val customStations: StateFlow<List<RadioStation>> = favoritesRepo.customStations
    val recordedFiles: StateFlow<List<RecordedFile>> = recorderManager.recordingsList
    val playingRecordedFile: StateFlow<RecordedFile?> = localRecordingPlayer.currentPlayingFile
    val isLocalRecordingPlaying: StateFlow<Boolean> = localRecordingPlayer.isPlaying
    val localRecordingPositionMs: StateFlow<Long> = localRecordingPlayer.currentPositionMs
    val localRecordingDurationMs: StateFlow<Long> = localRecordingPlayer.durationMs
    val localRecordingSpeed: StateFlow<Float> = localRecordingPlayer.playbackSpeed
    val recognitionState: StateFlow<RecognitionState> = recognitionManager.state
    val recognitionHistory: StateFlow<List<RecognizedSong>> = recognitionManager.history

    // Music recognition dialog visibility
    private val _showRecognitionDialog = MutableStateFlow(false)
    val showRecognitionDialog: StateFlow<Boolean> = _showRecognitionDialog.asStateFlow()

    private val _currentRecognitionMode = MutableStateFlow(RecognitionMode.RADIO_STREAM)
    val currentRecognitionMode: StateFlow<RecognitionMode> = _currentRecognitionMode.asStateFlow()

    // Exclusion filter states
    val isDomesticOnly: StateFlow<Boolean> = exclusionManager.isDomesticOnly
    val blockedStations: StateFlow<Map<String, String>> = exclusionManager.blockedStations
    val blockedTags: StateFlow<Set<String>> = exclusionManager.blockedTags

    val isRecording: StateFlow<Boolean> = recorderManager.isRecording
    val recordingDurationSec: StateFlow<Int> = recorderManager.recordingDurationSec
    val sleepTimerSeconds: StateFlow<Int?> = sleepTimer.remainingSeconds
    val selectedSleepMinutes: StateFlow<Int?> = sleepTimer.selectedMinutes

    private val _playlist = MutableStateFlow<List<RadioStation>>(PresetsData.defaultStations)
    val playlist: StateFlow<List<RadioStation>> = _playlist.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    // Scenarios (汽水音乐场景与分类标签)
    private val _selectedScenario = MutableStateFlow("精选推荐")
    val selectedScenario: StateFlow<String> = _selectedScenario.asStateFlow()

    // Custom Scenario Modes
    private val _customScenarios = MutableStateFlow<List<CustomScenarioMode>>(emptyList())
    val customScenarios: StateFlow<List<CustomScenarioMode>> = _customScenarios.asStateFlow()

    // Deleted Default Scenario Keys (allows user to remove default modes and restore them)
    private val _deletedDefaultScenarios = MutableStateFlow<Set<String>>(emptySet())
    val deletedDefaultScenarios: StateFlow<Set<String>> = _deletedDefaultScenarios.asStateFlow()

    // Infinite Random Roaming deduplication queue
    private val recentRoamingIds = java.util.ArrayDeque<String>(200)

    private val _detectedLocation = MutableStateFlow("本地电台")
    val detectedLocation: StateFlow<String> = _detectedLocation.asStateFlow()

    private val _detectedProvince = MutableStateFlow<String?>("河南")
    val detectedProvince: StateFlow<String?> = _detectedProvince.asStateFlow()

    private val _detectedCity = MutableStateFlow<String?>("郑州")
    val detectedCity: StateFlow<String?> = _detectedCity.asStateFlow()

    // Pure Sleep Mode state (纯净睡眠模式)
    private val _isSleepModeActive = MutableStateFlow(false)
    val isSleepModeActive: StateFlow<Boolean> = _isSleepModeActive.asStateFlow()

    // Explore & Search State
    private val _exploreStations = MutableStateFlow<List<RadioStation>>(emptyList())
    val exploreStations: StateFlow<List<RadioStation>> = _exploreStations.asStateFlow()

    private val _radarSearchQuery = MutableStateFlow("")
    val radarSearchQuery: StateFlow<String> = _radarSearchQuery.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    // High-speed in-memory cache for explore tabs & provinces (tag/province -> list)
    private val exploreStationCache = java.util.concurrent.ConcurrentHashMap<String, List<RadioStation>>()

    private val _currentExploreTag = MutableStateFlow("全国精选")
    val currentExploreTag: StateFlow<String> = _currentExploreTag.asStateFlow()

    private val _currentExploreGroupIndex = MutableStateFlow(0)
    val currentExploreGroupIndex: StateFlow<Int> = _currentExploreGroupIndex.asStateFlow()

    fun setExploreTag(tag: String) {
        _currentExploreTag.value = tag
    }

    fun setExploreGroupIndex(index: Int) {
        _currentExploreGroupIndex.value = index
    }

    fun clearExploreCache() {
        exploreStationCache.clear()
    }

    // Speed test state & low latency sorting
    val latencies: StateFlow<Map<String, Long>> = com.dragon.fm.player.StationSpeedTester.latencies
    val isSpeedTesting: StateFlow<Boolean> = com.dragon.fm.player.StationSpeedTester.isTesting

    private val _isSortByLatency = MutableStateFlow(false)
    val isSortByLatency: StateFlow<Boolean> = _isSortByLatency.asStateFlow()

    // Multi-style Theme Engine (钛空雅素/黑曜极光/胡桃琥珀/静谧苍翠/未来霓虹/落日余晖)
    private val prefs = application.getSharedPreferences("dragon_fm_prefs", Context.MODE_PRIVATE)
    private val _currentTheme = MutableStateFlow(
        ThemePreset.fromId(prefs.getString("saved_theme_id", ThemePreset.LUNAR_LIGHT.id) ?: ThemePreset.LUNAR_LIGHT.id)
    )
    val currentTheme: StateFlow<ThemePreset> = _currentTheme.asStateFlow()

    fun setTheme(theme: ThemePreset) {
        _currentTheme.value = theme
        prefs.edit().putString("saved_theme_id", theme.id).apply()
    }

    // Stream Source & Line Preference (智能极速模式 / 纯净官方专线 / 全球公网广播)
    private val _streamSourceMode = MutableStateFlow(
        com.dragon.fm.data.model.StreamSourceMode.values().find {
            it.code == prefs.getString("pref_stream_source_mode", com.dragon.fm.data.model.StreamSourceMode.HYBRID.code)
        } ?: com.dragon.fm.data.model.StreamSourceMode.HYBRID
    )
    val streamSourceMode: StateFlow<com.dragon.fm.data.model.StreamSourceMode> = _streamSourceMode.asStateFlow()

    fun setStreamSourceMode(mode: com.dragon.fm.data.model.StreamSourceMode) {
        _streamSourceMode.value = mode
        prefs.edit().putString("pref_stream_source_mode", mode.code).apply()
        DedicatedSourceManager.currentSourceMode = mode
        api.clearCache()
        DedicatedSourceManager.clearCache()
        exploreStationCache.clear()
        loadExploreInitial(forceRefresh = true)
        selectScenario(selectedScenario.value)
    }

    // User Region Customization (支持手动指定省份与二级市)
    private val _userSelectedProvince = MutableStateFlow<String?>(prefs.getString("saved_user_province", null))
    val userSelectedProvince: StateFlow<String?> = _userSelectedProvince.asStateFlow()

    private val _userSelectedCity = MutableStateFlow<String?>(prefs.getString("saved_user_city", null))
    val userSelectedCity: StateFlow<String?> = _userSelectedCity.asStateFlow()

    private val _isCustomRegionEnabled = MutableStateFlow(prefs.getBoolean("saved_user_custom_region", false))
    val isCustomRegionEnabled: StateFlow<Boolean> = _isCustomRegionEnabled.asStateFlow()

    fun setUserRegion(province: String, city: String) {
        _userSelectedProvince.value = province
        _userSelectedCity.value = city
        _isCustomRegionEnabled.value = true
        prefs.edit()
            .putString("saved_user_province", province)
            .putString("saved_user_city", city)
            .putBoolean("saved_user_custom_region", true)
            .apply()

        val display = if (city.isBlank() || city == "全城通用" || city == "全省通用" || city == "全区通用") province else "$province · $city"
        _detectedLocation.value = "本地 ($display)"

        if (_selectedScenario.value.contains("本地")) {
            loadLocalScenarioStations(province, city)
        }
    }

    fun resetToAutoLocation() {
        _userSelectedProvince.value = null
        _userSelectedCity.value = null
        _isCustomRegionEnabled.value = false
        prefs.edit()
            .remove("saved_user_province")
            .remove("saved_user_city")
            .putBoolean("saved_user_custom_region", false)
            .apply()
        detectLocalLocation()
    }

    // Fast Buffer Setting (0.25s 极速缓冲模式)
    private val _isFastBuffer = MutableStateFlow(prefs.getBoolean("pref_fast_buffer", true))
    val isFastBuffer: StateFlow<Boolean> = _isFastBuffer.asStateFlow()

    fun setFastBuffer(enabled: Boolean) {
        _isFastBuffer.value = enabled
        prefs.edit().putBoolean("pref_fast_buffer", enabled).apply()
    }

    // Auto-play on launch setting (启动时自动播放)
    private val _isAutoPlayOnLaunch = MutableStateFlow(prefs.getBoolean("pref_auto_play_on_launch", true))
    val isAutoPlayOnLaunch: StateFlow<Boolean> = _isAutoPlayOnLaunch.asStateFlow()

    fun setAutoPlayOnLaunch(enabled: Boolean) {
        _isAutoPlayOnLaunch.value = enabled
        prefs.edit().putBoolean("pref_auto_play_on_launch", enabled).apply()
    }

    // Font Scale setting (界面字体大小调节: 0.88f 紧凑, 1.0f 标准, 1.12f 舒适, 1.25f 特大)
    private val _fontScale = MutableStateFlow(prefs.getFloat("pref_font_scale", 1.0f))
    val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    fun setFontScale(scale: Float) {
        val clamped = scale.coerceIn(0.85f, 1.30f)
        _fontScale.value = clamped
        prefs.edit().putFloat("pref_font_scale", clamped).apply()
    }

    // Playback Memory Setting (记忆最后收听电台、模式与播放列表)
    private val _isPlaybackMemoryEnabled = MutableStateFlow(prefs.getBoolean("pref_playback_memory", true))
    val isPlaybackMemoryEnabled: StateFlow<Boolean> = _isPlaybackMemoryEnabled.asStateFlow()

    fun setPlaybackMemoryEnabled(enabled: Boolean) {
        _isPlaybackMemoryEnabled.value = enabled
        prefs.edit().putBoolean("pref_playback_memory", enabled).apply()
        if (!enabled) {
            prefs.edit()
                .remove("saved_last_station")
                .remove("saved_last_scenario")
                .remove("saved_last_playlist")
                .remove("saved_last_index")
                .apply()
        } else {
            val curList = _playlist.value
            val idx = _currentIndex.value
            if (idx in curList.indices) {
                savePlaybackMemory(curList[idx], _selectedScenario.value, curList, idx)
            }
        }
    }

    private fun savePlaybackMemory(
        station: RadioStation,
        scenario: String,
        playlist: List<RadioStation>,
        index: Int
    ) {
        if (!_isPlaybackMemoryEnabled.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val stationJson = json.encodeToString(station)
                val trimmedPlaylist = playlist.take(120)
                val playlistJson = json.encodeToString(trimmedPlaylist)
                prefs.edit()
                    .putString("saved_last_station", stationJson)
                    .putString("saved_last_scenario", scenario)
                    .putString("saved_last_playlist", playlistJson)
                    .putInt("saved_last_index", index)
                    .apply()
            } catch (_: Exception) {}
        }
    }

    private fun updateSavedPlaylistIfMemoryEnabled() {
        if (!_isPlaybackMemoryEnabled.value) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val curList = _playlist.value
                val curIndex = _currentIndex.value
                val curStation = curList.getOrNull(curIndex) ?: return@launch
                val stationJson = json.encodeToString(curStation)
                val trimmedPlaylist = curList.take(120)
                val playlistJson = json.encodeToString(trimmedPlaylist)
                prefs.edit()
                    .putString("saved_last_station", stationJson)
                    .putString("saved_last_scenario", _selectedScenario.value)
                    .putString("saved_last_playlist", playlistJson)
                    .putInt("saved_last_index", curIndex)
                    .apply()
            } catch (_: Exception) {}
        }
    }

    // Image Cache Size Calculation & Clearing
    private val _imageCacheSizeBytes = MutableStateFlow(0L)
    val imageCacheSizeBytes: StateFlow<Long> = _imageCacheSizeBytes.asStateFlow()

    fun refreshCacheSize() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val dir = java.io.File(getApplication<Application>().cacheDir, "image_cache")
            val size = if (dir.exists()) {
                dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
            } else 0L
            _imageCacheSizeBytes.value = size
        }
    }

    fun clearImageCache(): Long {
        val dir = java.io.File(getApplication<Application>().cacheDir, "image_cache")
        val size = if (dir.exists()) {
            dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
        } else 0L
        if (dir.exists()) {
            dir.deleteRecursively()
            dir.mkdirs()
        }
        _imageCacheSizeBytes.value = 0L
        return size
    }

    init {
        // Initialize stream source mode
        DedicatedSourceManager.currentSourceMode = _streamSourceMode.value

        // Disable auto-skip on radio error to prevent unexpected channel jumping
        DragonRadioPlayer.onAutoSkipListener = null
        com.dragon.fm.player.DragonMediaSessionService.onSkipPreviousListener = {
            viewModelScope.launch {
                previousStation()
            }
        }
        com.dragon.fm.player.DragonMediaSessionService.onSkipNextListener = {
            viewModelScope.launch {
                nextStation()
            }
        }

        loadCustomScenarios()
        loadScenarioStationOverrides()
        loadScenarioOrder()
        loadDeletedDefaultScenarios()

        viewModelScope.launch {
            val memoryEnabled = prefs.getBoolean("pref_playback_memory", true)
            var restored = false

            if (memoryEnabled) {
                val savedStationJson = prefs.getString("saved_last_station", null)
                val savedScenario = prefs.getString("saved_last_scenario", null)
                val savedPlaylistJson = prefs.getString("saved_last_playlist", null)
                val savedIndex = prefs.getInt("saved_last_index", 0)

                if (!savedStationJson.isNullOrBlank()) {
                    try {
                        val lastStation = json.decodeFromString<RadioStation>(savedStationJson)
                        val lastPlaylist = if (!savedPlaylistJson.isNullOrBlank()) {
                            json.decodeFromString<List<RadioStation>>(savedPlaylistJson)
                        } else emptyList()

                        val filteredPlaylist = exclusionManager.filterStations(lastPlaylist).toMutableList()

                        // Determine target index
                        var targetIndex = -1
                        if (savedIndex in filteredPlaylist.indices && filteredPlaylist[savedIndex].id == lastStation.id) {
                            targetIndex = savedIndex
                        } else {
                            targetIndex = filteredPlaylist.indexOfFirst { it.id == lastStation.id }
                        }

                        // If not found in filtered list but not blocked, insert back at saved position
                        if (targetIndex == -1 && !exclusionManager.isStationBlocked(lastStation)) {
                            val insertPos = savedIndex.coerceIn(0, filteredPlaylist.size)
                            filteredPlaylist.add(insertPos, lastStation)
                            targetIndex = insertPos
                        }

                        if (filteredPlaylist.isNotEmpty() && targetIndex in filteredPlaylist.indices) {
                            val scenarioName = savedScenario ?: "精选推荐"
                            _selectedScenario.value = scenarioName
                            _playlist.value = filteredPlaylist
                            if (_isAutoPlayOnLaunch.value) {
                                playStationAtIndex(targetIndex)
                            } else {
                                prepareStationAtIndex(targetIndex)
                            }
                            restored = true

                            // If restored to default featured scenario, complement online China stations in background
                            if (scenarioName.contains("精选") || scenarioName.contains("推荐")) {
                                expandPlaylistWithChinaStations()
                            }
                        }
                    } catch (_: Exception) {
                        restored = false
                    }
                }
            }

            if (!restored) {
                _playlist.value = exclusionManager.filterStations(PresetsData.defaultStations)
                if (_playlist.value.isNotEmpty()) {
                    if (_isAutoPlayOnLaunch.value) {
                        playStationAtIndex(0)
                    } else {
                        prepareStationAtIndex(0)
                    }
                }
                expandPlaylistWithChinaStations()
            }
        }

        // Set initial location from custom region or auto IP
        if (_isCustomRegionEnabled.value && !_userSelectedProvince.value.isNullOrBlank()) {
            val p = _userSelectedProvince.value ?: ""
            val c = _userSelectedCity.value ?: ""
            val display = if (c.isBlank() || c == "全城通用" || c == "全省通用" || c == "全区通用") p else c
            _detectedLocation.value = "本地 ($display)"
        } else {
            detectLocalLocation()
        }
        refreshCacheSize()

        // 个人自用版：自动更新已彻底关闭，不再于启动后联网检查新版本

        // Listen to music recognition results to sync Now Playing track & trigger floating banner / failure toasts
        viewModelScope.launch {
            recognitionState.collect { state ->
                when (state) {
                    is RecognitionState.Success -> {
                        applyRecognizedSongToNowPlaying(state.song)
                        _floatingRecognizedSong.value = state.song
                    }
                    is RecognitionState.NoMatch -> {
                        val tip = state.message.ifBlank { "当前广播未识别到歌曲（可能正处于主持人口播、新闻或广告）" }
                        showToast(tip)
                        delay(2500)
                        if (recognitionState.value is RecognitionState.NoMatch) {
                            recognitionManager.resetState()
                        }
                    }
                    is RecognitionState.Error -> {
                        val tip = if (state.message.contains("采样数据不足") || state.message.contains("有效音频长度")) {
                            "电台流采样数据不足，请确保电台播放流畅后重试"
                        } else {
                            "识曲未完成: ${state.message}"
                        }
                        showToast(tip)
                        delay(2500)
                        if (recognitionState.value is RecognitionState.Error) {
                            recognitionManager.resetState()
                        }
                    }
                    else -> {}
                }
            }
        }

        // Prewarm high-speed explore cache and instant stations on startup
        prewarmExploreCache()
    }

    // Gitee In-App Update Engine
    val updateManager = AppUpdateManager(application)

    private val _updateCheckResult = MutableStateFlow<UpdateCheckResult>(UpdateCheckResult.Idle)
    val updateCheckResult: StateFlow<UpdateCheckResult> = _updateCheckResult.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _showUpdateDialog = MutableStateFlow(false)
    val showUpdateDialog: StateFlow<Boolean> = _showUpdateDialog.asStateFlow()

    val currentVersionName: String get() = updateManager.getCurrentVersionName()
    val currentVersionCode: Int get() = updateManager.getCurrentVersionCode()

    fun checkForUpdates(isManual: Boolean = false) {
        // 个人自用版：在线更新通道已关闭，不发起任何网络请求，也不弹更新对话框
        _updateCheckResult.value = UpdateCheckResult.Error("个人自用版已关闭在线更新", isManual)
        _showUpdateDialog.value = false
    }

    fun startDownloadUpdate(info: AppUpdateInfo) {
        viewModelScope.launch {
            _downloadState.value = DownloadState.Downloading(0f, 0L, 0L)
            val result = updateManager.downloadApk(info) { progress, cur, total ->
                _downloadState.value = DownloadState.Downloading(progress, cur, total)
            }
            result.fold(
                onSuccess = { file ->
                    _downloadState.value = DownloadState.Completed(file)
                    updateManager.installApk(file)
                },
                onFailure = { err ->
                    _downloadState.value = DownloadState.Error(err.message ?: "下载失败")
                }
            )
        }
    }

    fun installApk(file: java.io.File) {
        updateManager.installApk(file)
    }

    fun dismissUpdateDialog() {
        _showUpdateDialog.value = false
    }

    // Scenario Station Overrides & Customization (场景内电台收藏、删除与排序)
    private val _scenarioStationOverrides = MutableStateFlow<Map<String, List<RadioStation>>>(emptyMap())
    val scenarioStationOverrides: StateFlow<Map<String, List<RadioStation>>> = _scenarioStationOverrides.asStateFlow()

    // Overall Scenario Order (支持全场景展示排序调整)
    private val _scenarioOrder = MutableStateFlow<List<String>>(emptyList())
    val scenarioOrder: StateFlow<List<String>> = _scenarioOrder.asStateFlow()

    private fun loadScenarioStationOverrides() {
        val raw = prefs.getString("saved_scenario_stations", null) ?: return
        try {
            _scenarioStationOverrides.value = json.decodeFromString(raw)
        } catch (_: Exception) {}
    }

    private fun saveScenarioStationOverridesToPrefs() {
        try {
            val encoded = json.encodeToString(_scenarioStationOverrides.value)
            prefs.edit().putString("saved_scenario_stations", encoded).apply()
        } catch (_: Exception) {}
    }

    private fun loadScenarioOrder() {
        val raw = prefs.getString("saved_scenario_order", null) ?: return
        try {
            _scenarioOrder.value = json.decodeFromString(raw)
        } catch (_: Exception) {}
    }

    fun reorderAllScenarios(orderedKeys: List<String>) {
        _scenarioOrder.value = orderedKeys
        try {
            prefs.edit().putString("saved_scenario_order", json.encodeToString(orderedKeys)).apply()
        } catch (_: Exception) {}
    }

    private fun loadCustomScenarios() {
        val raw = prefs.getString("saved_custom_scenarios", null) ?: return
        try {
            val decoded: List<CustomScenarioMode> = json.decodeFromString(raw)
            val filtered = decoded.filterNot {
                it.id.contains("canton", ignoreCase = true) ||
                it.title.contains("canton", ignoreCase = true) ||
                it.title.contains("粤语", ignoreCase = true)
            }
            _customScenarios.value = filtered
            if (filtered.size != decoded.size) {
                saveCustomScenariosToPrefs()
            }
        } catch (_: Exception) {}
    }

    private fun saveCustomScenariosToPrefs() {
        try {
            prefs.edit().putString("saved_custom_scenarios", json.encodeToString(_customScenarios.value)).apply()
        } catch (_: Exception) {}
    }

    fun saveCustomScenario(
        title: String,
        iconEmoji: String,
        query: String = "",
        replaceId: String? = null,
        initialStation: RadioStation? = null
    ): String {
        val current = _customScenarios.value.toMutableList()
        val id = replaceId ?: "mode_${System.currentTimeMillis()}"
        val existingIndex = current.indexOfFirst { it.id == id }
        val stations = if (existingIndex >= 0) {
            val list = current[existingIndex].stations.toMutableList()
            if (initialStation != null && list.none { it.id == initialStation.id }) {
                list.add(0, initialStation)
            }
            list
        } else {
            if (initialStation != null) listOf(initialStation) else emptyList()
        }

        val newMode = CustomScenarioMode(
            id = id,
            title = title,
            iconEmoji = iconEmoji,
            query = query,
            stations = stations
        )

        if (existingIndex >= 0) {
            current[existingIndex] = newMode
        } else {
            current.add(0, newMode)
        }
        _customScenarios.value = current
        saveCustomScenariosToPrefs()
        return id
    }

    fun createCustomScenario(
        title: String,
        iconKey: String,
        initialStations: List<RadioStation> = emptyList()
    ): String {
        val id = saveCustomScenario(
            title = title,
            iconEmoji = iconKey,
            initialStation = initialStations.firstOrNull()
        )
        if (initialStations.size > 1) {
            val current = _customScenarios.value.toMutableList()
            val idx = current.indexOfFirst { it.id == id }
            if (idx >= 0) {
                current[idx] = current[idx].copy(stations = initialStations)
                _customScenarios.value = current
                saveCustomScenariosToPrefs()
            }
        }
        return id
    }

    fun updateCustomScenario(id: String, newTitle: String, newIconKey: String) {
        val current = _customScenarios.value.toMutableList()
        val index = current.indexOfFirst { it.id == id }
        if (index >= 0) {
            val item = current[index]
            current[index] = item.copy(title = newTitle, iconEmoji = newIconKey)
            _customScenarios.value = current
            saveCustomScenariosToPrefs()
        }
    }

    fun reorderCustomScenarios(newList: List<CustomScenarioMode>) {
        _customScenarios.value = newList
        saveCustomScenariosToPrefs()
    }

    fun deleteCustomScenario(id: String) {
        val current = _customScenarios.value.toMutableList()
        current.removeAll { it.id == id }
        _customScenarios.value = current
        saveCustomScenariosToPrefs()
    }

    private fun loadDeletedDefaultScenarios() {
        val set = prefs.getStringSet("deleted_default_scenarios", emptySet()) ?: emptySet()
        _deletedDefaultScenarios.value = set
    }

    fun deleteDefaultScenario(key: String) {
        val current = _deletedDefaultScenarios.value.toMutableSet()
        current.add(key)
        _deletedDefaultScenarios.value = current
        prefs.edit().putStringSet("deleted_default_scenarios", current).apply()
    }

    fun restoreDefaultScenarios() {
        _deletedDefaultScenarios.value = emptySet()
        prefs.edit().remove("deleted_default_scenarios").apply()
    }

    fun getBaseStationsForScenario(cleanName: String): List<RadioStation> {
        return when {
            cleanName.contains("交通") || cleanName.contains("路况") -> PresetsData.trafficStations
            cleanName.contains("通勤") -> PresetsData.commuteStations
            cleanName.contains("助眠") -> PresetsData.sleepStations
            cleanName.contains("专注") -> PresetsData.focusStations
            cleanName.contains("新闻") -> PresetsData.newsStations
            cleanName.contains("摇滚") -> PresetsData.rockStations
            cleanName.contains("经典") -> PresetsData.classicStations
            cleanName.contains("本地") -> {
                val prov = if (_isCustomRegionEnabled.value) _userSelectedProvince.value else _detectedProvince.value
                val city = if (_isCustomRegionEnabled.value) _userSelectedCity.value else _detectedCity.value
                val list = mutableListOf<RadioStation>()
                if (!city.isNullOrBlank()) list.addAll(PresetsData.findStationsByCity(city))
                if (!prov.isNullOrBlank()) {
                    val cityIds = list.map { it.id }.toSet()
                    list.addAll(PresetsData.findStationsByProvince(prov).filter { it.id !in cityIds })
                }
                if (list.isEmpty()) list.addAll(PresetsData.nationalStations)
                list
            }
            else -> PresetsData.featuredStations
        }
    }

    fun getScenariosContainingStation(stationId: String): Set<String> {
        val set = mutableSetOf<String>()
        // 1. Custom scenarios
        _customScenarios.value.forEach { mode ->
            if (mode.stations.any { it.id == stationId }) {
                set.add(mode.title)
            }
        }
        // 2. Builtin scenario overrides
        _scenarioStationOverrides.value.forEach { (name, list) ->
            if (list.any { it.id == stationId }) {
                set.add(name)
            }
        }
        // 3. Favorites mode
        if (favoritesRepo.isFavorite(stationId)) {
            set.add("我的收藏")
        }
        return set
    }

    fun toggleStationInScenario(scenarioName: String, station: RadioStation): Boolean {
        val cleanName = scenarioName.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
        val isAlreadyIn = getScenariosContainingStation(station.id).contains(cleanName)
        if (isAlreadyIn) {
            removeStationFromScenario(cleanName, station.id)
            return false
        } else {
            addStationToScenario(cleanName, station)
            return true
        }
    }

    fun addStationToScenario(scenarioName: String, station: RadioStation) {
        val cleanName = scenarioName.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
        if (cleanName == "我的收藏" || cleanName.contains("收藏")) {
            if (!favoritesRepo.isFavorite(station.id)) {
                favoritesRepo.toggleFavorite(station)
            }
            if (_selectedScenario.value.contains("收藏")) {
                _playlist.value = favoritesRepo.favoriteStations.value
            }
            return
        }

        val customIndex = _customScenarios.value.indexOfFirst {
            val title = it.title.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
            title == cleanName || it.id == scenarioName
        }

        if (customIndex >= 0) {
            val list = _customScenarios.value.toMutableList()
            val mode = list[customIndex]
            val newStations = mode.stations.toMutableList()
            newStations.removeAll { it.id == station.id }
            newStations.add(0, station)
            list[customIndex] = mode.copy(stations = newStations)
            _customScenarios.value = list
            saveCustomScenariosToPrefs()

            if (_selectedScenario.value == mode.title || _selectedScenario.value == cleanName) {
                _playlist.value = newStations
                updateSavedPlaylistIfMemoryEnabled()
            }
        } else {
            val currentOverrides = _scenarioStationOverrides.value.toMutableMap()
            val existingList = (currentOverrides[cleanName] ?: getBaseStationsForScenario(cleanName)).toMutableList()
            existingList.removeAll { it.id == station.id }
            existingList.add(0, station)
            currentOverrides[cleanName] = existingList
            _scenarioStationOverrides.value = currentOverrides
            saveScenarioStationOverridesToPrefs()

            if (_selectedScenario.value == cleanName) {
                _playlist.value = existingList
                updateSavedPlaylistIfMemoryEnabled()
            }
        }

        // Also sync into favorites so heart lights up
        if (!favoritesRepo.isFavorite(station.id)) {
            favoritesRepo.toggleFavorite(station)
        }
    }

    fun removeStationFromScenario(scenarioName: String, stationId: String) {
        val cleanName = scenarioName.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
        if (cleanName == "我的收藏" || cleanName.contains("收藏")) {
            favoritesRepo.removeFavorite(stationId)
            if (_selectedScenario.value.contains("收藏")) {
                _playlist.value = favoritesRepo.favoriteStations.value
                val curIdx = _currentIndex.value.coerceIn(0, (_playlist.value.size - 1).coerceAtLeast(0))
                if (_playlist.value.isNotEmpty()) {
                    _currentIndex.value = curIdx
                }
            }
            return
        }

        val customIndex = _customScenarios.value.indexOfFirst {
            val title = it.title.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
            title == cleanName || it.id == scenarioName
        }

        if (customIndex >= 0) {
            val list = _customScenarios.value.toMutableList()
            val mode = list[customIndex]
            val newStations = mode.stations.filter { it.id != stationId }
            list[customIndex] = mode.copy(stations = newStations)
            _customScenarios.value = list
            saveCustomScenariosToPrefs()

            if (_selectedScenario.value == mode.title || _selectedScenario.value == cleanName) {
                val updated = _playlist.value.filter { it.id != stationId }
                _playlist.value = updated
                val curIdx = _currentIndex.value.coerceIn(0, (updated.size - 1).coerceAtLeast(0))
                if (updated.isNotEmpty()) {
                    _currentIndex.value = curIdx
                }
                updateSavedPlaylistIfMemoryEnabled()
            }
        } else {
            val currentOverrides = _scenarioStationOverrides.value.toMutableMap()
            val existingList = (currentOverrides[cleanName] ?: getBaseStationsForScenario(cleanName)).filter { it.id != stationId }
            currentOverrides[cleanName] = existingList
            _scenarioStationOverrides.value = currentOverrides
            saveScenarioStationOverridesToPrefs()

            if (_selectedScenario.value == cleanName) {
                val updated = _playlist.value.filter { it.id != stationId }
                _playlist.value = updated
                val curIdx = _currentIndex.value.coerceIn(0, (updated.size - 1).coerceAtLeast(0))
                if (updated.isNotEmpty()) {
                    _currentIndex.value = curIdx
                }
                updateSavedPlaylistIfMemoryEnabled()
            }
        }
    }

    fun moveStationInScenario(scenarioName: String, fromIndex: Int, toIndex: Int) {
        val cleanName = scenarioName.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
        val currentList = _playlist.value.toMutableList()
        if (fromIndex in currentList.indices && toIndex in currentList.indices && fromIndex != toIndex) {
            val item = currentList.removeAt(fromIndex)
            currentList.add(toIndex, item)
            _playlist.value = currentList

            val cur = _currentIndex.value
            _currentIndex.value = when {
                cur == fromIndex -> toIndex
                fromIndex < toIndex && cur in (fromIndex + 1)..toIndex -> cur - 1
                fromIndex > toIndex && cur in toIndex until fromIndex -> cur + 1
                else -> cur
            }

            val customIndex = _customScenarios.value.indexOfFirst {
                it.title.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim() == cleanName
            }
            if (customIndex >= 0) {
                val list = _customScenarios.value.toMutableList()
                list[customIndex] = list[customIndex].copy(stations = currentList)
                _customScenarios.value = list
                saveCustomScenariosToPrefs()
            } else {
                val currentOverrides = _scenarioStationOverrides.value.toMutableMap()
                currentOverrides[cleanName] = currentList
                _scenarioStationOverrides.value = currentOverrides
                saveScenarioStationOverridesToPrefs()
            }
            updateSavedPlaylistIfMemoryEnabled()
        }
    }

    fun setDomesticOnly(enabled: Boolean) {
        exclusionManager.setDomesticOnly(enabled)
        val filtered = exclusionManager.filterStations(_playlist.value)
        _playlist.value = filtered.ifEmpty { exclusionManager.filterStations(PresetsData.defaultStations) }
    }

    fun blockStation(station: RadioStation) {
        exclusionManager.blockStation(station)
        val filtered = exclusionManager.filterStations(_playlist.value)
        _playlist.value = filtered.ifEmpty { exclusionManager.filterStations(PresetsData.defaultStations) }
    }

    fun blockStationByName(name: String) {
        exclusionManager.blockStationByName(name)
        val filtered = exclusionManager.filterStations(_playlist.value)
        _playlist.value = filtered.ifEmpty { exclusionManager.filterStations(PresetsData.defaultStations) }
    }

    fun unblockStation(stationId: String) {
        exclusionManager.unblockStation(stationId)
    }

    fun clearAllBlockedStations() {
        exclusionManager.clearAllBlockedStations()
    }

    fun blockTag(tag: String) {
        exclusionManager.blockTag(tag)
        val filtered = exclusionManager.filterStations(_playlist.value)
        _playlist.value = filtered.ifEmpty { exclusionManager.filterStations(PresetsData.defaultStations) }
    }

    fun unblockTag(tag: String) {
        exclusionManager.unblockTag(tag)
    }

    fun removeFavorite(stationId: String) {
        favoritesRepo.removeFavorite(stationId)
    }

    fun pinFavorite(stationId: String) {
        favoritesRepo.pinFavorite(stationId)
    }

    fun removeFromHistory(stationId: String) {
        favoritesRepo.removeFromHistory(stationId)
    }

    fun clearHistory() {
        favoritesRepo.clearHistory()
    }

    private fun expandPlaylistWithChinaStations() {
        viewModelScope.launch {
            api.getChinaStations(limit = 80).onSuccess { chinaList ->
                val filteredChina = exclusionManager.filterStations(chinaList)
                if (filteredChina.isNotEmpty()) {
                    val existingIds = _playlist.value.map { it.id }.toSet()
                    val existingNames = _playlist.value.map { it.name.trim() }.toSet()
                    val newStations = filteredChina.filter { it.id !in existingIds && it.name.trim() !in existingNames }
                    if (newStations.isNotEmpty()) {
                        _playlist.value = _playlist.value + newStations
                        updateSavedPlaylistIfMemoryEnabled()
                    }
                }
            }
        }
    }

    private fun detectLocalLocation() {
        viewModelScope.launch {
            val loc = IpLocationService.detectLocation()
            if (loc != null) {
                _detectedProvince.value = loc.province
                _detectedCity.value = loc.city
                val label = if (loc.city.isNotBlank() && loc.city != loc.province) {
                    "${loc.province} · ${loc.city}"
                } else {
                    loc.province
                }
                _detectedLocation.value = "本地 ($label)"

                // If user is currently listening to local scenario and not on custom region, reload local stations!
                if (_selectedScenario.value.contains("本地") && !_isCustomRegionEnabled.value) {
                    loadLocalScenarioStations(loc.province, loc.city)
                }
            } else {
                _detectedLocation.value = "本地电台"
            }
        }
    }

    fun loadLocalScenarioStations(targetProvince: String?, targetCity: String?) {
        val prov = targetProvince?.trim()
            ?.removeSuffix("省")?.removeSuffix("市")?.removeSuffix("自治区")?.removeSuffix("特别行政区")
        val ct = targetCity?.trim()
            ?.removeSuffix("市")?.removeSuffix("区")?.removeSuffix("县")?.removeSuffix("地区")
            ?.takeIf { it != "全城通用" && it != "全省通用" && it != "全区通用" }

        val resultStations = mutableListOf<RadioStation>()

        if (!ct.isNullOrBlank()) {
            // Level 1: City level (范围由小到大: 最优先展示本地地级市相关广播，如郑州新闻、郑州音乐)
            val cityStations = PresetsData.findStationsByCity(ct)
            resultStations.addAll(cityStations)
        }

        if (!prov.isNullOrBlank()) {
            // Level 2: Province level (其次展示省份广播，如河南广播，严格排除国内其他省市广播)
            val existingIds = resultStations.map { it.id }.toSet()
            val provinceStations = PresetsData.findStationsByProvince(prov).filter { it.id !in existingIds }
            resultStations.addAll(provinceStations)
        }

        // Level 3: Fallback if neither city nor province broadcasts exist
        if (resultStations.isEmpty()) {
            // 如没有郑州且没有河南广播，或没有选择地区，就从国家广播展示 (CNR, CCTV)
            resultStations.addAll(PresetsData.nationalStations)
        }

        val filtered = exclusionManager.filterStations(resultStations)
        _playlist.value = filtered
        if (filtered.isNotEmpty()) {
            playStationAtIndex(0)
            updateSavedPlaylistIfMemoryEnabled()
        }

        // High-availability dedicated stream integration: fetch province dedicated channels and merge redundant lines
        viewModelScope.launch {
            val dedicatedList = if (!prov.isNullOrBlank()) {
                DedicatedSourceManager.getStationsByProvince(prov)
            } else {
                DedicatedSourceManager.getNationalStations()
            }
            if (dedicatedList.isNotEmpty()) {
                val merged = DedicatedSourceManager.mergeWithDedicatedStations(_playlist.value, dedicatedList)
                _playlist.value = exclusionManager.filterStations(merged)
                updateSavedPlaylistIfMemoryEnabled()
            }

            if (!prov.isNullOrBlank()) {
                api.getChinaStationsByProvince(prov, limit = 40).onSuccess { list ->
                    val cleanOnline = exclusionManager.filterStations(list).filter { st ->
                        val text = "${st.name} ${st.tags} ${st.state ?: ""}".lowercase()
                        text.contains(prov.lowercase()) || (!ct.isNullOrBlank() && text.contains(ct.lowercase()))
                    }
                    if (cleanOnline.isNotEmpty()) {
                        val currentList = _playlist.value
                        val currentIds = currentList.map { it.id }.toSet()
                        val toAdd = cleanOnline.filter { it.id !in currentIds }
                        if (toAdd.isNotEmpty()) {
                            val combined = currentList + toAdd
                            val finalMerged = if (dedicatedList.isNotEmpty()) {
                                DedicatedSourceManager.mergeWithDedicatedStations(combined, dedicatedList)
                            } else combined
                            _playlist.value = exclusionManager.filterStations(finalMerged)
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
        }
    }

    fun startRandomRoaming() {
        viewModelScope.launch {
            _selectedScenario.value = "随机漫游"
            _isSearching.value = true

            // Local preset pool shuffled without recently played
            val localPool = PresetsData.allStations.filter { it.id !in recentRoamingIds }.shuffled()
            val initialBatch = (if (localPool.isNotEmpty()) localPool.take(20) else PresetsData.defaultStations).toMutableList()

            _playlist.value = exclusionManager.filterStations(initialBatch)
            if (_playlist.value.isNotEmpty()) {
                playStationAtIndex(0)
            }
            _isSearching.value = false

            // Append online diverse batch ahead of user
            appendRandomRoamingBatch()
        }
    }

    fun appendRandomRoamingBatch() {
        viewModelScope.launch {
            val tagsPool = listOf("流行", "rock", "jazz", "民谣", "ambient", "古典", "chill", "classic", "hits", "cpop")
            val randomTag = tagsPool.random()
            val domestic = exclusionManager.isDomesticOnly.value

            val cloudResult = if (domestic) {
                api.searchStations(randomTag, limit = 40)
            } else {
                api.getStationsByTag(randomTag, limit = 40)
            }

            val cloudList = cloudResult.getOrNull()?.let { exclusionManager.filterStations(it) } ?: emptyList()
            val currentIds = _playlist.value.map { it.id }.toSet()

            // Merge unplayed presets + cloud stations
            val candidatePool = (PresetsData.allStations.filter { it.id !in recentRoamingIds && it.id !in currentIds } +
                    cloudList.filter { it.id !in recentRoamingIds && it.id !in currentIds }).shuffled().take(15)

            if (candidatePool.isNotEmpty()) {
                _playlist.value = _playlist.value + candidatePool
            }
        }
    }

    fun playFavoritesPlaylist(startStation: RadioStation? = null) {
        val favs = favoriteStations.value
        if (favs.isNotEmpty()) {
            _selectedScenario.value = "我的收藏"
            _playlist.value = favs
            val targetIndex = if (startStation != null) {
                favs.indexOfFirst { it.id == startStation.id }.coerceAtLeast(0)
            } else 0
            playStationAtIndex(targetIndex)
        } else {
            _selectedScenario.value = "精选推荐"
            _playlist.value = exclusionManager.filterStations(PresetsData.defaultStations)
            playStationAtIndex(0)
        }
    }

    fun selectScenario(scenario: String) {
        val cleanScenario = scenario.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
        _selectedScenario.value = cleanScenario

        if (cleanScenario == "我的收藏" || cleanScenario.contains("收藏")) {
            playFavoritesPlaylist()
            return
        }

        // Check if custom scenario
        val customMatch = _customScenarios.value.find { 
            val cleanTitle = it.title.replace(Regex("[\\p{So}\\p{Sk}]"), "").trim()
            cleanTitle == cleanScenario || it.id == scenario || it.title == scenario
        }
        if (customMatch != null) {
            if (customMatch.stations.isNotEmpty()) {
                val filtered = exclusionManager.filterStations(customMatch.stations)
                if (filtered.isNotEmpty()) {
                    _playlist.value = filtered
                    playStationAtIndex(0)
                    return
                }
            }
            viewModelScope.launch {
                _isSearching.value = true
                val query = customMatch.query.ifBlank { customMatch.title }.trim()
                // 1. Instant local preset matching with query (guaranteed fast zero-latency response)
                val localMatches = exclusionManager.filterStations(PresetsData.findStationsByKeyword(query))
                if (localMatches.isNotEmpty()) {
                    _playlist.value = localMatches
                    playStationAtIndex(0)
                }

                // 2. Online search with domestic filter respected
                val isDomestic = exclusionManager.isDomesticOnly.value
                api.searchStations(query, isDomestic = isDomestic, limit = 60).onSuccess { list ->
                    val filtered = exclusionManager.filterStations(list)
                    val combined = (localMatches + filtered).distinctBy { it.id }
                    if (combined.isNotEmpty()) {
                        _playlist.value = combined
                        updateSavedPlaylistIfMemoryEnabled()
                        if (localMatches.isEmpty()) {
                            playStationAtIndex(0)
                        }
                    }
                }
                _isSearching.value = false
            }
            return
        }

        // Check if builtin scenario has custom user overrides
        val overriddenList = _scenarioStationOverrides.value[cleanScenario]
        if (!overriddenList.isNullOrEmpty()) {
            val filtered = exclusionManager.filterStations(overriddenList)
            if (filtered.isNotEmpty()) {
                _playlist.value = filtered
                playStationAtIndex(0)
                return
            }
        }

        when {
            cleanScenario.contains("央视") || cleanScenario.contains("CCTV") -> {
                val cctv = exclusionManager.filterStations(PresetsData.tvAudioStations)
                _playlist.value = cctv.ifEmpty { exclusionManager.filterStations(PresetsData.featuredStations) }
                playStationAtIndex(0)
            }
            cleanScenario.contains("央广") || cleanScenario.contains("CNR") -> {
                val cnr = exclusionManager.filterStations(
                    PresetsData.findStationsByKeywords(listOf("CNR", "中国之声", "经济之声", "中华之声", "环球资讯", "国家电台"))
                )
                _playlist.value = cnr.ifEmpty { exclusionManager.filterStations(PresetsData.nationalStations) }
                playStationAtIndex(0)
            }
            cleanScenario.contains("港澳") || cleanScenario.contains("香港") || cleanScenario.contains("澳门") -> {
                val hkMacau = exclusionManager.filterStations(
                    PresetsData.allStations.filter { s ->
                        val text = "${s.name} ${s.tags} ${s.state ?: ""} ${s.country}"
                        text.contains("香港") || text.contains("澳门") || text.contains("澳門") ||
                                text.contains("RTHK") || text.contains("港澳") || text.contains("Macau") ||
                                text.contains("Hong Kong", ignoreCase = true)
                    }
                )
                _playlist.value = hkMacau.ifEmpty { exclusionManager.filterStations(PresetsData.worldStations) }
                playStationAtIndex(0)
                viewModelScope.launch {
                    api.searchStations("香港", isDomestic = false, limit = 40).onSuccess { list ->
                        val clean = list.filter {
                            val text = "${it.name} ${it.tags} ${it.state ?: ""} ${it.country}"
                            text.contains("香港") || text.contains("澳门") || text.contains("澳門") ||
                                    text.contains("RTHK") || text.contains("Macau") ||
                                    text.contains("Hong Kong", ignoreCase = true)
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("随机漫游") || cleanScenario == "每日发现" -> {
                startRandomRoaming()
            }
            cleanScenario.contains("路况") || cleanScenario.contains("交通") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.trafficStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    val isDomestic = exclusionManager.isDomesticOnly.value
                    api.searchStations("交通", isDomestic = isDomestic, limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            lower.contains("交通") || lower.contains("路况") || lower.contains("traffic")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("潮流通勤") || cleanScenario.contains("通勤") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.commuteStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    val isDomestic = exclusionManager.isDomesticOnly.value
                    api.searchStations("流行", isDomestic = isDomestic, limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            !lower.contains("新闻") && !lower.contains("news") && !lower.contains("助眠") &&
                            !lower.contains("交通") && !lower.contains("路况")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("晚间助眠") || cleanScenario.contains("助眠") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.sleepStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    val isDomestic = exclusionManager.isDomesticOnly.value
                    api.searchStations("轻音乐", isDomestic = isDomestic, limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            !lower.contains("新闻") && !lower.contains("news") && !lower.contains("rock") &&
                            !lower.contains("戏曲") && !lower.contains("京剧") && !lower.contains("talk")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("咖啡专注") || cleanScenario.contains("专注") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.focusStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    api.getStationsByTag("jazz", limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            !lower.contains("新闻") && !lower.contains("news") && !lower.contains("talk")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("资讯谈话") || cleanScenario.contains("实时新闻") || cleanScenario.contains("新闻") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.newsStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    val isDomestic = exclusionManager.isDomesticOnly.value
                    api.searchStations("新闻", isDomestic = isDomestic, limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list)
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("摇滚") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.rockStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    api.searchStations("rock", limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            !lower.contains("新闻") && !lower.contains("news") && !lower.contains("talk") &&
                                    !lower.contains("助眠") && !lower.contains("ambient")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("经典") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.classicStations)
                playStationAtIndex(0)
                viewModelScope.launch {
                    val isDomestic = exclusionManager.isDomesticOnly.value
                    api.searchStations("经典", isDomestic = isDomestic, limit = 40).onSuccess { list ->
                        val clean = exclusionManager.filterStations(list).filter {
                            val lower = (it.name + " " + it.tags).lowercase()
                            !lower.contains("新闻") && !lower.contains("news")
                        }
                        if (clean.isNotEmpty()) {
                            val existingIds = _playlist.value.map { it.id }.toSet()
                            _playlist.value = _playlist.value + clean.filter { it.id !in existingIds }
                            updateSavedPlaylistIfMemoryEnabled()
                        }
                    }
                }
            }
            cleanScenario.contains("环球") -> {
                _playlist.value = exclusionManager.filterStations(PresetsData.worldStations)
                playStationAtIndex(0)
            }
            cleanScenario.contains("本地") -> {
                val customEnabled = _isCustomRegionEnabled.value
                val prov = if (customEnabled) _userSelectedProvince.value else _detectedProvince.value
                val city = if (customEnabled) _userSelectedCity.value else _detectedCity.value
                loadLocalScenarioStations(prov, city)
            }
            else -> {
                // "精选推荐"
                _playlist.value = exclusionManager.filterStations(PresetsData.featuredStations)
                playStationAtIndex(0)
                expandPlaylistWithChinaStations()
            }
        }
    }

    fun selectCountry(country: String) {
        viewModelScope.launch {
            _selectedScenario.value = country
            _isSearching.value = true
            api.getStationsByCountry(country, limit = 100).onSuccess { list ->
                if (list.isNotEmpty()) {
                    _playlist.value = list
                    playStationAtIndex(0)
                }
            }
            _isSearching.value = false
        }
    }

    fun toggleSleepMode() {
        _isSleepModeActive.value = !_isSleepModeActive.value
        if (_isSleepModeActive.value && sleepTimerSeconds.value == null) {
            // Auto start 30 min timer on sleep mode by default
            setSleepTimer(30)
        }
    }

    fun playStationAtIndex(index: Int) {
        val list = _playlist.value
        if (index in list.indices) {
            localRecordingPlayer.stop()
            _currentIndex.value = index
            val station = list[index]
            val isFav = favoritesRepo.isFavorite(station.id)
            val updated = favoritesRepo.applyCustomName(station.copy(isFavorite = isFav))
            player.playStation(updated)
            favoritesRepo.addToHistory(updated)

            // Deduplicate in recent roaming queue
            recentRoamingIds.remove(station.id)
            recentRoamingIds.addLast(station.id)
            if (recentRoamingIds.size > 200) {
                recentRoamingIds.removeFirst()
            }

            // Infinite Roaming: Automatically extend playlist ahead when near end
            if (_selectedScenario.value.contains("随机漫游") && index >= list.size - 4) {
                appendRandomRoamingBatch()
            }

            // Warm up adjacent stations (i-1 and i+1) to slash channel-switch TTFB latency
            val prevStation = list.getOrNull(index - 1)
            val nextStation = list.getOrNull(index + 1)
            player.warmUpAdjacentStations(listOfNotNull(prevStation, nextStation))

            // Save playback memory (station, scenario, playlist, index)
            savePlaybackMemory(updated, _selectedScenario.value, list, index)
        }
    }

    fun prepareStationAtIndex(index: Int) {
        val list = _playlist.value
        if (index in list.indices) {
            _currentIndex.value = index
            val station = list[index]
            val isFav = favoritesRepo.isFavorite(station.id)
            val updated = favoritesRepo.applyCustomName(station.copy(isFavorite = isFav))
            player.prepareStation(updated)
            favoritesRepo.addToHistory(updated)

            val prevStation = list.getOrNull(index - 1)
            val nextStation = list.getOrNull(index + 1)
            player.warmUpAdjacentStations(listOfNotNull(prevStation, nextStation))

            savePlaybackMemory(updated, _selectedScenario.value, list, index)
        }
    }

    fun renameFavoriteStation(stationId: String, newName: String?) {
        favoritesRepo.setCustomStationName(stationId, newName)
        val currentList = _playlist.value.toMutableList()
        val index = currentList.indexOfFirst { it.id == stationId }
        if (index != -1) {
            val updatedStation = favoritesRepo.applyCustomName(currentList[index])
            currentList[index] = updatedStation
            _playlist.value = currentList
            player.updateStationName(stationId, updatedStation.name)
        }
    }

    fun reorderPlaylist(newList: List<RadioStation>) {
        _playlist.value = newList
        val curStation = playerState.value.currentStation
        if (curStation != null) {
            val newIdx = newList.indexOfFirst { it.id == curStation.id }
            if (newIdx != -1) {
                _currentIndex.value = newIdx
            }
        }
        updateSavedPlaylistIfMemoryEnabled()
    }

    fun playStation(station: RadioStation) {
        val list = _playlist.value.toMutableList()
        var targetIndex = list.indexOfFirst { it.id == station.id }
        if (targetIndex == -1) {
            list.add(station)
            _playlist.value = list
            targetIndex = list.lastIndex
        }
        playStationAtIndex(targetIndex)
    }

    /**
     * Seamlessly adopts the entire explore/search list into the vertical flow pager
     */
    fun playStationFromExplore(station: RadioStation) {
        val exploreList = _exploreStations.value
        if (exploreList.isNotEmpty()) {
            _playlist.value = exploreList
            val targetIndex = exploreList.indexOfFirst { it.id == station.id }
            playStationAtIndex(if (targetIndex >= 0) targetIndex else 0)
        } else {
            playStation(station)
        }
    }

    fun nextStation() {
        val list = _playlist.value
        if (list.isNotEmpty()) {
            if (_selectedScenario.value.contains("随机漫游") && _currentIndex.value >= list.size - 2) {
                appendRandomRoamingBatch()
            }
            val next = (_currentIndex.value + 1) % list.size
            playStationAtIndex(next)
        }
    }

    fun previousStation() {
        val list = _playlist.value
        if (list.isNotEmpty()) {
            val prev = if (_currentIndex.value - 1 < 0) list.size - 1 else _currentIndex.value - 1
            playStationAtIndex(prev)
        }
    }

    fun togglePlayPause() {
        player.togglePlayPause()
    }

    fun toggleFavoriteCurrent() {
        val current = playerState.value.currentStation ?: return
        toggleFavorite(current)
    }

    fun toggleFavorite(station: RadioStation) {
        val isNowFav = favoritesRepo.toggleFavorite(station)
        player.updateFavoriteStatus(station.id, isNowFav)
        val list = _playlist.value
        val idx = list.indexOfFirst { it.id == station.id }
        if (idx >= 0) {
            val updated = list.toMutableList()
            updated[idx] = updated[idx].copy(isFavorite = isNowFav)
            _playlist.value = updated
        }
    }

    fun toggleRecording() {
        val current = playerState.value.currentStation ?: return
        if (recorderManager.isRecording.value) {
            recorderManager.stopRecording()
        } else {
            recorderManager.startRecording(current)
        }
    }

    // ================= Music Recognition (听歌识曲) =================
    private val _floatingRecognizedSong = MutableStateFlow<RecognizedSong?>(null)
    val floatingRecognizedSong: StateFlow<RecognizedSong?> = _floatingRecognizedSong.asStateFlow()

    fun showToast(message: String) {
        viewModelScope.launch(Dispatchers.Main) {
            try {
                android.widget.Toast.makeText(getApplication(), message, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    fun dismissFloatingRecognizedSong() {
        _floatingRecognizedSong.value = null
    }

    fun startSilentRecognition() {
        val curState = recognitionState.value
        if (curState is RecognitionState.Sampling || curState is RecognitionState.Fingerprinting || curState is RecognitionState.QueryingCloud) {
            recognitionManager.resetState()
            showToast("已停止识曲")
            return
        }

        // Clean reset in case of previous Error/NoMatch to avoid instant re-failure
        recognitionManager.resetState()

        val isStationPlaying = playerState.value.status == PlaybackStatus.PLAYING && playerState.value.currentStation != null
        val mode = if (isStationPlaying) {
            RecognitionMode.RADIO_STREAM
        } else {
            showToast("当前广播未播放，正在启用麦克风环境识曲")
            RecognitionMode.MICROPHONE
        }
        _currentRecognitionMode.value = mode
        startMusicRecognition(mode)
    }

    fun openMusicRecognition(preferredMode: RecognitionMode? = null) {
        val mode = preferredMode ?: if (playerState.value.status == PlaybackStatus.PLAYING && playerState.value.currentStation != null) {
            RecognitionMode.RADIO_STREAM
        } else {
            RecognitionMode.MICROPHONE
        }
        _currentRecognitionMode.value = mode
        _showRecognitionDialog.value = true
        startMusicRecognition(mode)
    }

    fun closeMusicRecognition() {
        _showRecognitionDialog.value = false
        recognitionManager.resetState()
    }

    fun startMusicRecognition(mode: RecognitionMode) {
        _currentRecognitionMode.value = mode
        if (mode == RecognitionMode.RADIO_STREAM) {
            val station = playerState.value.currentStation
            if (station != null) {
                recognitionManager.recognizeCurrentStation(station)
            } else {
                _currentRecognitionMode.value = RecognitionMode.MICROPHONE
                recognitionManager.recognizeFromMicrophone()
            }
        } else {
            recognitionManager.recognizeFromMicrophone()
        }
    }

    fun applyRecognizedSongToNowPlaying(song: RecognizedSong) {
        val title = "${song.title} - ${song.artist}"
        player.updateNowPlayingTitle(title)
    }

    fun deleteRecognizedSong(id: String) {
        recognitionManager.deleteSong(id)
    }

    fun clearRecognitionHistory() {
        recognitionManager.clearHistory()
    }

    fun setSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            sleepTimer.cancelTimer()
        } else {
            sleepTimer.startTimer(minutes)
        }
    }

    private fun prewarmExploreCache() {
        viewModelScope.launch(Dispatchers.IO) {
            // 1. Prewarm "全国精选"
            val initialPresets = exclusionManager.filterStations(PresetsData.defaultStations)
            val nationalDedicated = DedicatedSourceManager.getCachedNationalStations().ifEmpty {
                DedicatedSourceManager.getNationalStations()
            }
            val mergedPresets = if (nationalDedicated.isNotEmpty()) {
                DedicatedSourceManager.mergeWithDedicatedStations(initialPresets, nationalDedicated)
            } else initialPresets
            exploreStationCache["全国精选"] = mergedPresets
            if (_exploreStations.value.isEmpty()) {
                _exploreStations.value = mergedPresets
            }

            // 2. Prewarm top categories from local presets
            val categoriesToPrewarm = listOf(
                "央视伴音" to listOf("CCTV", "央视", "伴音"),
                "国家广播" to listOf("CNR", "CRI", "中国之声", "环球资讯", "华语环球"),
                "热门流行" to listOf("流行", "音乐", "金曲", "潮声", "pop", "cpop"),
                "实时新闻" to listOf("新闻", "资讯", "联播", "权威", "news"),
                "交通出行" to listOf("交通", "路况", "畅通", "交广", "出行", "traffic"),
                "经典老歌" to listOf("经典", "岁月", "典藏", "老歌", "金曲", "oldies"),
                "轻音助眠" to listOf("助眠", "轻音乐", "舒缓", "纯净", "冥想", "ambient", "chill"),
                "流行音乐" to listOf("流行", "音乐", "金曲", "动感", "飞扬", "pop", "cpop"),
                "新闻资讯" to listOf("新闻", "资讯", "权威", "早新闻", "联播", "news"),
                "交通路况" to listOf("交通", "路况", "交广", "畅通", "出行", "traffic"),
                "财经经济" to listOf("财经", "经济", "股市", "商业", "第一财经", "finance"),
                "华语经典" to listOf("经典", "岁月", "典藏", "老歌", "华语", "oldies"),
                "文艺戏剧" to listOf("文艺", "戏曲", "梨园", "剧场", "京剧", "百家"),
                "粤语名声" to listOf("粤语", "南粤", "大湾区", "珠江", "香港", "cantopop")
            )
            for ((catTitle, terms) in categoriesToPrewarm) {
                val matches = exclusionManager.filterStations(PresetsData.findStationsByKeywords(terms))
                val dedicatedMatches = DedicatedSourceManager.searchCachedDedicatedStations(terms)
                val merged = if (dedicatedMatches.isNotEmpty()) {
                    DedicatedSourceManager.mergeWithDedicatedStations(matches, dedicatedMatches)
                } else matches
                if (merged.isNotEmpty()) {
                    exploreStationCache[catTitle] = merged
                }
            }

            // 3. Prewarm user's local province if available
            val userProv = _userSelectedProvince.value ?: _detectedProvince.value
            if (!userProv.isNullOrBlank()) {
                val provMatches = exclusionManager.filterStations(PresetsData.findStationsByProvince(userProv))
                if (provMatches.isNotEmpty()) {
                    exploreStationCache[userProv] = provMatches
                }
            }
        }
    }

    fun loadExploreInitial(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            _currentExploreTag.value = "全国精选"

            // Check cache first for 0ms instantaneous load
            if (!forceRefresh) {
                val cached = exploreStationCache["全国精选"]
                if (!cached.isNullOrEmpty()) {
                    _exploreStations.value = cached
                    _isSearching.value = false
                    return@launch
                }
            }

            // Phase 1: Instant local display (< 5ms)
            val initialPresets = exclusionManager.filterStations(PresetsData.defaultStations)
            val nationalDedicated = DedicatedSourceManager.getCachedNationalStations()
            val mergedPresets = if (nationalDedicated.isNotEmpty()) {
                DedicatedSourceManager.mergeWithDedicatedStations(initialPresets, nationalDedicated)
            } else initialPresets

            if (mergedPresets.isNotEmpty()) {
                _exploreStations.value = mergedPresets
                exploreStationCache["全国精选"] = mergedPresets
                _isSearching.value = false
            } else {
                _isSearching.value = true
            }

            // Phase 2: If national dedicated wasn't cached, fetch asynchronously
            if (nationalDedicated.isEmpty() && DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.PUBLIC_ONLY) {
                val freshNational = DedicatedSourceManager.getNationalStations()
                if (freshNational.isNotEmpty()) {
                    val updated = DedicatedSourceManager.mergeWithDedicatedStations(_exploreStations.value, freshNational)
                    _exploreStations.value = updated
                    exploreStationCache["全国精选"] = updated
                    _isSearching.value = false
                }
            }

            // Phase 3: Cloud enrichment (only if mode allows public stations)
            if (DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.DEDICATED_ONLY) {
                api.getChinaStations(limit = 100).onSuccess { cloudList ->
                    val filtered = exclusionManager.filterStations(cloudList)
                    if (filtered.isNotEmpty()) {
                        val current = _exploreStations.value
                        val existingIds = current.map { it.id }.toSet()
                        val combined = current + filtered.filter { it.id !in existingIds }
                        val finalMerged = if (nationalDedicated.isNotEmpty()) {
                            DedicatedSourceManager.mergeWithDedicatedStations(combined, nationalDedicated)
                        } else combined
                        _exploreStations.value = finalMerged
                        exploreStationCache["全国精选"] = finalMerged
                    }
                }
            }
            _isSearching.value = false
        }
    }

    fun searchByRealTag(tagItem: com.dragon.fm.data.model.RealExploreTagItem) {
        viewModelScope.launch {
            _currentExploreTag.value = tagItem.title
            _radarSearchQuery.value = tagItem.title

            // Check cache first for 0ms instantaneous switch!
            val cached = exploreStationCache[tagItem.title]
            if (!cached.isNullOrEmpty()) {
                _exploreStations.value = cached
                _isSearching.value = false
                return@launch
            }

            when {
                tagItem.isProvince -> {
                    fetchProvinceStations(tagItem.title)
                }
                tagItem.isCountry -> {
                    fetchCountryStations(tagItem.searchTerms.firstOrNull() ?: tagItem.title)
                }
                tagItem.title == "全国精选" -> {
                    loadExploreInitial()
                }
                else -> {
                    // 1. Instant local preset matching with multi-term coverage (guaranteed 0ms result)
                    val localMatches = exclusionManager.filterStations(
                        PresetsData.findStationsByKeywords(tagItem.searchTerms)
                    )
                    val dedicatedMatches = DedicatedSourceManager.searchCachedDedicatedStations(tagItem.searchTerms)
                    val mergedLocal = if (dedicatedMatches.isNotEmpty()) {
                        DedicatedSourceManager.mergeWithDedicatedStations(localMatches, dedicatedMatches)
                    } else localMatches

                    if (mergedLocal.isNotEmpty()) {
                        _exploreStations.value = mergedLocal
                        exploreStationCache[tagItem.title] = mergedLocal
                        // If we already have items, don't block the UI with a full-screen spinner
                        _isSearching.value = false
                    } else {
                        _isSearching.value = true
                    }

                    // 2. Query cloud stations only if mode is HYBRID or PUBLIC_ONLY
                    if (DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.DEDICATED_ONLY) {
                        val isDomestic = exclusionManager.isDomesticOnly.value
                        api.searchStationsWithTerms(tagItem.searchTerms, isDomestic = isDomestic, limit = 80).onSuccess { cloudList ->
                            val filteredCloud = exclusionManager.filterStations(cloudList)
                            val combined = (mergedLocal + filteredCloud).distinctBy { it.id }
                            val finalMerged = if (dedicatedMatches.isNotEmpty()) {
                                DedicatedSourceManager.mergeWithDedicatedStations(combined, dedicatedMatches)
                            } else combined
                            if (finalMerged.isNotEmpty()) {
                                _exploreStations.value = finalMerged
                                exploreStationCache[tagItem.title] = finalMerged
                            }
                        }
                    }
                    _isSearching.value = false
                }
            }
        }
    }

    fun searchOnline(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            val cacheKey = "query:${query.trim()}"
            val cached = exploreStationCache[cacheKey]
            if (!cached.isNullOrEmpty()) {
                _exploreStations.value = cached
                _isSearching.value = false
                return@launch
            }

            _isSearching.value = true
            val isDomestic = exclusionManager.isDomesticOnly.value
            // Step 1: Instant local preset matching (zero latency display)
            val localMatches = exclusionManager.filterStations(PresetsData.findStationsByKeyword(query))
            if (localMatches.isNotEmpty()) {
                _exploreStations.value = localMatches
                _isSearching.value = false
            }

            // Step 2: Query dedicated high-availability official streams
            val dedicatedMatches = DedicatedSourceManager.searchDedicatedStations(query, _userSelectedProvince.value ?: _detectedProvince.value)
            if (dedicatedMatches.isNotEmpty()) {
                val merged = DedicatedSourceManager.mergeWithDedicatedStations(_exploreStations.value, dedicatedMatches)
                _exploreStations.value = exclusionManager.filterStations(merged)
                _isSearching.value = false
            }

            // Step 3: Query cloud stations with domestic scoping (only if mode allows)
            if (DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.DEDICATED_ONLY) {
                api.searchStations(query, isDomestic = isDomestic, limit = 100).onSuccess { cloudList ->
                    val filteredCloud = exclusionManager.filterStations(cloudList)
                    val current = _exploreStations.value
                    val combined = (current + filteredCloud).distinctBy { it.id }
                    val finalMerged = if (dedicatedMatches.isNotEmpty()) {
                        DedicatedSourceManager.mergeWithDedicatedStations(combined, dedicatedMatches)
                    } else combined
                    if (finalMerged.isNotEmpty()) {
                        _exploreStations.value = finalMerged
                        exploreStationCache[cacheKey] = finalMerged
                    }
                }.onFailure {
                    if (_exploreStations.value.isEmpty()) {
                        _exploreStations.value = emptyList()
                    }
                }
            }
            if (_exploreStations.value.isNotEmpty()) {
                exploreStationCache[cacheKey] = _exploreStations.value
            }
            _isSearching.value = false
        }
    }

    fun openTagExplore(tagQuery: String) {
        _radarSearchQuery.value = tagQuery
        _currentExploreTag.value = tagQuery
        searchOnline(tagQuery)
    }

    fun clearRadarQuery() {
        _radarSearchQuery.value = ""
    }

    fun fetchTagStations(tag: String) {
        viewModelScope.launch {
            val cached = exploreStationCache[tag]
            if (!cached.isNullOrEmpty()) {
                _exploreStations.value = cached
                _isSearching.value = false
                return@launch
            }
            _isSearching.value = true
            val localMatches = exclusionManager.filterStations(PresetsData.findStationsByKeyword(tag))
            if (localMatches.isNotEmpty()) {
                _exploreStations.value = localMatches
                _isSearching.value = false
            }

            api.getStationsByTag(tag, limit = 100).onSuccess { cloudList ->
                val filteredCloud = exclusionManager.filterStations(cloudList)
                val combined = (localMatches + filteredCloud).distinctBy { it.id }
                if (combined.isNotEmpty()) {
                    _exploreStations.value = combined
                    exploreStationCache[tag] = combined
                }
            }
            _isSearching.value = false
        }
    }

    fun fetchCountryStations(country: String) {
        viewModelScope.launch {
            val cached = exploreStationCache[country]
            if (!cached.isNullOrEmpty()) {
                _exploreStations.value = cached
                _isSearching.value = false
                return@launch
            }
            _isSearching.value = true
            api.getStationsByCountry(country, limit = 100).onSuccess {
                val filtered = exclusionManager.filterStations(it)
                _exploreStations.value = filtered
                exploreStationCache[country] = filtered
            }
            _isSearching.value = false
        }
    }

    fun fetchProvinceStations(province: String) {
        viewModelScope.launch {
            // Check cache first for 0ms switch
            val cached = exploreStationCache[province]
            if (!cached.isNullOrEmpty()) {
                _exploreStations.value = cached
                _isSearching.value = false
                return@launch
            }

            // Step 1: Instant local preset matching for province (< 5ms)
            val localMatches = exclusionManager.filterStations(PresetsData.findStationsByProvince(province))
            val cachedDedicated = DedicatedSourceManager.getCachedStationsByProvince(province)
            val initial = if (cachedDedicated.isNotEmpty()) {
                DedicatedSourceManager.mergeWithDedicatedStations(localMatches, cachedDedicated)
            } else localMatches

            if (initial.isNotEmpty()) {
                _exploreStations.value = initial
                _isSearching.value = false
            } else {
                _isSearching.value = true
            }

            // Step 2: Fetch dedicated official streams for province (domestic, ~100-200ms)
            var currentList = initial
            if (cachedDedicated.isEmpty() && DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.PUBLIC_ONLY) {
                val dedicated = DedicatedSourceManager.getStationsByProvince(province)
                if (dedicated.isNotEmpty()) {
                    currentList = DedicatedSourceManager.mergeWithDedicatedStations(currentList, dedicated)
                    _exploreStations.value = exclusionManager.filterStations(currentList)
                    exploreStationCache[province] = _exploreStations.value
                    _isSearching.value = false
                }
            }

            // Step 3: Query province cloud stations (only if not DEDICATED_ONLY)
            if (DedicatedSourceManager.currentSourceMode != com.dragon.fm.data.model.StreamSourceMode.DEDICATED_ONLY) {
                api.getChinaStationsByProvince(province, limit = 80).onSuccess { cloudList ->
                    val filteredCloud = exclusionManager.filterStations(cloudList)
                    val combined = (currentList + filteredCloud).distinctBy { it.id }
                    if (combined.isNotEmpty()) {
                        _exploreStations.value = combined
                        exploreStationCache[province] = combined
                    }
                }
            }
            if (_exploreStations.value.isNotEmpty()) {
                exploreStationCache[province] = _exploreStations.value
            }
            _isSearching.value = false
        }
    }

    fun switchLine(lineIndex: Int) {
        player.switchLine(lineIndex)
        val cur = playerState.value.currentStation ?: return
        val curList = _playlist.value
        val idx = curList.indexOfFirst { it.id == cur.id }
        if (idx != -1) {
            val updated = curList.toMutableList()
            updated[idx] = updated[idx].copy(activeLineIndex = lineIndex)
            _playlist.value = updated
        }
        val exploreList = _exploreStations.value
        val exploreIdx = exploreList.indexOfFirst { it.id == cur.id }
        if (exploreIdx != -1) {
            val updatedExplore = exploreList.toMutableList()
            updatedExplore[exploreIdx] = updatedExplore[exploreIdx].copy(activeLineIndex = lineIndex)
            _exploreStations.value = updatedExplore
        }
    }

    fun retryPlayback() {
        player.retryCurrentStation()
    }

    fun quitApplication(activity: android.app.Activity?) {
        player.stop()
        sleepTimer.cancelTimer()
        recorderManager.stopRecording()
        com.dragon.fm.player.DragonMediaSessionService.stopPlaybackAndService(getApplication())
        activity?.finishAffinity()
    }

    fun runSpeedTest() {
        viewModelScope.launch {
            val list = if (_exploreStations.value.isNotEmpty()) _exploreStations.value else _playlist.value
            com.dragon.fm.player.StationSpeedTester.batchTestStations(list)
            if (_isSortByLatency.value) {
                sortPlaylistByLatency()
            }
        }
    }

    fun runPlaylistSpeedTest() {
        viewModelScope.launch {
            val list = _playlist.value
            com.dragon.fm.player.StationSpeedTester.batchTestStations(list)
            sortPlaylistByLatency()
        }
    }

    fun toggleSortByLatency() {
        val next = !_isSortByLatency.value
        _isSortByLatency.value = next
        if (next) {
            viewModelScope.launch {
                val list = _playlist.value
                com.dragon.fm.player.StationSpeedTester.batchTestStations(list)
                sortPlaylistByLatency()
            }
        }
    }

    fun sortPlaylistByLatency() {
        val lMap = latencies.value
        val sorted = _playlist.value.sortedWith(
            compareBy(
                { val l = lMap[it.id]; if (l != null && l > 0) 0 else 1 },
                { lMap[it.id] ?: Long.MAX_VALUE }
            )
        )
        _playlist.value = sorted
    }

    fun sortExploreByLatency() {
        val lMap = latencies.value
        val sorted = _exploreStations.value.sortedWith(
            compareBy(
                { val l = lMap[it.id]; if (l != null && l > 0) 0 else 1 },
                { lMap[it.id] ?: Long.MAX_VALUE }
            )
        )
        _exploreStations.value = sorted
    }

    fun addCustomStation(name: String, url: String) {
        val station = RadioStation(
            id = "custom-${System.currentTimeMillis()}",
            name = name,
            url = url,
            urlResolved = url,
            country = "自定义频段",
            tags = "User Stream",
            frequencyMhz = 95.5f
        )
        favoritesRepo.addCustomStation(station)
        playStation(station)
    }

    fun deleteRecordedFile(file: RecordedFile) {
        if (playingRecordedFile.value?.file?.absolutePath == file.file.absolutePath) {
            localRecordingPlayer.stop()
        }
        recorderManager.deleteRecording(file.file)
    }

    fun playRecordedFile(file: RecordedFile) {
        player.pause()
        localRecordingPlayer.playFile(file)
    }

    fun toggleRecordedFilePlayPause() {
        localRecordingPlayer.togglePlayPause()
    }

    fun seekRecordedFile(posMs: Long) {
        localRecordingPlayer.seekTo(posMs)
    }

    fun setRecordedFileSpeed(speed: Float) {
        localRecordingPlayer.setSpeed(speed)
    }

    fun cycleRecordedFileSpeed(): Float {
        return localRecordingPlayer.cycleSpeed()
    }

    fun stopRecordedFile() {
        localRecordingPlayer.stop()
    }

    fun refreshRecordings() {
        recorderManager.refreshRecordings()
    }

    override fun onCleared() {
        super.onCleared()
        localRecordingPlayer.release()
    }
}
