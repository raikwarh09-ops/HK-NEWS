package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import java.io.File
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.NewsAudioEffects
import com.example.ui.components.NewsAnimationTheme
import com.example.util.GalleryMediaSaver
import com.example.util.NewsVideoCompositor
import com.example.data.db.AppDatabase
import com.example.data.model.BreakingNewsItem
import com.example.data.model.BreakingNewsManager
import com.example.data.model.HindiHeadlineTemplate
import com.example.data.model.HindiTeleprompterPreset
import com.example.data.model.NewsProject
import com.example.data.repository.NewsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BackgroundSource {
    VIRTUAL_STUDIO,
    CAMERA,
    GALLERY_MEDIA
}

class NewsStudioViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val MAX_VIDEO_DURATION_MS = 7_200_000L // 2 hours
        const val MAX_RECORDING_SECONDS = 7200 // 2 hours
    }

    private val repository: NewsRepository

    init {
        val dao = AppDatabase.getDatabase(application).newsProjectDao()
        repository = NewsRepository(dao)
    }

    val savedProjects: StateFlow<List<NewsProject>> = repository.allProjects
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val headlineTemplates: List<HindiHeadlineTemplate> = repository.getHeadlineTemplates()
    val teleprompterPresets: List<HindiTeleprompterPreset> = repository.getTeleprompterPresets()

    private val _currentProject = MutableStateFlow(
        NewsProject(
            title = "मुख्य बुलेटिन",
            category = "ब्रेकिंग न्यूज़",
            headline = "बड़ा प्रशासनिक फेरबदल: वरिष्ठ अधिकारियों के तबादले",
            subHeadline = "शासन ने तत्काल प्रभाव से जारी किए आदेश, नए दायित्व सौंपे",
            tickerText = "हर खबर H.K NEWS: नरसिंहपुर समाचार • प्रशासनिक स्तर पर फेरबदल • कई अधिकारियों को नई जिम्मेदारियां • निष्पक्ष व सटीक समाचार सबसे पहले",
            reporterName = "राजेश शर्मा",
            reporterRole = "विशेष संवाददाता",
            location = "नरसिंहपुर",
            channelName = "हर खबर H.K NEWS",
            channelTagline = "नरसिंहपुर समाचार • सच की आवाज़",
            themeColorHex = "#C62828",
            logoType = "HK_NEWS",
            logoPosition = "TOP_RIGHT",
            logoScale = 1.0f,
            logoOpacity = 0.95f,
            activeFilter = "NONE",
            activeVfx = "NONE",
            videoSpeed = 1.0f,
            videoVolume = 1.0f,
            layoutMode = "FULLSCREEN",
            activeStickers = "LIVE,EXCLUSIVE",
            teleprompterText = "नमस्कार! आप देख रहे हैं हर खबर - H.K NEWS नरसिंहपुर समाचार। मैं हूँ आपका संवाददाता। आज की सबसे बड़ी हलचल और ताज़ा जानकारी के साथ बुलेटिन की शुरुआत करते हैं। जिले भर की तमाम बड़ी ख़बरें सबसे पहले आप तक...",
            aspectPreset = "16:9"
        )
    )
    val currentProject: StateFlow<NewsProject> = _currentProject.asStateFlow()

    private val _backgroundSource = MutableStateFlow(BackgroundSource.VIRTUAL_STUDIO)
    val backgroundSource: StateFlow<BackgroundSource> = _backgroundSource.asStateFlow()

    private val _customMediaUri = MutableStateFlow<Uri?>(null)
    val customMediaUri: StateFlow<Uri?> = _customMediaUri.asStateFlow()

    private val _secondaryMediaUri = MutableStateFlow<Uri?>(null)
    val secondaryMediaUri: StateFlow<Uri?> = _secondaryMediaUri.asStateFlow()

    private val _isFrontCamera = MutableStateFlow(true)
    val isFrontCamera: StateFlow<Boolean> = _isFrontCamera.asStateFlow()

    private val _isTorchEnabled = MutableStateFlow(false)
    val isTorchEnabled: StateFlow<Boolean> = _isTorchEnabled.asStateFlow()

    private val _isTeleprompterActive = MutableStateFlow(false)
    val isTeleprompterActive: StateFlow<Boolean> = _isTeleprompterActive.asStateFlow()

    private val _teleprompterSpeed = MutableStateFlow(1.0f)
    val teleprompterSpeed: StateFlow<Float> = _teleprompterSpeed.asStateFlow()

    private val _teleprompterFontSize = MutableStateFlow(18f)
    val teleprompterFontSize: StateFlow<Float> = _teleprompterFontSize.asStateFlow()

    private val _isBreakingFlashActive = MutableStateFlow(false)
    val isBreakingFlashActive: StateFlow<Boolean> = _isBreakingFlashActive.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordingSeconds = MutableStateFlow(0)
    val recordingSeconds: StateFlow<Int> = _recordingSeconds.asStateFlow()

    private val _exportProgress = MutableStateFlow<Float?>(null)
    val exportProgress: StateFlow<Float?> = _exportProgress.asStateFlow()

    private val _userMessage = MutableStateFlow<String?>(null)
    val userMessage: StateFlow<String?> = _userMessage.asStateFlow()

    private val _isVideoPlaying = MutableStateFlow(true)
    val isVideoPlaying: StateFlow<Boolean> = _isVideoPlaying.asStateFlow()

    private val _selectedAnimationTheme = MutableStateFlow(NewsAnimationTheme.GLOBE_SPIN)
    val selectedAnimationTheme: StateFlow<NewsAnimationTheme> = _selectedAnimationTheme.asStateFlow()

    private val _savedGalleryUri = MutableStateFlow<Uri?>(null)
    val savedGalleryUri: StateFlow<Uri?> = _savedGalleryUri.asStateFlow()

    private val _isSavingToGallery = MutableStateFlow(false)
    val isSavingToGallery: StateFlow<Boolean> = _isSavingToGallery.asStateFlow()

    // ================= KINEMASTER EDITING SUITE STATE =================
    private val _timelinePositionMs = MutableStateFlow(0L)
    val timelinePositionMs: StateFlow<Long> = _timelinePositionMs.asStateFlow()

    private val _timelineDurationMs = MutableStateFlow(10000L)
    val timelineDurationMs: StateFlow<Long> = _timelineDurationMs.asStateFlow()

    private val _selectedTrack = MutableStateFlow("MAIN_VIDEO")
    val selectedTrack: StateFlow<String> = _selectedTrack.asStateFlow()

    private val _isKinemasterInspectorOpen = MutableStateFlow(false)
    val isKinemasterInspectorOpen: StateFlow<Boolean> = _isKinemasterInspectorOpen.asStateFlow()

    private val _kinemasterInspectorTab = MutableStateFlow(0)
    val kinemasterInspectorTab: StateFlow<Int> = _kinemasterInspectorTab.asStateFlow()

    private val _isVoiceRecording = MutableStateFlow(false)
    val isVoiceRecording: StateFlow<Boolean> = _isVoiceRecording.asStateFlow()

    private var voiceRecorder: MediaRecorder? = null
    private var voiceOutputFile: File? = null
    private var gallerySaveJob: Job? = null

    private val _splitPointRatio = MutableStateFlow<Float?>(null)
    val splitPointRatio: StateFlow<Float?> = _splitPointRatio.asStateFlow()

    private val _seekRequestEvent = MutableStateFlow<Pair<Long, Long>?>(null)
    val seekRequestEvent: StateFlow<Pair<Long, Long>?> = _seekRequestEvent.asStateFlow()

    private val _isTimelineExpanded = MutableStateFlow(false)
    val isTimelineExpanded: StateFlow<Boolean> = _isTimelineExpanded.asStateFlow()

    // ================= VN VIDEO EDITOR SUITE STATE =================
    private val _isVnPanelOpen = MutableStateFlow(true)
    val isVnPanelOpen: StateFlow<Boolean> = _isVnPanelOpen.asStateFlow()

    private val _vnActiveToolTab = MutableStateFlow(0)
    val vnActiveToolTab: StateFlow<Int> = _vnActiveToolTab.asStateFlow()

    private val undoStack = mutableListOf<NewsProject>()
    private val redoStack = mutableListOf<NewsProject>()

    init {
        viewModelScope.launch {
            while (true) {
                delay(100)
                val isGalleryVideo = _backgroundSource.value == BackgroundSource.GALLERY_MEDIA && _customMediaUri.value != null
                if (_isVideoPlaying.value && !_currentProject.value.vnFreezeFrameActive && !isGalleryVideo) {
                    _timelinePositionMs.update { current ->
                        val speed = _currentProject.value.videoSpeed
                        val dur = _timelineDurationMs.value.coerceAtLeast(1000L)
                        val trimStartMs = (dur * _currentProject.value.videoTrimStart).toLong()
                        val trimEndMs = (dur * _currentProject.value.videoTrimEnd).toLong().coerceAtLeast(trimStartMs + 200L)
                        val next = current + (100 * speed).toLong()
                        if (next >= trimEndMs || next < trimStartMs) trimStartMs else next
                    }
                }
            }
        }
    }

    fun syncPlaybackFromPlayer(positionMs: Long, durationMs: Long) {
        if (durationMs > 0L && kotlin.math.abs(_timelineDurationMs.value - durationMs) > 200L) {
            val clampedDur = durationMs.coerceIn(1000L, MAX_VIDEO_DURATION_MS)
            _timelineDurationMs.value = clampedDur
            _currentProject.update { it.copy(videoTotalDurationMs = clampedDur) }
        }
        val maxDur = _timelineDurationMs.value.coerceAtLeast(1000L)
        _timelinePositionMs.value = positionMs.coerceIn(0L, maxDur)
    }

    fun seekTimelineTo(posMs: Long) {
        val clamped = posMs.coerceIn(0L, _timelineDurationMs.value.coerceAtLeast(1000L))
        _timelinePositionMs.value = clamped
        _seekRequestEvent.value = System.nanoTime() to clamped
    }

    fun trimTimelineLeft() {
        val dur = _timelineDurationMs.value.coerceAtLeast(1000L)
        val maxAllowed = (_currentProject.value.videoTrimEnd - 0.03f).coerceIn(0f, 0.96f)
        val curRatio = (_timelinePositionMs.value.toFloat() / dur).coerceIn(0f, maxAllowed)
        pushUndoState()
        _currentProject.update { it.copy(videoTrimStart = curRatio) }
        _userMessage.value = "✂️ बाईं तरफ से क्लिप ट्रिम की गई (Start: ${(curRatio * 100).toInt()}%)"
    }

    fun trimTimelineRight() {
        val dur = _timelineDurationMs.value.coerceAtLeast(1000L)
        val minAllowed = (_currentProject.value.videoTrimStart + 0.03f).coerceIn(0.04f, 1f)
        val curRatio = (_timelinePositionMs.value.toFloat() / dur).coerceIn(minAllowed, 1f)
        pushUndoState()
        _currentProject.update { it.copy(videoTrimEnd = curRatio) }
        _userMessage.value = "✂️ दाईं तरफ से क्लिप ट्रिम की गई (End: ${(curRatio * 100).toInt()}%)"
    }

    fun splitTimelineAtPlayhead() {
        val dur = _timelineDurationMs.value.coerceAtLeast(1000L)
        val minSplit = (_currentProject.value.videoTrimStart + 0.04f).coerceIn(0.05f, 0.90f)
        val maxSplit = (_currentProject.value.videoTrimEnd - 0.04f).coerceIn(minSplit + 0.01f, 0.95f)
        val curRatio = (_timelinePositionMs.value.toFloat() / dur).coerceIn(minSplit, maxSplit)
        pushUndoState()
        _splitPointRatio.value = curRatio
        if (_currentProject.value.activeTransition == "NONE") {
            _currentProject.update { it.copy(activeTransition = "3D_NEWS_FLIP") }
        }
        _userMessage.value = "✂️ क्लिप ${(curRatio * 100).toInt()}% पर 2 हिस्सों में स्प्लिट व कट-ट्रांज़िशन सेट हुई!"
        NewsAudioEffects.playBreakingAlert()
    }

    fun clearSplitPoint() {
        _splitPointRatio.value = null
        _userMessage.value = "✂️ स्प्लिट कट मार्क हटाया गया"
    }

    fun updateChromaKey(enabled: Boolean, color: String, similarity: Float) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                chromaKeyEnabled = enabled,
                chromaKeyColor = color,
                chromaKeySimilarity = similarity
            )
        }
        _userMessage.value = if (enabled) "🟩 क्रोमा की सक्रिय: $color बैकग्राउंड हटाया गया" else "क्रोमा की बंद"
    }

    fun updateVoiceChanger(effect: String) {
        pushUndoState()
        val suggestedPitch = NewsAudioEffects.resolveDefaultPitch(effect)
        _currentProject.update {
            it.copy(
                voiceChangerEffect = effect,
                audioPitch = suggestedPitch
            )
        }
        _userMessage.value = when {
            effect == "NORMAL" -> "🎙️ सामान्य (Normal) आवाज़ सक्रिय"
            effect.startsWith("CHATGPT_") -> "🤖 $effect वॉइस इफ़ेक्ट चालू! (${(suggestedPitch * 100).toInt()}% पिच)"
            else -> "🎙️ वॉइस इफ़ेक्ट चालू: $effect (${(suggestedPitch * 100).toInt()}% पिच)"
        }
    }

    fun updateVoicePitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 1.8f)
        _currentProject.update { it.copy(audioPitch = clamped) }
    }

    fun updateTransition(transition: String) {
        pushUndoState()
        _currentProject.update { it.copy(activeTransition = transition) }
        _userMessage.value = "🎞️ 3D ट्रांज़िशन लागू: $transition"
    }

    fun updateAnimation(inAnim: String, outAnim: String) {
        pushUndoState()
        _currentProject.update { it.copy(inAnimation = inAnim, outAnimation = outAnim) }
        _userMessage.value = "✨ एनिमेशन स्टाइल सेट: $inAnim"
    }

    fun setSelectedTrack(track: String) {
        _selectedTrack.value = track
        when (track) {
            "AUDIO" -> {
                _kinemasterInspectorTab.value = 3
                _isKinemasterInspectorOpen.value = true
            }
            "LAYER_OVERLAY" -> {
                _kinemasterInspectorTab.value = 6
                _isKinemasterInspectorOpen.value = true
            }
            "HANDWRITING" -> {
                _kinemasterInspectorTab.value = 9
                _isKinemasterInspectorOpen.value = true
            }
            "MAIN_VIDEO" -> {
                _kinemasterInspectorTab.value = 0
                _isKinemasterInspectorOpen.value = true
            }
            else -> {
                _isKinemasterInspectorOpen.value = false
            }
        }
    }

    fun setKinemasterInspectorOpen(open: Boolean) {
        _isKinemasterInspectorOpen.value = open
    }

    fun openKinemasterToolTab(tabIndex: Int) {
        _kinemasterInspectorTab.value = tabIndex
        _isKinemasterInspectorOpen.value = true
    }

    fun toggleAudioFade(fadeIn: Boolean?, fadeOut: Boolean?) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                audioFadeIn = fadeIn ?: it.audioFadeIn,
                audioFadeOut = fadeOut ?: it.audioFadeOut
            )
        }
        _userMessage.value = "🎵 ऑडियो फेड सेटिंग्स अपडेट की गईं"
    }

    fun toggleTimelineExpanded() {
        _isTimelineExpanded.value = !_isTimelineExpanded.value
    }

    // ================= VN VIDEO EDITOR ACTIONS =================
    fun openVnToolTab(tabIndex: Int) {
        _vnActiveToolTab.value = tabIndex
        _isVnPanelOpen.value = true
    }

    fun closeVnPanel() {
        _isVnPanelOpen.value = false
    }

    fun updateVnSpeedCurve(curve: String) {
        pushUndoState()
        _currentProject.update { it.copy(vnSpeedCurve = curve) }
        _userMessage.value = if (curve == "NONE") "⚡ VN कर्व स्पीड रीसेट (Normal)" else "⚡ VN स्पीड कर्व लागू: $curve"
    }

    fun rotateVnVideo90() {
        pushUndoState()
        _currentProject.update {
            val next = (it.vnRotationDegrees + 90f) % 360f
            it.copy(vnRotationDegrees = next)
        }
        _userMessage.value = "🔄 वीडियो रोटेट: ${_currentProject.value.vnRotationDegrees.toInt()}°"
    }

    fun toggleVnMirrorHorizontal() {
        pushUndoState()
        _currentProject.update { it.copy(vnMirrorHorizontal = !it.vnMirrorHorizontal) }
        _userMessage.value = if (_currentProject.value.vnMirrorHorizontal) "🪞 हॉरिज़ॉन्टल मिरर फ्लिप चालू" else "मिरर फ्लिप बंद"
    }

    fun toggleVnFlipVertical() {
        pushUndoState()
        _currentProject.update { it.copy(vnFlipVertical = !it.vnFlipVertical) }
        _userMessage.value = if (_currentProject.value.vnFlipVertical) "↕️ वर्टिकल फ्लिप चालू" else "वर्टिकल फ्लिप बंद"
    }

    fun updateVnBackgroundAndBorder(
        bgStyle: String? = null,
        borderWidthDp: Float? = null,
        borderColorHex: String? = null
    ) {
        _currentProject.update {
            it.copy(
                vnBackgroundStyle = bgStyle ?: it.vnBackgroundStyle,
                vnBorderWidthDp = borderWidthDp?.coerceIn(0f, 16f) ?: it.vnBorderWidthDp,
                vnBorderColorHex = borderColorHex ?: it.vnBorderColorHex
            )
        }
    }

    fun updateVnAdjustments(
        saturation: Float? = null,
        warmth: Float? = null,
        vignette: Float? = null,
        sharpen: Float? = null
    ) {
        _currentProject.update {
            it.copy(
                vnSaturation = saturation?.coerceIn(0f, 2f) ?: it.vnSaturation,
                vnWarmth = warmth?.coerceIn(-0.5f, 0.5f) ?: it.vnWarmth,
                vnVignette = vignette?.coerceIn(0f, 1f) ?: it.vnVignette,
                vnSharpen = sharpen?.coerceIn(0f, 1f) ?: it.vnSharpen
            )
        }
    }

    fun updateVnMotionFx(fx: String) {
        pushUndoState()
        _currentProject.update { it.copy(vnMotionFx = fx) }
        _userMessage.value = if (fx == "NONE") "VN मोशन FX बंद" else "🎞️ VN मोशन FX सक्रिय: $fx"
    }

    fun updateVnMaskAndOpacity(maskType: String? = null, opacity: Float? = null) {
        _currentProject.update {
            it.copy(
                vnMaskType = maskType ?: it.vnMaskType,
                vnVideoOpacity = opacity?.coerceIn(0.2f, 1.0f) ?: it.vnVideoOpacity
            )
        }
    }

    fun toggleVnFreezeFrame() {
        pushUndoState()
        val next = !_currentProject.value.vnFreezeFrameActive
        _currentProject.update { it.copy(vnFreezeFrameActive = next) }
        _isVideoPlaying.value = !next
        _userMessage.value = if (next) "🧊 फ़्रीज़ फ़्रेम (Freeze Frame) सक्रिय!" else "▶ फ़्रीज़ फ़्रेम हटाया गया"
    }

    fun toggleVnReversePlayback() {
        pushUndoState()
        val next = !_currentProject.value.vnReversePlayback
        _currentProject.update { it.copy(vnReversePlayback = next) }
        _userMessage.value = if (next) "⏪ रिवर्स वीडियो मोड चालू (Reverse)" else "⏩ सामान्य प्लेबैक मोड"
    }

    fun updateVnSubtitleAndBeat(
        subtitleText: String? = null,
        subtitleStyle: String? = null,
        beatMarkersEnabled: Boolean? = null
    ) {
        _currentProject.update {
            it.copy(
                vnSubtitleText = subtitleText ?: it.vnSubtitleText,
                vnSubtitleStyle = subtitleStyle ?: it.vnSubtitleStyle,
                vnBeatMarkersEnabled = beatMarkersEnabled ?: it.vnBeatMarkersEnabled
            )
        }
    }

    fun updateAnimationFilter(animFilter: String) {
        pushUndoState()
        _currentProject.update { it.copy(activeAnimationFilter = animFilter) }
        _userMessage.value = if (animFilter == "NONE") {
            "✨ एनिमेशन फ़िल्टर बंद"
        } else {
            "✨ एनिमेशन फ़िल्टर लागू: $animFilter"
        }
    }

    fun updateVideoCrop(
        preset: String? = null,
        zoom: Float? = null,
        panX: Float? = null,
        panY: Float? = null,
        left: Float? = null,
        top: Float? = null,
        right: Float? = null,
        bottom: Float? = null
    ) {
        _currentProject.update { current ->
            val nextPreset = preset ?: current.videoCropPreset
            current.copy(
                videoCropPreset = nextPreset,
                videoCropZoom = (zoom ?: current.videoCropZoom).coerceIn(1.0f, 3.0f),
                videoCropPanX = (panX ?: current.videoCropPanX).coerceIn(-1.0f, 1.0f),
                videoCropPanY = (panY ?: current.videoCropPanY).coerceIn(-1.0f, 1.0f),
                videoCropLeft = (left ?: current.videoCropLeft).coerceIn(0.0f, 0.4f),
                videoCropTop = (top ?: current.videoCropTop).coerceIn(0.0f, 0.4f),
                videoCropRight = (right ?: current.videoCropRight).coerceIn(0.0f, 0.4f),
                videoCropBottom = (bottom ?: current.videoCropBottom).coerceIn(0.0f, 0.4f)
            )
        }
    }

    fun resetVideoCrop() {
        pushUndoState()
        _currentProject.update {
            it.copy(
                videoCropPreset = "FULL",
                videoCropZoom = 1.0f,
                videoCropPanX = 0.0f,
                videoCropPanY = 0.0f,
                videoCropLeft = 0.0f,
                videoCropTop = 0.0f,
                videoCropRight = 0.0f,
                videoCropBottom = 0.0f
            )
        }
        _userMessage.value = "✂️ वीडियो क्रॉप रीसेट हो गया (Full Frame)"
    }

    fun resetVnTools() {
        pushUndoState()
        _splitPointRatio.value = null
        _currentProject.update {
            it.copy(
                vnSpeedCurve = "NONE",
                vnRotationDegrees = 0f,
                vnMirrorHorizontal = false,
                vnFlipVertical = false,
                vnBackgroundStyle = "BLACK",
                vnBorderWidthDp = 0f,
                vnSaturation = 1.0f,
                vnWarmth = 0.0f,
                vnVignette = 0.0f,
                vnSharpen = 0.0f,
                vnMotionFx = "NONE",
                vnMaskType = "NONE",
                vnVideoOpacity = 1.0f,
                vnFreezeFrameActive = false,
                vnReversePlayback = false,
                vnSubtitleText = "",
                vnBeatMarkersEnabled = false,
                activeAnimationFilter = "NONE",
                videoCropPreset = "FULL",
                videoCropZoom = 1.0f,
                videoCropPanX = 0.0f,
                videoCropPanY = 0.0f,
                videoCropLeft = 0.0f,
                videoCropTop = 0.0f,
                videoCropRight = 0.0f,
                videoCropBottom = 0.0f
            )
        }
        _userMessage.value = "🔄 सभी VN वीडियो एडिटर टूल्स रीसेट हो गए!"
    }

    fun toggleVoiceRecording(context: Context) {
        if (!_isVoiceRecording.value) {
            try {
                val outFile = File(context.cacheDir, "hk_voiceover_${System.currentTimeMillis()}.m4a")
                val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(context)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setOutputFile(outFile.absolutePath)
                recorder.prepare()
                recorder.start()
                voiceRecorder = recorder
                voiceOutputFile = outFile
                _isVoiceRecording.value = true
                _userMessage.value = "🎙️ वॉइसओवर रिकॉर्डिंग शुरू... बोलें!"
                NewsAudioEffects.playMicChime()
            } catch (e: Exception) {
                try {
                    voiceRecorder?.release()
                } catch (_: Exception) {}
                voiceRecorder = null
                _isVoiceRecording.value = false
                _userMessage.value = "🎙️ माइक अनुमति दें या ऑडियो रिकॉर्डर जाँचें"
            }
        } else {
            try {
                voiceRecorder?.stop()
            } catch (_: Exception) {}
            try {
                voiceRecorder?.release()
            } catch (_: Exception) {}
            voiceRecorder = null
            _isVoiceRecording.value = false
            val savedFile = voiceOutputFile
            if (savedFile != null && savedFile.exists() && savedFile.length() > 0L) {
                val uriStr = Uri.fromFile(savedFile).toString()
                pushUndoState()
                _currentProject.update {
                    it.copy(
                        voiceLayerUri = uriStr,
                        voiceLayerVolume = if (it.voiceLayerVolume <= 0.05f) 1.0f else it.voiceLayerVolume
                    )
                }
                _selectedTrack.value = "VOICE_LAYER"
                _userMessage.value = "✅ वॉइसओवर रिकॉर्ड होकर वॉइस लेयर में जुड़ गया!"
            } else {
                _selectedTrack.value = "AUDIO"
                _userMessage.value = "🎙️ रिकॉर्डिंग सेव नहीं हो सकी, कृपया दोबारा प्रयास करें।"
            }
            NewsAudioEffects.playTickerBeep()
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            if (_isVoiceRecording.value) {
                voiceRecorder?.stop()
            }
        } catch (_: Exception) {}
        try {
            voiceRecorder?.release()
        } catch (_: Exception) {}
        voiceRecorder = null
        _isVoiceRecording.value = false
    }

    fun captureFrame(context: Context) {
        viewModelScope.launch {
            _userMessage.value = "📸 स्क्रीनशॉट कैप्चर हो रहा है..."
            val uri = GalleryMediaSaver.saveNewsFrameToGallery(context, _currentProject.value)
            if (uri != null) {
                _savedGalleryUri.value = uri
                _userMessage.value = "📸 काइनमास्टर कैप्चर फ्रेम गैलरी में सेव हो गया!"
            }
        }
    }

    private fun pushUndoState() {
        undoStack.add(_currentProject.value)
        if (undoStack.size > 20) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun undoAction() {
        if (undoStack.isNotEmpty()) {
            val last = undoStack.removeAt(undoStack.size - 1)
            redoStack.add(_currentProject.value)
            _currentProject.value = last
            _userMessage.value = "↩️ पिछला बदलाव वापस (Undo) किया गया"
        } else {
            _userMessage.value = "वापस करने के लिए कुछ नहीं है।"
        }
    }

    fun updatePanZoom(startScale: Float, endScale: Float, locked: Boolean) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                panZoomStartScale = startScale,
                panZoomEndScale = endScale,
                panZoomLocked = locked
            )
        }
        _userMessage.value = if (locked) "🔍 पैन और ज़ूम लॉक: ${(startScale * 100).toInt()}%" else "🔍 पैन और ज़ूम: ${(startScale * 100).toInt()}% -> ${(endScale * 100).toInt()}%"
    }

    fun updateAudioMixer(volumeBoost: Float, pitch: Float, ducking: Boolean) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                audioVolumeBoost = volumeBoost,
                audioPitch = pitch,
                audioAutoDucking = ducking
            )
        }
        _userMessage.value = "🔊 ऑडियो मिक्सर: ${(volumeBoost * 100).toInt()}% वॉल्यूम"
    }

    fun updateExportSettings(resolution: String, fps: Int) {
        _currentProject.update {
            it.copy(
                exportResolution = resolution,
                exportFps = fps
            )
        }
        _userMessage.value = "📐 एक्सपोर्ट सेटिंग्स: $resolution @ ${fps}FPS"
    }

    fun duplicateCurrentLayer() {
        pushUndoState()
        when (_selectedTrack.value) {
            "LAYER_OVERLAY" -> {
                _currentProject.update {
                    it.copy(
                        subHeadline = it.headline,
                        headline = "【कॉपी】 " + it.headline
                    )
                }
                _userMessage.value = "📑 हेडलाइन लेयर डुप्लिकेट की गई"
            }
            "MAIN_VIDEO" -> {
                val primaryUriStr = _currentProject.value.mediaUri ?: _customMediaUri.value?.toString()
                val parsedUri = primaryUriStr?.takeIf { it.isNotBlank() }?.let {
                    try { Uri.parse(it) } catch (_: Exception) { null }
                }
                _secondaryMediaUri.value = parsedUri
                _currentProject.update {
                    it.copy(
                        secondaryMediaUri = primaryUriStr,
                        layoutMode = "PIP_CORNER"
                    )
                }
                _userMessage.value = "📑 वीडियो लेयर PIP के रूप में डुप्लिकेट की गई"
            }
            else -> {
                _userMessage.value = "📑 चयनित लेयर डुप्लिकेट की गई"
            }
        }
    }

    fun deleteCurrentLayer() {
        pushUndoState()
        when (_selectedTrack.value) {
            "LAYER_OVERLAY" -> {
                _currentProject.update {
                    it.copy(
                        showHeadline = false,
                        showTicker = false
                    )
                }
                _userMessage.value = "🗑️ हेडलाइन व टिकर लेयर हटाई गई"
            }
            "MAIN_VIDEO" -> {
                _customMediaUri.value = null
                _splitPointRatio.value = null
                _currentProject.update { it.copy(mediaUri = null) }
                _backgroundSource.value = BackgroundSource.VIRTUAL_STUDIO
                _userMessage.value = "🗑️ मुख्य वीडियो/फ़ोटो लेयर हटाई गई"
            }
            "PIP_VIDEO" -> {
                _secondaryMediaUri.value = null
                _currentProject.update {
                    it.copy(
                        secondaryMediaUri = null,
                        layoutMode = "FULLSCREEN"
                    )
                }
                _selectedTrack.value = "MAIN_VIDEO"
                _userMessage.value = "🗑️ वीडियो में वीडियो (PIP/Split) लेयर हटाई गई"
            }
            "PHOTO_LAYER" -> {
                _currentProject.update {
                    it.copy(
                        photoOverlayUri = null,
                        photoOverlayOffsetX = 0f,
                        photoOverlayOffsetY = 0f,
                        photoOverlayScale = 1.0f,
                        photoOverlayOpacity = 1.0f
                    )
                }
                _selectedTrack.value = "MAIN_VIDEO"
                _userMessage.value = "🗑️ वीडियो में फ़ोटो लेयर हटाई गई"
            }
            "VOICE_LAYER" -> {
                _currentProject.update { it.copy(voiceLayerUri = null) }
                _selectedTrack.value = "AUDIO"
                _userMessage.value = "🗑️ वॉइस ऑडियो लेयर हटाई गई"
            }
            "HANDWRITING" -> {
                _currentProject.update { it.copy(handwritingStrokes = "") }
                _userMessage.value = "🗑️ हैंडराइटिंग लेयर साफ़ की गई"
            }
            "LOGO" -> {
                _currentProject.update { it.copy(showLogo = false) }
                _userMessage.value = "🗑️ चैनल लोगो लेयर बंद की गई"
            }
            "AUDIO" -> {
                _currentProject.update {
                    it.copy(
                        audioVolumeBoost = 0f
                    )
                }
                _userMessage.value = "🗑️ ऑडियो म्यूट किया गया"
            }
            else -> {
                _userMessage.value = "🗑️ लेयर हटाई गई"
            }
        }
    }

    fun addKeyframe(timeMs: Long, scale: Float, opacity: Float) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                keyframeEnabled = true,
                keyframeData = "${timeMs}:${scale}:${opacity}",
                logoScale = scale,
                logoOpacity = opacity
            )
        }
        _userMessage.value = "🔑 कीफ़्रेम सहेजा गया: समय ${timeMs / 1000}s पर आकार ${(scale * 100).toInt()}%"
    }

    fun clearKeyframe() {
        pushUndoState()
        _currentProject.update {
            it.copy(
                keyframeEnabled = false,
                keyframeData = ""
            )
        }
        _userMessage.value = "🗑️ कीफ़्रेम एनिमेशन हटाया गया"
    }

    fun saveHandwritingStrokes(strokeCount: Int) {
        pushUndoState()
        _currentProject.update {
            it.copy(
                handwritingStrokes = "STROKES_$strokeCount"
            )
        }
        _userMessage.value = "✍️ हैंडराइटिंग लेयर जोड़ी गई ($strokeCount स्ट्रोक)!"
    }

    fun clearHandwriting() {
        pushUndoState()
        _currentProject.update {
            it.copy(
                handwritingStrokes = ""
            )
        }
        _userMessage.value = "✍️ हैंडराइटिंग साफ़ की गई"
    }

    fun redoAction() {
        if (redoStack.isNotEmpty()) {
            val next = redoStack.removeAt(redoStack.size - 1)
            undoStack.add(_currentProject.value)
            _currentProject.value = next
            _userMessage.value = "↪️ बदलाव फिर से लागू (Redo) किया गया"
        } else {
            _userMessage.value = "आगे करने के लिए कुछ नहीं है।"
        }
    }

    fun setAnimationTheme(theme: NewsAnimationTheme) {
        _selectedAnimationTheme.value = theme
        _backgroundSource.value = BackgroundSource.VIRTUAL_STUDIO
        _userMessage.value = "एनीमेशन वीडियो बैकग्राउंड लागू: ${theme.name}"
    }

    fun setVideoPlaying(playing: Boolean) {
        if (playing && _currentProject.value.vnFreezeFrameActive) {
            _currentProject.update { it.copy(vnFreezeFrameActive = false) }
        }
        _isVideoPlaying.value = playing
    }

    fun toggleVideoPlayback() {
        if (!_isVideoPlaying.value && _currentProject.value.vnFreezeFrameActive) {
            _currentProject.update { it.copy(vnFreezeFrameActive = false) }
        }
        _isVideoPlaying.value = !_isVideoPlaying.value
        _userMessage.value = if (_isVideoPlaying.value) "वीडियो प्ले हो रहा है ▶" else "वीडियो रोका गया ⏸"
    }

    fun setTargetVideoDurationMs(durationMs: Long) {
        val clamped = durationMs.coerceIn(5000L, MAX_VIDEO_DURATION_MS)
        _timelineDurationMs.value = clamped
        _timelinePositionMs.value = 0L
        _currentProject.update { it.copy(videoTotalDurationMs = clamped) }
        val totalSec = clamped / 1000L
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        val label = if (hrs > 0L) "%02d:%02d:%02d".format(hrs, mins, secs) else "%02d:%02d".format(mins, secs)
        _userMessage.value = "⏱️ वीडियो अवधि सेट की गई: $label (अधिकतम 2 घंटे तक)"
    }

    private suspend fun extractVideoDurationMs(uri: Uri): Long? = withContext(Dispatchers.IO) {
        var retriever: MediaMetadataRetriever? = null
        try {
            retriever = MediaMetadataRetriever()
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                retriever.setDataSource(uri.path)
            } else {
                retriever.setDataSource(getApplication<Application>(), uri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: Exception) {
            null
        } finally {
            try { retriever?.release() } catch (_: Exception) {}
        }
    }

    fun setVideoUri(uri: Uri?) {
        _customMediaUri.value = uri
        if (uri != null) {
            _backgroundSource.value = BackgroundSource.GALLERY_MEDIA
            _currentProject.update { it.copy(mediaUri = uri.toString()) }
            _isVideoPlaying.value = true
            viewModelScope.launch {
                val detectedMs = extractVideoDurationMs(uri)
                if (detectedMs != null && detectedMs > 0L) {
                    val clamped = detectedMs.coerceIn(2000L, MAX_VIDEO_DURATION_MS)
                    _timelineDurationMs.value = clamped
                    _currentProject.update { it.copy(videoTotalDurationMs = clamped) }
                }
            }
            _userMessage.value = "वीडियो/मीडिया सफलतापूर्वक जोड़ा गया (2 घंटे तक सपोर्ट)!"
        }
    }

    fun cancelGallerySave() {
        gallerySaveJob?.cancel()
        gallerySaveJob = null
        _exportProgress.value = null
        _isSavingToGallery.value = false
        _userMessage.value = "⏹️ वीडियो एक्सपोर्ट रोका गया।"
    }

    fun saveToGallery(context: Context, asVideo: Boolean = true, instantDirectSave: Boolean = false) {
        if (_isSavingToGallery.value) return
        gallerySaveJob = viewModelScope.launch {
            _isSavingToGallery.value = true
            _exportProgress.value = 0.05f
            NewsAudioEffects.playTickerBeep()

            var resultUri: Uri? = null
            var wasCancelled = false
            try {
                val customUri = if (_backgroundSource.value == BackgroundSource.GALLERY_MEDIA) {
                    _customMediaUri.value
                } else {
                    null
                }
                val mime = customUri?.let {
                    try { context.contentResolver.getType(it) } catch (_: Exception) { null }
                }
                val isImage = customUri != null && (
                    mime?.startsWith("image") == true ||
                    customUri.toString().endsWith(".jpg", ignoreCase = true) ||
                    customUri.toString().endsWith(".jpeg", ignoreCase = true) ||
                    customUri.toString().endsWith(".png", ignoreCase = true) ||
                    customUri.toString().endsWith(".webp", ignoreCase = true)
                )
                val isVideo = customUri != null && !isImage && (
                    mime?.startsWith("video") == true ||
                    customUri.toString().contains("video", ignoreCase = true) ||
                    customUri.toString().endsWith(".mp4", ignoreCase = true) ||
                    customUri.scheme == "file"
                )

                if (asVideo) {
                    val effectiveProject = if (instantDirectSave) {
                        _currentProject.value.copy(exportFastMode = true)
                    } else {
                        _currentProject.value
                    }
                    _userMessage.value = if (instantDirectSave) {
                        "⚡ फ़ास्ट एडिटेड वीडियो सीधे गैलरी के लिए तैयार हो रही है..."
                    } else {
                        "⚡ न्यूज़ फ्रेम व एडिटिंग सहित वीडियो तैयार हो रही है..."
                    }
                    resultUri = com.example.util.NewsVideoCompositor.compositeAndSaveVideo(
                        context = context,
                        project = effectiveProject,
                        sourceVideoUri = if (isVideo) customUri else null,
                        sourceImageUri = if (isImage) customUri else null,
                        splitPointRatio = _splitPointRatio.value,
                        onProgress = { prog ->
                            _exportProgress.value = prog
                        }
                    )
                } else {
                    _exportProgress.value = 0.7f
                    resultUri = GalleryMediaSaver.saveNewsFrameToGallery(
                        context = context,
                        project = _currentProject.value
                    )
                }

                _exportProgress.value = 1.0f
                saveCurrentProject()
            } catch (_: CancellationException) {
                wasCancelled = true
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                delay(200)
                _exportProgress.value = null
                _isSavingToGallery.value = false
                gallerySaveJob = null
            }

            if (wasCancelled) return@launch

            if (resultUri != null) {
                _savedGalleryUri.value = resultUri
                _userMessage.value = if (asVideo) {
                    "🎉 एडिटेड वीडियो सीधे फ़ोन गैलरी (Movies/HkNewsStudio) में सेव हो गई!"
                } else {
                    "एचडी न्यूज़ पोस्टर गैलरी में सेव हो गया!"
                }
            } else {
                _userMessage.value = if (asVideo) {
                    "⚠️ वीडियो गैलरी में सेव नहीं हो सकी। कृपया स्टोरेज अनुमति जांचें या दोबारा प्रयास करें।"
                } else {
                    "⚠️ पोस्टर गैलरी में सेव नहीं हो सका।"
                }
            }
        }
    }

    fun applyElementDragDelta(element: String, dx: Float, dy: Float) {
        _currentProject.update { current ->
            when (element) {
                "LOGO" -> current.copy(logoOffsetX = current.logoOffsetX + dx, logoOffsetY = current.logoOffsetY + dy)
                "HEADLINE" -> current.copy(headlineOffsetX = current.headlineOffsetX + dx, headlineOffsetY = current.headlineOffsetY + dy)
                "TICKER" -> current.copy(tickerOffsetX = current.tickerOffsetX + dx, tickerOffsetY = current.tickerOffsetY + dy)
                "REPORTER" -> current.copy(reporterOffsetX = current.reporterOffsetX + dx, reporterOffsetY = current.reporterOffsetY + dy)
                "LIVE_BADGE" -> current.copy(liveBadgeOffsetX = current.liveBadgeOffsetX + dx, liveBadgeOffsetY = current.liveBadgeOffsetY + dy)
                "LOCATION" -> current.copy(locationOffsetX = current.locationOffsetX + dx, locationOffsetY = current.locationOffsetY + dy)
                "CLOCK" -> current.copy(clockOffsetX = current.clockOffsetX + dx, clockOffsetY = current.clockOffsetY + dy)
                "STICKERS" -> current.copy(stickersOffsetX = current.stickersOffsetX + dx, stickersOffsetY = current.stickersOffsetY + dy)
                "PHOTO_OVERLAY" -> current.copy(photoOverlayOffsetX = current.photoOverlayOffsetX + dx, photoOverlayOffsetY = current.photoOverlayOffsetY + dy)
                else -> current
            }
        }
    }

    fun updateElementDragOffset(element: String, offsetX: Float, offsetY: Float) {
        _currentProject.update { current ->
            when (element) {
                "LOGO" -> current.copy(logoOffsetX = offsetX, logoOffsetY = offsetY)
                "HEADLINE" -> current.copy(headlineOffsetX = offsetX, headlineOffsetY = offsetY)
                "TICKER" -> current.copy(tickerOffsetX = offsetX, tickerOffsetY = offsetY)
                "REPORTER" -> current.copy(reporterOffsetX = offsetX, reporterOffsetY = offsetY)
                "LIVE_BADGE" -> current.copy(liveBadgeOffsetX = offsetX, liveBadgeOffsetY = offsetY)
                "LOCATION" -> current.copy(locationOffsetX = offsetX, locationOffsetY = offsetY)
                "CLOCK" -> current.copy(clockOffsetX = offsetX, clockOffsetY = offsetY)
                "STICKERS" -> current.copy(stickersOffsetX = offsetX, stickersOffsetY = offsetY)
                "PHOTO_OVERLAY" -> current.copy(photoOverlayOffsetX = offsetX, photoOverlayOffsetY = offsetY)
                else -> current
            }
        }
    }

    fun resetAllElementPositions() {
        _currentProject.update { current ->
            current.copy(
                logoOffsetX = 0f, logoOffsetY = 0f,
                headlineOffsetX = 0f, headlineOffsetY = 0f,
                tickerOffsetX = 0f, tickerOffsetY = 0f,
                reporterOffsetX = 0f, reporterOffsetY = 0f,
                liveBadgeOffsetX = 0f, liveBadgeOffsetY = 0f,
                locationOffsetX = 0f, locationOffsetY = 0f,
                clockOffsetX = 0f, clockOffsetY = 0f,
                stickersOffsetX = 0f, stickersOffsetY = 0f,
                photoOverlayOffsetX = 0f, photoOverlayOffsetY = 0f,
                headlineScale = 1.0f,
                tickerScale = 1.0f,
                reporterScale = 1.0f,
                liveBadgeScale = 1.0f,
                clockScale = 1.0f
            )
        }
        _userMessage.value = "🔄 स्क्रीन के सभी एलिमेंट्स अपनी मूल स्थिति और आकार में रीसेट हो गए!"
    }

    fun updateHeadlineAnimation(anim: String) {
        pushUndoState()
        _currentProject.update { it.copy(headlineAnimation = anim) }
        _userMessage.value = "✨ हेडलाइन एनीमेशन सेट: $anim"
    }

    fun updateTickerAnimationAndSpeed(anim: String? = null, speed: Float? = null, tagText: String? = null) {
        _currentProject.update {
            it.copy(
                tickerAnimation = anim ?: it.tickerAnimation,
                tickerSpeed = speed?.coerceIn(0.4f, 2.5f) ?: it.tickerSpeed,
                tickerTagText = tagText ?: it.tickerTagText
            )
        }
    }

    fun updateElementScale(element: String, scale: Float) {
        val clamped = scale.coerceIn(0.7f, 1.6f)
        _currentProject.update { current ->
            when (element) {
                "LOGO" -> current.copy(logoScale = clamped)
                "HEADLINE" -> current.copy(headlineScale = clamped)
                "TICKER" -> current.copy(tickerScale = clamped)
                "REPORTER" -> current.copy(reporterScale = clamped)
                "LIVE_BADGE" -> current.copy(liveBadgeScale = clamped)
                "CLOCK" -> current.copy(clockScale = clamped)
                "PHOTO_OVERLAY" -> current.copy(photoOverlayScale = scale.coerceIn(0.4f, 2.2f))
                else -> current
            }
        }
    }

    fun updateManualTexts(liveText: String? = null, manualClock: String? = null, tickerTag: String? = null) {
        _currentProject.update { current ->
            current.copy(
                liveBadgeText = liveText ?: current.liveBadgeText,
                manualClockText = manualClock ?: current.manualClockText,
                tickerTagText = tickerTag ?: current.tickerTagText
            )
        }
    }

    fun toggleExportFastMode() {
        _currentProject.update { current ->
            val next = !current.exportFastMode
            _userMessage.value = if (next) "⚡ सुपर फ़ास्ट सेव चालू (2-3 सेकंड)" else "🎬 फुल HD क्वालिटी चालू"
            current.copy(exportFastMode = next)
        }
    }

    fun dismissSavedGalleryDialog() {
        _savedGalleryUri.value = null
    }

    fun updateHeadline(newHeadline: String) {
        _currentProject.update { it.copy(headline = newHeadline) }
    }

    fun updateSubHeadline(newSubHeadline: String) {
        _currentProject.update { it.copy(subHeadline = newSubHeadline) }
    }

    fun updateCategory(newCategory: String) {
        _currentProject.update { it.copy(category = newCategory) }
    }

    fun updateTicker(newTicker: String) {
        _currentProject.update { it.copy(tickerText = newTicker) }
    }

    // ================= MULTIPLE BREAKING NEWS QUEUE & EFFECTS =================

    fun toggleMultiBreakingEnabled(enabled: Boolean? = null) {
        pushUndoState()
        _currentProject.update { cur ->
            val next = enabled ?: !cur.multiBreakingEnabled
            if (next) {
                val existing = BreakingNewsManager.parseItems(cur.multiBreakingListJson)
                val seededList = if (existing.isEmpty()) {
                    val item1 = BreakingNewsItem(
                        id = "bn_${System.currentTimeMillis()}_1",
                        category = cur.category.ifBlank { "ब्रेकिंग न्यूज़" },
                        headline = cur.headline.ifBlank { "ताज़ा बड़ी ख़बर: देखें विशेष रिपोर्ट" },
                        subHeadline = cur.subHeadline,
                        tickerText = cur.tickerText
                    )
                    val secondTpl = headlineTemplates.firstOrNull { it.headline != cur.headline }
                    val item2 = BreakingNewsItem(
                        id = "bn_${System.currentTimeMillis()}_2",
                        category = secondTpl?.category ?: "विशेष ख़बर",
                        headline = secondTpl?.headline ?: "शहर में सुरक्षा व्यवस्था चाक-चौबंद: प्रशासन अलर्ट",
                        subHeadline = secondTpl?.subHeadline ?: "पल-पल की हर अपडेट सबसे पहले H.K NEWS पर",
                        tickerText = secondTpl?.defaultTicker ?: cur.tickerText
                    )
                    listOf(item1, item2)
                } else {
                    existing
                }
                cur.copy(
                    multiBreakingEnabled = true,
                    multiBreakingListJson = BreakingNewsManager.serializeItems(seededList),
                    multiBreakingActiveIndex = cur.multiBreakingActiveIndex.coerceIn(0, seededList.size - 1)
                )
            } else {
                cur.copy(multiBreakingEnabled = false)
            }
        }
        val activeNow = _currentProject.value.multiBreakingEnabled
        if (activeNow) {
            triggerBreakingFlash()
            if (_currentProject.value.breakingSirenFlashOnSwitch) {
                NewsAudioEffects.playBreakingNewsStinger()
            }
            _userMessage.value = "🚨 एक से अधिक ब्रेकिंग न्यूज़ मोड चालू (${BreakingNewsManager.parseItems(_currentProject.value.multiBreakingListJson).size} ख़बरें)!"
        } else {
            _userMessage.value = "सिर्फ़ मुख्य ब्रेकिंग न्यूज़ मोड चालू"
        }
    }

    fun addBreakingNewsItem(
        category: String,
        headline: String,
        subHeadline: String = "",
        tickerText: String = ""
    ) {
        val cleanHeadline = headline.trim()
        if (cleanHeadline.isEmpty()) {
            _userMessage.value = "कृपया ब्रेकिंग न्यूज़ हेडलाइन लिखें"
            return
        }
        pushUndoState()
        val cur = _currentProject.value
        val list = BreakingNewsManager.parseItems(cur.multiBreakingListJson).toMutableList()
        if (list.isEmpty() && cur.headline.isNotBlank()) {
            list.add(
                BreakingNewsItem(
                    id = "bn_${System.currentTimeMillis()}_base",
                    category = cur.category.ifBlank { "ब्रेकिंग न्यूज़" },
                    headline = cur.headline,
                    subHeadline = cur.subHeadline,
                    tickerText = cur.tickerText
                )
            )
        }
        val newItem = BreakingNewsItem(
            id = "bn_${System.currentTimeMillis()}_${list.size + 1}",
            category = category.ifBlank { "ब्रेकिंग न्यूज़" },
            headline = cleanHeadline,
            subHeadline = subHeadline.trim(),
            tickerText = tickerText.trim().ifBlank { cur.tickerText }
        )
        list.add(newItem)
        _currentProject.update {
            it.copy(
                multiBreakingEnabled = true,
                multiBreakingListJson = BreakingNewsManager.serializeItems(list),
                multiBreakingActiveIndex = list.lastIndex
            )
        }
        triggerBreakingFlash()
        if (_currentProject.value.breakingSirenFlashOnSwitch) {
            NewsAudioEffects.playBreakingAlert()
        }
        _userMessage.value = "✅ ब्रेकिंग न्यूज़ #${list.size} कतार में जोड़ी गई!"
    }

    fun addCurrentHeadlineToBreakingQueue() {
        val cur = _currentProject.value
        addBreakingNewsItem(
            category = cur.category,
            headline = cur.headline,
            subHeadline = cur.subHeadline,
            tickerText = cur.tickerText
        )
    }

    fun updateBreakingNewsItem(
        index: Int,
        category: String,
        headline: String,
        subHeadline: String,
        tickerText: String
    ) {
        val cleanHeadline = headline.trim()
        if (cleanHeadline.isEmpty()) return
        pushUndoState()
        val cur = _currentProject.value
        val list = BreakingNewsManager.parseItems(cur.multiBreakingListJson).toMutableList()
        if (index !in list.indices) return
        val old = list[index]
        list[index] = old.copy(
            category = category.ifBlank { "ब्रेकिंग न्यूज़" },
            headline = cleanHeadline,
            subHeadline = subHeadline.trim(),
            tickerText = tickerText.trim()
        )
        _currentProject.update {
            val isEditingActive = index == it.multiBreakingActiveIndex
            it.copy(
                multiBreakingListJson = BreakingNewsManager.serializeItems(list),
                category = if (isEditingActive) list[index].category else it.category,
                headline = if (isEditingActive) list[index].headline else it.headline,
                subHeadline = if (isEditingActive) list[index].subHeadline else it.subHeadline,
                tickerText = if (isEditingActive && list[index].tickerText.isNotBlank()) list[index].tickerText else it.tickerText
            )
        }
        _userMessage.value = "✏️ ब्रेकिंग न्यूज़ #${index + 1} अपडेट की गई!"
    }

    fun removeBreakingNewsItem(index: Int) {
        pushUndoState()
        val cur = _currentProject.value
        val list = BreakingNewsManager.parseItems(cur.multiBreakingListJson).toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        val nextActive = if (list.isEmpty()) 0 else cur.multiBreakingActiveIndex.coerceIn(0, list.lastIndex)
        _currentProject.update {
            it.copy(
                multiBreakingListJson = BreakingNewsManager.serializeItems(list),
                multiBreakingActiveIndex = nextActive,
                multiBreakingEnabled = if (list.isEmpty()) false else it.multiBreakingEnabled
            )
        }
        _userMessage.value = "🗑️ ब्रेकिंग न्यूज़ #${index + 1} हटाई गई"
    }

    fun moveBreakingNewsItem(index: Int, moveUp: Boolean) {
        val cur = _currentProject.value
        val list = BreakingNewsManager.parseItems(cur.multiBreakingListJson).toMutableList()
        val target = if (moveUp) index - 1 else index + 1
        if (index !in list.indices || target !in list.indices) return
        pushUndoState()
        val item = list.removeAt(index)
        list.add(target, item)
        _currentProject.update {
            it.copy(
                multiBreakingListJson = BreakingNewsManager.serializeItems(list),
                multiBreakingActiveIndex = target
            )
        }
    }

    fun selectBreakingNewsIndex(index: Int) {
        val cur = _currentProject.value
        val list = BreakingNewsManager.parseItems(cur.multiBreakingListJson)
        if (index !in list.indices) return
        val chosen = list[index]
        _currentProject.update {
            it.copy(
                multiBreakingActiveIndex = index,
                category = chosen.category,
                headline = chosen.headline,
                subHeadline = chosen.subHeadline,
                tickerText = chosen.tickerText.ifBlank { it.tickerText }
            )
        }
        triggerBreakingFlash()
        if (cur.breakingSirenFlashOnSwitch) {
            NewsAudioEffects.playBreakingAlert()
        }
        _userMessage.value = "🚨 सक्रिय ब्रेकिंग #${index + 1}/${list.size}: ${chosen.headline.take(26)}"
    }

    fun setMultiBreakingIntervalSec(seconds: Int) {
        val clamped = seconds.coerceIn(2, 60)
        _currentProject.update { it.copy(multiBreakingIntervalSec = clamped) }
        _userMessage.value = "⏱️ ब्रेकिंग न्यूज़ बदलने का समय: हर ${clamped} सेकंड"
    }

    fun setBreakingEffectStyle(style: String) {
        pushUndoState()
        _currentProject.update { it.copy(breakingEffectStyle = style) }
        triggerBreakingFlash()
        if (_currentProject.value.breakingSirenFlashOnSwitch && style != "NONE") {
            NewsAudioEffects.playBreakingNewsStinger()
        }
        _userMessage.value = "✨ ब्रेकिंग इफ़ेक्ट लागू: $style"
    }

    fun toggleBreakingSirenFlashOnSwitch(enabled: Boolean? = null) {
        _currentProject.update { cur ->
            cur.copy(breakingSirenFlashOnSwitch = enabled ?: !cur.breakingSirenFlashOnSwitch)
        }
    }

    fun updateReporter(name: String, role: String, location: String) {
        _currentProject.update {
            it.copy(
                reporterName = name,
                reporterRole = role,
                location = location
            )
        }
    }

    fun updateChannel(name: String, tagline: String, colorHex: String) {
        _currentProject.update {
            it.copy(
                channelName = name,
                channelTagline = tagline,
                themeColorHex = colorHex
            )
        }
    }

    fun updateAspectPreset(preset: String) {
        _currentProject.update { it.copy(aspectPreset = preset) }
    }

    fun updateLogoConfig(
        type: String,
        uri: String?,
        position: String,
        scale: Float,
        opacity: Float,
        animation: String? = null
    ) {
        _currentProject.update {
            it.copy(
                logoType = type,
                customLogoUri = uri ?: it.customLogoUri,
                logoPosition = position,
                logoScale = scale,
                logoOpacity = opacity,
                logoAnimation = animation ?: it.logoAnimation
            )
        }
        _userMessage.value = "लोगो सेटिंग्स अपडेट की गईं"
    }

    fun updateLogoAnimation(animationName: String) {
        _currentProject.update { it.copy(logoAnimation = animationName) }
        _userMessage.value = "लोगो एनीमेशन लागू: $animationName"
    }

    fun updateFilterAndVfx(filter: String, vfx: String) {
        _currentProject.update {
            it.copy(
                activeFilter = filter,
                activeVfx = vfx
            )
        }
        _userMessage.value = "फ़िल्टर व VFX लागू: $filter | $vfx"
    }

    fun updateContrastAndBrightness(contrast: Float, brightness: Float) {
        _currentProject.update {
            it.copy(
                videoContrast = contrast.coerceIn(0.5f, 2.5f),
                videoBrightness = brightness.coerceIn(-0.5f, 0.5f)
            )
        }
    }

    fun updateSpeedAndTrim(speed: Float, trimStart: Float, trimEnd: Float, volume: Float) {
        _currentProject.update {
            it.copy(
                videoSpeed = speed,
                videoTrimStart = trimStart,
                videoTrimEnd = trimEnd,
                videoVolume = volume
            )
        }
        _userMessage.value = "गति: ${speed}x, वॉल्यूम: ${(volume * 100).toInt()}%"
    }

    fun updateLayoutMode(mode: String) {
        _currentProject.update { it.copy(layoutMode = mode) }
        _userMessage.value = "लेआउट मोड: $mode"
    }

    fun reorderSection(sectionId: String, moveUp: Boolean) {
        _currentProject.update { project ->
            val sections = project.studioSectionsOrder.split(",").filter { it.isNotBlank() }.toMutableList()
            val index = sections.indexOf(sectionId)
            if (index != -1) {
                val targetIndex = if (moveUp) index - 1 else index + 1
                if (targetIndex in 0 until sections.size) {
                    val item = sections.removeAt(index)
                    sections.add(targetIndex, item)
                    project.copy(studioSectionsOrder = sections.joinToString(","))
                } else project
            } else project
        }
    }

    fun toggleSectionVisibility(sectionId: String) {
        _currentProject.update { project ->
            val hidden = project.hiddenSections.split(",").filter { it.isNotBlank() }.toMutableSet()
            if (hidden.contains(sectionId)) {
                hidden.remove(sectionId)
            } else {
                hidden.add(sectionId)
            }
            project.copy(hiddenSections = hidden.joinToString(","))
        }
    }

    fun resetSectionsOrder() {
        _currentProject.update {
            it.copy(
                studioSectionsOrder = "VIDEO,RECORD,HEADLINE,SOURCE,TOOLS,SOUND,PROMPTER",
                hiddenSections = ""
            )
        }
        _userMessage.value = "स्क्रीन का लेआउट डिफ़ॉल्ट रूप में रीसेट किया गया।"
    }

    fun updateElementPosition(element: String, position: String) {
        _currentProject.update {
            when (element) {
                "LOGO" -> it.copy(logoPosition = position)
                "HEADLINE" -> it.copy(headlinePosition = position)
                "TICKER" -> it.copy(tickerPosition = position)
                "REPORTER" -> it.copy(reporterPosition = position)
                "LIVE_BADGE" -> it.copy(liveBadgePosition = position)
                "CLOCK" -> it.copy(clockPosition = position)
                else -> it
            }
        }
        _userMessage.value = "$element स्थिति: $position सेट की गई"
    }

    fun applyLayoutPreset(presetName: String) {
        _currentProject.update {
            when (presetName) {
                "CLASSIC_TV" -> it.copy(
                    logoPosition = "TOP_RIGHT",
                    headlinePosition = "BOTTOM",
                    tickerPosition = "BOTTOM",
                    reporterPosition = "BOTTOM_LEFT",
                    liveBadgePosition = "TOP_LEFT",
                    clockPosition = "TOP_RIGHT",
                    showLogo = true,
                    showHeadline = true,
                    showTicker = true,
                    showReporterCard = true,
                    showLiveBadge = true,
                    showClock = true
                )
                "BREAKING_FOCUS" -> it.copy(
                    logoPosition = "TOP_LEFT",
                    headlinePosition = "CENTER",
                    tickerPosition = "BOTTOM",
                    reporterPosition = "BOTTOM_RIGHT",
                    liveBadgePosition = "TOP_RIGHT",
                    clockPosition = "TOP_LEFT",
                    showLogo = true,
                    showHeadline = true,
                    showTicker = true,
                    showReporterCard = false,
                    showLiveBadge = true
                )
                "REELS_SHORTS" -> it.copy(
                    aspectPreset = "9:16",
                    logoPosition = "TOP_LEFT",
                    headlinePosition = "CENTER",
                    tickerPosition = "BOTTOM",
                    reporterPosition = "BOTTOM_LEFT",
                    liveBadgePosition = "TOP_RIGHT",
                    showLogo = true,
                    showHeadline = true,
                    showTicker = true,
                    showReporterCard = true
                )
                "CLEAN_INTERVIEW" -> it.copy(
                    logoPosition = "BOTTOM_RIGHT",
                    headlinePosition = "BOTTOM",
                    tickerPosition = "BOTTOM",
                    reporterPosition = "BOTTOM_LEFT",
                    liveBadgePosition = "TOP_LEFT",
                    showLogo = true,
                    showHeadline = true,
                    showTicker = false,
                    showReporterCard = true,
                    showClock = false
                )
                else -> it
            }
        }
        _userMessage.value = "स्क्रीन लेआउट प्रीसेट '$presetName' लागू किया गया!"
    }

    fun toggleSticker(stickerTag: String) {
        _currentProject.update { current ->
            val list = current.activeStickers.split(",").filter { it.isNotBlank() }.toMutableList()
            if (list.contains(stickerTag)) {
                list.remove(stickerTag)
            } else {
                list.add(stickerTag)
            }
            current.copy(activeStickers = list.joinToString(","))
        }
    }

    fun setSecondaryMediaUri(uri: Uri?) {
        _secondaryMediaUri.value = uri
        _currentProject.update { it.copy(secondaryMediaUri = uri?.toString()) }
        if (uri != null) {
            _selectedTrack.value = "PIP_VIDEO"
            _userMessage.value = "दूसरी वीडियो/इमेज फुटेज लोड हुई"
        }
    }

    fun setSecondaryVideoLayer(uri: Uri?) {
        if (uri == null) return
        pushUndoState()
        _secondaryMediaUri.value = uri
        _currentProject.update {
            it.copy(
                secondaryMediaUri = uri.toString(),
                layoutMode = if (it.layoutMode == "FULLSCREEN") "PIP_CORNER" else it.layoutMode
            )
        }
        _selectedTrack.value = "PIP_VIDEO"
        _userMessage.value = "📺 वीडियो में वीडियो (PIP) लेयर जोड़ी गई!"
    }

    fun clearSecondaryMedia() {
        pushUndoState()
        _secondaryMediaUri.value = null
        _currentProject.update {
            it.copy(
                secondaryMediaUri = null,
                layoutMode = "FULLSCREEN"
            )
        }
        if (_selectedTrack.value == "PIP_VIDEO") {
            _selectedTrack.value = "MAIN_VIDEO"
        }
        _userMessage.value = "🗑️ दूसरी वीडियो / PIP लेयर हटाई गई"
    }

    fun updateSecondaryMediaVolume(volume: Float) {
        _currentProject.update { it.copy(secondaryMediaVolume = volume.coerceIn(0f, 1f)) }
    }

    fun setPhotoOverlayUri(uri: Uri?) {
        if (uri == null) return
        pushUndoState()
        _currentProject.update {
            it.copy(
                photoOverlayUri = uri.toString(),
                photoOverlayOffsetX = 0f,
                photoOverlayOffsetY = 0f,
                photoOverlayScale = 1.0f,
                photoOverlayOpacity = 1.0f
            )
        }
        _selectedTrack.value = "PHOTO_LAYER"
        _userMessage.value = "🖼️ वीडियो पर फ़ोटो लेयर जोड़ी गई! उंगली से कहीं भी सेट करें।"
    }

    fun updatePhotoOverlayStyle(scale: Float? = null, opacity: Float? = null) {
        _currentProject.update {
            it.copy(
                photoOverlayScale = (scale ?: it.photoOverlayScale).coerceIn(0.4f, 2.2f),
                photoOverlayOpacity = (opacity ?: it.photoOverlayOpacity).coerceIn(0.2f, 1.0f)
            )
        }
    }

    fun clearPhotoOverlay() {
        pushUndoState()
        _currentProject.update {
            it.copy(
                photoOverlayUri = null,
                photoOverlayOffsetX = 0f,
                photoOverlayOffsetY = 0f,
                photoOverlayScale = 1.0f,
                photoOverlayOpacity = 1.0f
            )
        }
        if (_selectedTrack.value == "PHOTO_LAYER") {
            _selectedTrack.value = "MAIN_VIDEO"
        }
        _userMessage.value = "🗑️ फ़ोटो लेयर हटाई गई"
    }

    fun setVoiceLayerUri(uri: Uri?) {
        if (uri == null) return
        pushUndoState()
        _currentProject.update {
            it.copy(
                voiceLayerUri = uri.toString(),
                voiceLayerVolume = if (it.voiceLayerVolume <= 0.05f) 1.0f else it.voiceLayerVolume
            )
        }
        _selectedTrack.value = "VOICE_LAYER"
        _userMessage.value = "🎙️ वॉइस ऑडियो लेयर जोड़ी गई!"
    }

    fun updateVoiceLayerVolume(volume: Float) {
        _currentProject.update { it.copy(voiceLayerVolume = volume.coerceIn(0f, 1.5f)) }
    }

    fun clearVoiceLayer() {
        pushUndoState()
        _currentProject.update { it.copy(voiceLayerUri = null) }
        if (_selectedTrack.value == "VOICE_LAYER") {
            _selectedTrack.value = "AUDIO"
        }
        _userMessage.value = "🗑️ वॉइस लेयर हटाई गई"
    }

    fun clearPrimaryMedia() {
        pushUndoState()
        _customMediaUri.value = null
        _splitPointRatio.value = null
        _currentProject.update { it.copy(mediaUri = null) }
        _backgroundSource.value = BackgroundSource.VIRTUAL_STUDIO
        _userMessage.value = "🗑️ मुख्य वीडियो/फ़ोटो हटाया गया"
    }

    fun toggleOverlayElement(
        logo: Boolean? = null,
        live: Boolean? = null,
        reporter: Boolean? = null,
        headline: Boolean? = null,
        ticker: Boolean? = null,
        clock: Boolean? = null,
        location: Boolean? = null,
        stickers: Boolean? = null
    ) {
        _currentProject.update { current ->
            current.copy(
                showLogo = logo ?: current.showLogo,
                showLiveBadge = live ?: current.showLiveBadge,
                showReporterCard = reporter ?: current.showReporterCard,
                showHeadline = headline ?: current.showHeadline,
                showTicker = ticker ?: current.showTicker,
                showClock = clock ?: current.showClock,
                showLocation = location ?: current.showLocation,
                showStickers = stickers ?: current.showStickers
            )
        }
    }

    fun updateTeleprompterText(text: String) {
        _currentProject.update { it.copy(teleprompterText = text) }
    }

    fun setTeleprompterActive(active: Boolean) {
        _isTeleprompterActive.value = active
    }

    fun setTeleprompterSpeed(speed: Float) {
        _teleprompterSpeed.value = speed
    }

    fun setTeleprompterFontSize(size: Float) {
        _teleprompterFontSize.value = size
    }

    fun setBackgroundSource(source: BackgroundSource) {
        _backgroundSource.value = source
    }

    fun setCustomMediaUri(uri: Uri?) {
        _customMediaUri.value = uri
        if (uri != null) {
            _backgroundSource.value = BackgroundSource.GALLERY_MEDIA
            _currentProject.update { it.copy(mediaUri = uri.toString()) }
            _timelinePositionMs.value = 0L
            _isVideoPlaying.value = true
            viewModelScope.launch {
                val detectedMs = extractVideoDurationMs(uri)
                if (detectedMs != null && detectedMs > 0L) {
                    val clamped = detectedMs.coerceIn(2000L, MAX_VIDEO_DURATION_MS)
                    _timelineDurationMs.value = clamped
                    _currentProject.update { it.copy(videoTotalDurationMs = clamped) }
                }
            }
            _userMessage.value = "वीडियो/मीडिया सफलतापूर्वक जोड़ा गया!"
        }
    }

    fun toggleCamera() {
        _isFrontCamera.value = !_isFrontCamera.value
    }

    fun toggleTorch() {
        _isTorchEnabled.value = !_isTorchEnabled.value
    }

    fun triggerBreakingFlash() {
        viewModelScope.launch {
            _isBreakingFlashActive.value = true
            delay(1200)
            _isBreakingFlashActive.value = false
        }
    }

    fun applyHeadlineTemplate(template: HindiHeadlineTemplate) {
        _currentProject.update {
            it.copy(
                category = template.category,
                headline = template.headline,
                subHeadline = template.subHeadline,
                tickerText = template.defaultTicker
            )
        }
        triggerBreakingFlash()
        NewsAudioEffects.playBreakingNewsStinger()
        _userMessage.value = "टेम्पलेट लागू किया गया: ${template.category}"
    }

    fun applyTeleprompterPreset(preset: HindiTeleprompterPreset) {
        _currentProject.update {
            it.copy(teleprompterText = preset.script)
        }
        _isTeleprompterActive.value = true
        _userMessage.value = "प्रॉम्प्टर स्क्रिप्ट लोड की गई: ${preset.title}"
    }

    fun toggleRecording(context: Context? = null) {
        if (_isRecording.value) {
            _isRecording.value = false
            val recordedMs = (_recordingSeconds.value * 1000L).coerceIn(5000L, MAX_VIDEO_DURATION_MS)
            if (_backgroundSource.value != BackgroundSource.CAMERA && _recordingSeconds.value >= 5) {
                _timelineDurationMs.value = recordedMs
                _currentProject.update { it.copy(videoTotalDurationMs = recordedMs) }
            }
            _userMessage.value = "रिकॉर्डिंग समाप्त! फ्रेम सहित वीडियो प्रोसेस हो रही है..."
            if (context != null && _backgroundSource.value != BackgroundSource.CAMERA) {
                saveToGallery(context, asVideo = true)
            }
        } else {
            _isRecording.value = true
            _recordingSeconds.value = 0
            NewsAudioEffects.playCountdownBeep(true)
            viewModelScope.launch {
                while (_isRecording.value && _recordingSeconds.value < MAX_RECORDING_SECONDS) {
                    delay(1000)
                    if (_isRecording.value) {
                        _recordingSeconds.value += 1
                    }
                }
                if (_isRecording.value && _recordingSeconds.value >= MAX_RECORDING_SECONDS) {
                    _isRecording.value = false
                    _userMessage.value = "⏱️ अधिकतम 2 घंटे की रिकॉर्डिंग पूरी हुई!"
                }
            }
        }
    }

    fun onCameraRecordingError(errorMsg: String) {
        _isRecording.value = false
        _userMessage.value = errorMsg.ifBlank { "कैमरा रिकॉर्डिंग त्रुटि: कृपया पुनः प्रयास करें" }
    }

    fun onLiveCameraRecordingFinished(context: Context, capturedUri: Uri) {
        _customMediaUri.value = capturedUri
        _backgroundSource.value = BackgroundSource.GALLERY_MEDIA
        _currentProject.update { it.copy(mediaUri = capturedUri.toString()) }
        viewModelScope.launch {
            val detectedMs = extractVideoDurationMs(capturedUri)
            if (detectedMs != null && detectedMs > 0L) {
                val clamped = detectedMs.coerceIn(2000L, MAX_VIDEO_DURATION_MS)
                _timelineDurationMs.value = clamped
                _currentProject.update { it.copy(videoTotalDurationMs = clamped) }
            }
            _userMessage.value = "लाइव कैमरा वीडियो रिकॉर्ड हो गई! फ्रेम सहित गैलरी में सेव हो रही है..."
            saveToGallery(context, asVideo = true)
        }
    }

    fun saveCurrentProject() {
        viewModelScope.launch {
            val project = _currentProject.value.copy(
                updatedAt = System.currentTimeMillis()
            )
            val id = repository.saveProject(project)
            _currentProject.update { it.copy(id = id) }
            _userMessage.value = "प्रोजेक्ट सफलतापूर्वक सहेजा गया!"
        }
    }

    fun loadProject(project: NewsProject) {
        _currentProject.value = project
        val parsedPrimary = project.mediaUri?.takeIf { it.isNotBlank() }?.let {
            try { Uri.parse(it) } catch (_: Exception) { null }
        }
        val parsedSecondary = project.secondaryMediaUri?.takeIf { it.isNotBlank() }?.let {
            try { Uri.parse(it) } catch (_: Exception) { null }
        }
        _customMediaUri.value = parsedPrimary
        _secondaryMediaUri.value = parsedSecondary
        _backgroundSource.value = if (parsedPrimary != null) BackgroundSource.GALLERY_MEDIA else BackgroundSource.VIRTUAL_STUDIO
        _splitPointRatio.value = null
        _timelineDurationMs.value = project.videoTotalDurationMs.coerceIn(5000L, MAX_VIDEO_DURATION_MS)
        _timelinePositionMs.value = 0L
        _userMessage.value = "प्रोजेक्ट लोड किया गया: ${project.headline.take(20)}..."
    }

    fun deleteProject(project: NewsProject) {
        viewModelScope.launch {
            repository.deleteProject(project)
            _userMessage.value = "प्रोजेक्ट हटाया गया"
        }
    }

    fun exportProject(context: Context? = null) {
        if (context != null) {
            saveToGallery(context, asVideo = true)
            return
        }
        viewModelScope.launch {
            _exportProgress.value = 0.1f
            NewsAudioEffects.playTickerBeep()
            saveCurrentProject()
            _exportProgress.value = null
            _userMessage.value = "प्रोजेक्ट सुरक्षित सेव हुआ! वीडियो के लिए 'फ़ास्ट वीडियो सेव' दबाएँ।"
        }
    }

    fun clearUserMessage() {
        _userMessage.value = null
    }
}
