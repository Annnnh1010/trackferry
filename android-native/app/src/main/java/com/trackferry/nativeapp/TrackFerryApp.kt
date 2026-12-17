package com.trackferry.nativeapp

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.trackferry.nativeapp.data.AppPreferences
import com.trackferry.nativeapp.data.AudioCacheManager
import com.trackferry.nativeapp.data.NetworkRepository
import com.trackferry.nativeapp.data.SandboxAudioGenerator
import com.trackferry.nativeapp.data.SandboxRepository
import com.trackferry.nativeapp.data.SwitchingRepository
import com.trackferry.nativeapp.data.TrackFerryRepository
import com.trackferry.nativeapp.design.DeviceTierDetector
import com.trackferry.nativeapp.design.TfHaptics
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.ClientMeInfo
import com.trackferry.nativeapp.model.RouteKind
import com.trackferry.nativeapp.model.RouteStatus
import com.trackferry.nativeapp.model.ServerConfig
import com.trackferry.nativeapp.network.ClientApiService
import com.trackferry.nativeapp.network.RouteSelector
import com.trackferry.nativeapp.network.ServerDiscovery
import com.trackferry.nativeapp.network.ServerGate
import com.trackferry.nativeapp.network.mergeServerUrls
import com.trackferry.nativeapp.player.AudioDspController
import com.trackferry.nativeapp.player.PlaybackController
import com.trackferry.nativeapp.player.PlaybackStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 应用单例容器：
 * - 0ms 同步初始化配置与曲库镜像；
 * - 通过 `SwitchingRepository` 在免登录测试模式与真实 TrackFerry 服务端之间热切换；
 * - 自动持久化主题、服务器配置、歌词偏移、译文开关与 EQ 预设。
 */
class TrackFerryApp : Application(), ImageLoaderFactory {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var preferences: AppPreferences
        private set
    lateinit var haptics: TfHaptics
        private set
    lateinit var apiService: ClientApiService
        private set
    lateinit var routeSelector: RouteSelector
        private set
    lateinit var serverDiscovery: ServerDiscovery
        private set
    lateinit var sandboxRepository: SandboxRepository
        private set
    lateinit var networkRepository: NetworkRepository
        private set
    internal lateinit var nativeUpdates: com.trackferry.nativeapp.network.NativeUpdates
        private set
    lateinit var switchingRepository: SwitchingRepository
        private set
    lateinit var repository: TrackFerryRepository
        private set
    lateinit var audioGenerator: SandboxAudioGenerator
        private set
    lateinit var audioCacheManager: AudioCacheManager
        private set
    lateinit var audioDsp: AudioDspController
        private set
    lateinit var playbackStore: PlaybackStore
        private set
    lateinit var playbackController: PlaybackController
        private set

    private val _themePreset = MutableStateFlow(ThemePreset.Night)
    val themePreset: StateFlow<ThemePreset> = _themePreset.asStateFlow()

    private val _themeMode = MutableStateFlow("system")
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _lightPreset = MutableStateFlow(ThemePreset.Mist)
    val lightPreset: StateFlow<ThemePreset> = _lightPreset.asStateFlow()

    private val _darkPreset = MutableStateFlow(ThemePreset.Night)
    val darkPreset: StateFlow<ThemePreset> = _darkPreset.asStateFlow()

    private val _performanceTier = MutableStateFlow(PerformanceTier.High)
    val performanceTier: StateFlow<PerformanceTier> = _performanceTier.asStateFlow()

    private val _serverConfig = MutableStateFlow(ServerConfig())
    val serverConfig: StateFlow<ServerConfig> = _serverConfig.asStateFlow()

    private val _currentMe = MutableStateFlow(com.trackferry.nativeapp.model.ClientMeInfo.Unconfirmed)
    val currentMe: StateFlow<com.trackferry.nativeapp.model.ClientMeInfo> = _currentMe.asStateFlow()
    private val _openExperience = MutableStateFlow(false)
    val openExperienceSheet: StateFlow<Boolean> = _openExperience.asStateFlow()
    fun openExperience() {
        if (signedIn() && _currentMe.value.userId > 0) {
            appScope.launch { if (confirmIdentity()) _openExperience.value = true }
        } else _openExperience.value = true
    }
    fun consumeExperience() { _openExperience.value = false }

    private val identityMutex = Mutex()
    private val _identityError = MutableStateFlow(false)
    val identityError = _identityError.asStateFlow()
    private val _writingMode = MutableStateFlow(false)
    val writingMode = _writingMode.asStateFlow()

    fun refreshCurrentMe() {
        if (signedIn()) appScope.launch { confirmIdentity() }
    }

    private fun onExperienceChanged(token: String) {
        if (token.isBlank() || token != _serverConfig.value.deviceToken || !networkRepository.canUseHomeControl) return
        networkRepository.setHomeControlAllowed(false)
        appScope.launch {
            if (_serverConfig.value.deviceToken == token) confirmIdentity(restart = true)
        }
    }

    private suspend fun confirmIdentity(restart: Boolean = false): Boolean = identityMutex.withLock {
        if (!signedIn()) return@withLock false
        readIdentity(_serverConfig.value, restart)
    }

    private suspend fun readIdentity(config: ServerConfig, restart: Boolean): Boolean {
        val server = config.serverId.ifBlank { _routeStatus.value.serverId }
        val known = preferences.knowsExperience(server)
        val base = activeBaseUrl()
        fun sameAccount() = _serverConfig.value.let { it.deviceToken == config.deviceToken &&
            it.serverId == config.serverId && !it.isSandboxMode && base == activeBaseUrl() }
        if (base.isBlank() || !sameAccount()) return false
        val first = apiService.fetchMe(base, config.deviceToken, known, server)
        if (!sameAccount()) return false
        val response = if (first.isFailure) apiService.fetchMe(base, config.deviceToken, known, server) else first
        return withContext(Dispatchers.Main.immediate) {
            if (!sameAccount()) return@withContext false
            val previous = _currentMe.value
            val me = response.getOrNull() ?: ClientMeInfo.Unconfirmed
            if (me.userId > 0 && previous.userId > 0 && previous.userId != me.userId) {
                onTokenRejected(config.deviceToken)
                return@withContext false
            }
            if (me.isLocalPlayer || me.experienceMode == "home_control") preferences.rememberExperience(me.serverId)
            if (me.userId == 0L && response.exceptionOrNull() is java.io.IOException && previous.isLocalPlayer) {
                networkRepository.setHomeControlAllowed(false)
                return@withContext false
            }
            networkRepository.setHomeControlAllowed(me.canUseHomeControl)
            if (!me.canUseHomeControl) playbackController.forceLocalExperience()
            else if (previous.isLocalPlayer || restart) networkRepository.resumeHomeControl()
            playbackController.listening.bind(me, base, ::sameAccount)
            if (!sameAccount()) return@withContext false
            _currentMe.value = me
            _identityError.value = me.userId == 0L
            if (me.userId > 0) {
                syncServerNetworkUrls(me.networkHomeUrl, me.networkAwayUrl, me.networkAwayRemoved)
            }
            me.userId > 0
        }
    }

    suspend fun setExperience(mode: String): Result<Unit> {
        if (!_writingMode.compareAndSet(false, true)) return Result.failure(IllegalStateException("正在保存…"))
        val original = _serverConfig.value
        return try {
            identityMutex.withLock {
                runCatching {
                    check(signedIn() && original == _serverConfig.value && _currentMe.value.canChangeMode) { "账号已变化，请重新打开" }
                    val restart = networkRepository.canUseHomeControl
                    networkRepository.setHomeControlAllowed(false)
                    val result = apiService.setExperience(activeBaseUrl(), original.deviceToken, mode)
                    check(readIdentity(original, restart)) { "暂时无法确认，点此重试" }
                    if (_currentMe.value.experienceMode != mode) {
                        result.getOrThrow()
                        error("播放权限已变化")
                    }
                }
            }
        } finally { _writingMode.value = false }
    }

    private val _routeStatus = MutableStateFlow(RouteStatus())
    val routeStatus: StateFlow<RouteStatus> = _routeStatus.asStateFlow()

    /** 登录页顶部的说明，例如设备被移除后被退回登录页的原因。 */
    private val _signInNotice = MutableStateFlow<String?>(null)
    val signInNotice: StateFlow<String?> = _signInNotice.asStateFlow()

    private var routeJob: Job? = null

    @Volatile
    private var foreground = false

    /** 封面和接口共用一个客户端，令牌与明文限制才管得到图片请求。 */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).okHttpClient { apiService.okHttpClient() }.build()

    override fun onCreate() {
        super.onCreate()
        com.trackferry.nativeapp.core.DiagLog.init(this)
        preferences = AppPreferences(this)
        haptics = TfHaptics(this)
        apiService = ClientApiService(
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .addInterceptor(com.trackferry.nativeapp.network.DiagNetInterceptor)
                .addInterceptor(
                    ServerGate(
                        config = { _serverConfig.value },
                        activeBaseUrl = { _routeStatus.value.activeUrl.takeIf { it.startsWith("http") }.orEmpty() },
                        onTokenRejected = ::onTokenRejected,
                        allowHome = { ::networkRepository.isInitialized && networkRepository.canUseHomeControl },
                        onExperienceChanged = ::onExperienceChanged,
                    ),
                )
                .build(),
        )
        routeSelector = RouteSelector(apiService)
        serverDiscovery = ServerDiscovery(this)

        _themePreset.value = preferences.loadThemePreset()
        _themeMode.value = preferences.loadThemeMode()
        _lightPreset.value = preferences.loadLightPreset()
        _darkPreset.value = preferences.loadDarkPreset()
        _performanceTier.value = preferences.loadPerformanceTier(DeviceTierDetector.detect(this))
        val savedConfig = preferences.loadServerConfig()
        val migrated = preferences.migrateLegacyServer(savedConfig)
        _serverConfig.value = migrated ?: savedConfig
        if (_serverConfig.value.isSandboxMode) _currentMe.value = com.trackferry.nativeapp.model.ClientMeInfo()
        if (migrated != null) _signInNotice.value = "已经换成新版 App，请重新登录一次"
        _routeStatus.value = idleRoute(_serverConfig.value)

        sandboxRepository = SandboxRepository()
        networkRepository = NetworkRepository(
            context = this,
            apiService = apiService,
            routeSelector = routeSelector,
            serverConfigProvider = { _serverConfig.value },
            routeStatusProvider = { _routeStatus.value },
            onUpdateServerConfig = { updateServerConfig(it) },
            scope = appScope,
            isOnWifiProvider = { isOnWifi() },
            audioCacheManagerProvider = { if (::audioCacheManager.isInitialized) audioCacheManager else null },
        )
        nativeUpdates = com.trackferry.nativeapp.network.NativeUpdates(this, CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate))
        networkRepository.liveClient.onUpdate = nativeUpdates::receiveStatus
        networkRepository.liveClient.onExperienceChanged = ::onExperienceChanged
        networkRepository.liveClient.onNetworkChanged = ::syncServerNetworkUrls
        switchingRepository = SwitchingRepository(
            sandbox = sandboxRepository,
            network = networkRepository,
            serverConfig = _serverConfig,
        )
        repository = switchingRepository
        networkRepository.setHomeControlAllowed(false)

        audioGenerator = SandboxAudioGenerator(cacheDir)
        audioCacheManager = AudioCacheManager.createAndroid(
            context = this,
            okHttpClient = apiService.okHttpClient(),
            initialLimitMb = _serverConfig.value.cacheLimitMb,
        )
        audioDsp = AudioDspController().apply {
            restoreState(
                enabled = preferences.loadEqEnabled(),
                presetId = preferences.loadEqPresetId(),
                bandGains = preferences.loadEqBandGains(),
                preampDb = preferences.loadEqPreampDb(),
                autoPreamp = preferences.loadEqAutoPreamp(),
                bassBoost = preferences.loadEqBassBoost(),
                stereoWidth = preferences.loadEqStereoWidth(),
                balance = preferences.loadEqBalance(),
            )
        }

        runCatching {
            val am = getSystemService(android.media.AudioManager::class.java)
            am.registerAudioDeviceCallback(object : android.media.AudioDeviceCallback() {
                private var primed = false
                override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
                    // 注册时系统会把现有设备回调一遍，这次不算变化
                    if (!primed) { primed = true; return }
                    com.trackferry.nativeapp.core.DiagLog.i("输出", "接入设备类型 " + added.orEmpty().filter { it.isSink }.joinToString { it.type.toString() })
                }
                override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
                    com.trackferry.nativeapp.core.DiagLog.i("输出", "移除设备类型 " + removed.orEmpty().filter { it.isSink }.joinToString { it.type.toString() })
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }

        // 仅沙盒演示模式注入演示曲库；正式模式严格使用真实曲库镜像，不拿假歌污染正式播放队列
        val initialTracks = if (_serverConfig.value.isSandboxMode) {
            repository.library.value.tracks.ifEmpty { sandboxRepository.library.value.tracks }
        } else {
            repository.library.value.tracks
        }
        playbackStore = PlaybackStore(
            initialQueue = initialTracks,
            initialLyricOffsetMs = preferences.loadLyricOffsetMs(),
            initialShowTranslation = preferences.loadShowTranslation(),
        )
        networkRepository.onFavoriteConfirmed = playbackStore::setFavorite
        networkRepository.onWriteError = playbackStore::setErrorMessage
        playbackController = PlaybackController(
            context = this,
            store = playbackStore,
            dsp = audioDsp,
            repository = repository,
            audioGenerator = audioGenerator,
            audioCacheManager = audioCacheManager,
            okHttpClient = apiService.okHttpClient(),
            tokenProvider = { _serverConfig.value.deviceToken },
        )

        playbackController.onConnectionLost = { checkRoute() }
        appScope.launch {
            playbackStore.state.map { it.currentTrack?.id }.distinctUntilChanged().collect { tryHomeOnTrackChange() }
        }

        // 自动持久化歌词偏移与译文开关变更
        appScope.launch {
            playbackStore.state
                .map { it.lyricOffsetMs }
                .distinctUntilChanged()
                .collect { preferences.saveLyricOffsetMs(it) }
        }
        appScope.launch {
            playbackStore.state
                .map { it.showTranslation }
                .distinctUntilChanged()
                .collect { preferences.saveShowTranslation(it) }
        }
        appScope.launch {
            audioDsp.eqState
                .map { s ->
                    listOf(
                        s.enabled,
                        s.presetId,
                        s.bands.map { it.gainDb },
                        s.preampDb,
                        s.autoPreamp,
                        s.bassBoost,
                        s.stereoWidth,
                        s.balance,
                    )
                }
                .distinctUntilChanged()
                .collect {
                    val s = audioDsp.eqState.value
                    preferences.saveEqProfile(
                        enabled = s.enabled,
                        presetId = s.presetId,
                        bandGains = s.bands.map { it.gainDb },
                        preampDb = s.preampDb,
                        autoPreamp = s.autoPreamp,
                        bassBoost = s.bassBoost,
                        stereoWidth = s.stereoWidth,
                        balance = s.balance,
                    )
                }
        }

        watchNetwork()
        checkRoute(syncAfter = true)
    }

    private fun idleRoute(config: ServerConfig) = if (config.isSandboxMode) {
        RouteStatus(kind = RouteKind.Sandbox, activeUrl = "sandbox://local")
    } else {
        RouteStatus(kind = RouteKind.Offline, serverId = config.serverId)
    }

    private fun signedIn(): Boolean = _serverConfig.value.let { !it.isSandboxMode && it.deviceToken.isNotBlank() }

    /** 换 Wi-Fi、切到移动网络、断网恢复时重新选路，不用等用户手动测速。 */
    private fun watchNetwork() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = checkRoute(delayMs = NETWORK_SETTLE_MS)
                override fun onLost(network: Network) = checkRoute(delayMs = NETWORK_SETTLE_MS)
            })
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) checkRoute()
    }

    /** 重新选路。之前离线、现在连上了就补一次同步；在前台仍连不上时隔一会儿再试。 */
    @Synchronized
    private fun checkRoute(delayMs: Long = 0L, syncAfter: Boolean = false) {
        if (!signedIn()) return
        routeJob?.cancel()
        routeJob = appScope.launch {
            delay(delayMs)
            while (signedIn()) {
                val wasOffline = _routeStatus.value.kind == RouteKind.Offline
                probeRoute()
                if (_routeStatus.value.kind != RouteKind.Offline) {
                    if (!confirmIdentity()) {
                        if (!foreground) return@launch
                        delay(RETRY_MS)
                        continue
                    }
                    // 同步不跟着选路任务一起取消，否则网络一抖动曲库就同步不完
                    if (wasOffline || syncAfter) appScope.launch { networkRepository.syncLibrary() }
                    return@launch
                }
                if (_currentMe.value.userId == 0L) _identityError.value = true
                if (!foreground) return@launch
                delay(RETRY_MS)
            }
        }
    }

    private fun onTokenRejected(token: String) {
        // 多个请求会同时收到拒绝，只处理第一个；期间已经重新登录的也不能误退
        synchronized(this) {
            val cfg = _serverConfig.value
            if (cfg.isSandboxMode || cfg.deviceToken != token) return
            _signInNotice.value = "这台设备已被移除，请重新登录"
            updateServerConfig(cfg.copy(deviceToken = "", deviceId = ""))
        }
    }

    /** 退出登录：通知服务端作废令牌（连不上也照样退），地址留着，下次只填密码。 */
    fun signOut() {
        val cfg = _serverConfig.value
        val base = activeBaseUrl()
        _signInNotice.value = null
        updateServerConfig(cfg.copy(deviceToken = "", deviceId = "", isSandboxMode = false))
        if (cfg.deviceToken.isNotBlank() && base.isNotBlank()) appScope.launch { apiService.logout(base, cfg.deviceToken) }
    }

    /** 实时检测当前是否处于 Wi-Fi / 有线局域网（供 RouteSelector 决定是否探测局域网地址）。 */
    fun isOnWifi(): Boolean {
        return runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(false)
    }

    /** 获取当前生效的基地址：优先使用 RouteSelector 选出的可达地址，否则按当前网络类型选择。 */
    fun activeBaseUrl(): String {
        val cfg = _serverConfig.value
        if (cfg.isSandboxMode) return ""
        val route = _routeStatus.value
        if ((route.kind == RouteKind.Lan || route.kind == RouteKind.Wan) && route.activeUrl.startsWith("http")) {
            return route.activeUrl.trimEnd('/')
        }
        val preferred = if (isOnWifi()) {
            cfg.lanUrl.ifBlank { cfg.wanUrl }
        } else {
            cfg.wanUrl.ifBlank { cfg.lanUrl }
        }
        return preferred.trim().trimEnd('/')
    }

    fun setThemePreset(preset: ThemePreset, keepSystemModeIfMatched: Boolean = false, systemDark: Boolean = false) {
        _themePreset.value = preset
        preferences.saveThemePreset(preset)
        if (preset.isDark) {
            _darkPreset.value = preset
            preferences.saveDarkPreset(preset)
        } else {
            _lightPreset.value = preset
            preferences.saveLightPreset(preset)
        }
        val staysSystem = keepSystemModeIfMatched && _themeMode.value == "system" && (preset.isDark == systemDark)
        if (!staysSystem) {
            val nextMode = if (preset.isDark) "dark" else "light"
            _themeMode.value = nextMode
            preferences.saveThemeMode(nextMode)
        }
    }

    fun setThemeMode(mode: String, systemDark: Boolean = false) {
        val clean = if (mode in setOf("system", "light", "dark")) mode else "system"
        _themeMode.value = clean
        preferences.saveThemeMode(clean)
        val resolved = resolveThemePreset(systemDark)
        _themePreset.value = resolved
        preferences.saveThemePreset(resolved)
    }

    fun resolveThemePreset(systemDark: Boolean): ThemePreset = when (_themeMode.value) {
        "light" -> _lightPreset.value
        "dark" -> _darkPreset.value
        else -> if (systemDark) _darkPreset.value else _lightPreset.value
    }

    fun setPerformanceTier(tier: PerformanceTier) {
        _performanceTier.value = tier
        preferences.savePerformanceTier(tier)
    }

    @Synchronized
    fun updateServerConfig(config: ServerConfig) {
        val prev = _serverConfig.value
        val modeChanged = prev.isSandboxMode != config.isSandboxMode
        // 只改地址不算换服务端：选路时会核对 server_id，对不上的地址不会用
        val accountChanged = prev.serverId != config.serverId || prev.deviceToken != config.deviceToken
        val addressChanged = prev.lanUrl != config.lanUrl || prev.wanUrl != config.wanUrl
        if (accountChanged || modeChanged) {
            networkRepository.setHomeControlAllowed(false)
            playbackController.listening.detach()
            _currentMe.value = if (config.isSandboxMode) ClientMeInfo() else ClientMeInfo.Unconfirmed
            _identityError.value = false
            if (prev.deviceToken.isNotBlank()) consumeExperience()
        }
        _serverConfig.value = config
        preferences.saveServerConfig(config)
        preferences.saveWifiOnlyLossless(config.wifiOnlyLosslessDownload)
        audioCacheManager.setLimitMb(config.cacheLimitMb)
        if (config.deviceToken.isNotBlank() && prev.deviceToken != config.deviceToken) _signInNotice.value = null

        if (accountChanged) networkRepository.clearLocalMirrorAndCaches()
        if (accountChanged) nativeUpdates.resetConnection()
        if (!modeChanged && !accountChanged && !addressChanged) refreshCurrentMe()
        if (prev.serverId.isNotBlank() && config.serverId.isNotBlank() && prev.serverId != config.serverId) {
            audioCacheManager.clearAll()
        }
        if (modeChanged || accountChanged) {
            playbackController.stopAndClear()
            if (config.isSandboxMode) playbackStore.setQueue(sandboxRepository.library.value.tracks, autoPlay = false)
        }
        if (modeChanged || accountChanged || addressChanged) {
            _routeStatus.value = idleRoute(config)
            checkRoute(syncAfter = modeChanged || accountChanged)
        }
    }

    suspend fun probeRoute(isOnWifi: Boolean = isOnWifi()) {
        val before = _serverConfig.value
        val previousKind = _routeStatus.value.kind
        val (status, quality) = routeSelector.selectRoute(before, isOnWifi)
        val now = _serverConfig.value
        // 探测途中换了服务端或退出了登录，这次的结果作废
        if (now.serverId != before.serverId || now.lanUrl != before.lanUrl || now.wanUrl != before.wanUrl || now.isSandboxMode != before.isSandboxMode) return
        _routeStatus.value = status
        if (status.kind == RouteKind.Lan || status.kind == RouteKind.Wan) {
            nativeUpdates.checkProtocol(status.minClientProtocol)
            nativeUpdates.refresh()
        }
        // 链路或网络类型变化时更新下一首生效的音质，不打断正在播放的歌曲；离线时不降档
        val nextQuality = if (!isOnWifi && status.kind == RouteKind.Lan) before.wanQuality else quality
        if (status.kind != RouteKind.Offline && (status.kind != previousKind || playbackStore.state.value.qualityTier != nextQuality)) {
            playbackStore.setQualityTier(nextQuality, applyImmediately = false)
        }
        if (status.kind == RouteKind.Lan || status.kind == RouteKind.Wan) playbackController.resumeAfterRoute()
        else if (status.kind == RouteKind.Offline) playbackController.routeStillLost()
    }

    /** 判断当前是否同时配置了在家和在外两条线路。 */
    fun hasBothRoutes(): Boolean = _serverConfig.value.let { it.lanUrl.isNotBlank() && it.wanUrl.isNotBlank() && it.lanUrl != it.wanUrl }

    /** 判断当前是否应使用「在外」音质（走移动流量、当前连在外线路，或仅配了在外地址）。 */
    fun isAwayQualityContext(): Boolean {
        val cfg = _serverConfig.value
        if (cfg.isSandboxMode) return false
        if (cfg.lanUrl.isBlank() && cfg.wanUrl.isNotBlank()) return true
        if (_routeStatus.value.kind == RouteKind.Wan) return true
        return !isOnWifi()
    }

    /** 播放页手动切换音质：立刻生效并记到当前线路，换网后不会被默认档覆盖。 */
    fun setCurrentRouteQuality(tier: QualityTier, applyImmediately: Boolean = true) {
        val cfg = _serverConfig.value
        val updated = if (isAwayQualityContext()) {
            cfg.copy(wanQuality = tier)
        } else {
            cfg.copy(lanQuality = tier)
        }
        _serverConfig.value = updated
        preferences.saveServerConfig(updated)
        playbackStore.setQualityTier(tier, applyImmediately = applyImmediately)
    }

    /** 设置页修改「在家」音质（不打断当前播放，下一首生效）。 */
    fun setHomeQuality(tier: QualityTier) {
        val updated = _serverConfig.value.copy(lanQuality = tier)
        _serverConfig.value = updated
        preferences.saveServerConfig(updated)
        if (!isAwayQualityContext()) {
            playbackStore.setQualityTier(tier, applyImmediately = false)
        }
    }

    /** 设置页修改「在外」音质（不打断当前播放，下一首生效）。 */
    fun setAwayQuality(tier: QualityTier) {
        val updated = _serverConfig.value.copy(wanQuality = tier)
        _serverConfig.value = updated
        preferences.saveServerConfig(updated)
        if (isAwayQualityContext()) {
            playbackStore.setQualityTier(tier, applyImmediately = false)
        }
    }

    /** 接收服务端下发的在家/在外地址，落盘后向服务端回报本机存的在外地址。 */
    internal fun syncServerNetworkUrls(homeUrl: String, awayUrl: String, awayRemoved: List<String>) {
        val cfg = _serverConfig.value
        if (cfg.isSandboxMode || cfg.deviceToken.isBlank()) return
        saveUrls(cfg, mergeServerUrls(cfg, homeUrl, awayUrl, awayRemoved))
        val home = homeUrl.trim().trimEnd('/')
        appScope.launch {
            // 本机已有在家地址时，新的确实连得上才换，免得把能用的换成连不上的
            val cur = _serverConfig.value
            if (home.isNotBlank() && home != cur.lanUrl.trimEnd('/') && routeSelector.reaches(home, cur.serverId)) {
                saveUrls(cur, cur.copy(lanUrl = home))
            }
            val base = activeBaseUrl()
            if (base.isNotBlank()) apiService.ackNetworkSync(base, cfg.deviceToken, _serverConfig.value.wanUrl)
        }
    }

    @Synchronized
    private fun saveUrls(from: ServerConfig, to: ServerConfig) {
        if (_serverConfig.value != from || from == to) return
        _serverConfig.value = to
        preferences.saveServerConfig(to)
        // 正在用的地址已经不在了，重新选路；还在的话不打断
        val active = _routeStatus.value.activeUrl
        if (active != to.lanUrl.trimEnd('/') && active != to.wanUrl.trimEnd('/')) checkRoute()
    }

    /** 走在外线路且连着 Wi-Fi 或网线时，换歌顺便试一下在家地址，通了才重新选路。 */
    private fun tryHomeOnTrackChange() {
        val cfg = _serverConfig.value
        if (!signedIn() || _routeStatus.value.kind != RouteKind.Wan || cfg.lanUrl.isBlank() || !isOnWifi()) return
        appScope.launch { if (routeSelector.reaches(cfg.lanUrl, cfg.serverId)) checkRoute() }
    }

    private companion object {
        const val NETWORK_SETTLE_MS = 800L
        const val RETRY_MS = 15_000L
    }
}
