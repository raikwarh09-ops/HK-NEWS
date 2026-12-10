package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.example.R
import com.example.data.model.BreakingNewsManager
import com.example.data.model.NewsProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

object NewsVideoCompositor {

    const val MAX_VIDEO_DURATION_MS = 7_200_000L // 2 Hours (120 Minutes)

    internal data class AdaptiveExportProfile(
        val frameRate: Int,
        val iFrameIntervalSec: Int,
        val minSampleStepUs: Long,
        val bitRate: Int
    )

    internal fun resolveAdaptiveExportProfile(
        trimmedDurationMs: Long,
        isFast: Boolean,
        requestedFps: Int,
        videoWidth: Int,
        videoHeight: Int
    ): AdaptiveExportProfile {
        val pixels = videoWidth * videoHeight
        val baseBitRate = when {
            pixels >= 1920 * 1080 -> 4_000_000
            pixels >= 1280 * 720 -> 2_400_000
            else -> 1_400_000
        }
        return when {
            trimmedDurationMs > 30 * 60_000L -> AdaptiveExportProfile(
                frameRate = if (isFast) 2 else 4,
                iFrameIntervalSec = 2,
                minSampleStepUs = 1_000_000L,
                bitRate = (baseBitRate * 0.55f).toInt().coerceAtLeast(700_000)
            )
            trimmedDurationMs > 10 * 60_000L -> AdaptiveExportProfile(
                frameRate = if (isFast) 10 else requestedFps.coerceIn(10, 20),
                iFrameIntervalSec = 1,
                minSampleStepUs = 150_000L,
                bitRate = (baseBitRate * 0.8f).toInt().coerceAtLeast(1_100_000)
            )
            trimmedDurationMs > 3 * 60_000L -> AdaptiveExportProfile(
                frameRate = if (isFast) 20 else requestedFps.coerceIn(20, 30),
                iFrameIntervalSec = 1,
                minSampleStepUs = 0L,
                bitRate = baseBitRate
            )
            else -> AdaptiveExportProfile(
                frameRate = if (isFast) 24 else requestedFps.coerceIn(24, 30),
                iFrameIntervalSec = 1,
                minSampleStepUs = 0L,
                bitRate = baseBitRate
            )
        }
    }

    private class FrameSourceCache(
        val minSampleStepUs: Long,
        val useExactFrameSeek: Boolean = true
    ) {
        var lastFetchedTimeUs: Long = Long.MIN_VALUE
        var lastBitmap: Bitmap? = null

        fun getFrame(retriever: MediaMetadataRetriever, timeUs: Long): Bitmap? {
            if (lastBitmap != null && !lastBitmap!!.isRecycled && minSampleStepUs > 0L &&
                kotlin.math.abs(timeUs - lastFetchedTimeUs) < minSampleStepUs
            ) {
                return lastBitmap
            }
            val fresh = try {
                if (useExactFrameSeek) {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } else {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } catch (_: Exception) {
                try {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } catch (_: Exception) {
                    null
                }
            }
            if (fresh != null) {
                if (lastBitmap != null && lastBitmap !== fresh && !lastBitmap!!.isRecycled) {
                    lastBitmap?.recycle()
                }
                lastBitmap = fresh
                lastFetchedTimeUs = timeUs
                return fresh
            }
            return lastBitmap?.takeIf { !it.isRecycled }
        }

        fun release() {
            try {
                if (lastBitmap != null && !lastBitmap!!.isRecycled) {
                    lastBitmap?.recycle()
                }
            } catch (_: Exception) {}
            lastBitmap = null
        }
    }

    /**
     * Composites the loaded/live video, gallery image, or studio animation WITH the full H.K NEWS
     * broadcast frame into a standard MP4 video file (up to 2 hours) and saves it directly to the phone's Video Gallery.
     */
    suspend fun compositeAndSaveVideo(
        context: Context,
        project: NewsProject,
        sourceVideoUri: Uri?,
        sourceImageUri: Uri? = null,
        splitPointRatio: Float? = null,
        onProgress: (Float) -> Unit = {}
    ): Uri? = withContext(Dispatchers.IO) {
        val isFast = project.exportFastMode
        var retriever: MediaMetadataRetriever? = null
        var videoDurationMs = project.videoTotalDurationMs.coerceIn(2000L, MAX_VIDEO_DURATION_MS)

        if (sourceVideoUri != null) {
            try {
                retriever = MediaMetadataRetriever()
                if (sourceVideoUri.scheme == "file" && !sourceVideoUri.path.isNullOrBlank()) {
                    retriever.setDataSource(sourceVideoUri.path)
                } else {
                    retriever.setDataSource(context, sourceVideoUri)
                }
                val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                val parsed = durStr?.toLongOrNull()
                if (parsed != null && parsed > 0L) {
                    videoDurationMs = parsed.coerceIn(2000L, MAX_VIDEO_DURATION_MS)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                try { retriever?.release() } catch (_: Exception) {}
                retriever = null
            }
        }

        val trimStart = project.videoTrimStart.coerceIn(0f, 0.95f)
        val trimEnd = project.videoTrimEnd.coerceIn(trimStart + 0.02f, 1.0f)
        val speedFactor = project.videoSpeed.coerceIn(0.25f, 3.0f)
        val trimmedDurationMs = (((videoDurationMs * (trimEnd - trimStart)) / speedFactor).toLong()).coerceIn(2000L, MAX_VIDEO_DURATION_MS)
        val effectiveRes = when {
            isFast && trimmedDurationMs > 3 * 60_000L -> "480p"
            isFast -> "720p"
            else -> project.exportResolution
        }
        val (videoWidth, videoHeight) = resolveAlignedDimensions(
            aspectPreset = project.aspectPreset,
            resolution = effectiveRes
        )

        val sourceImageBitmap: Bitmap? = if (retriever == null) {
            val fallbackImgUri = sourceImageUri ?: sourceVideoUri
            if (fallbackImgUri != null) loadBitmapFromUri(context, fallbackImgUri) else null
        } else null

        var secondaryRetriever: MediaMetadataRetriever? = null
        var secondaryDurationMs = 0L
        var secondaryImageBitmap: Bitmap? = null
        if ((project.layoutMode == "SPLIT_SCREEN" || project.layoutMode == "PIP_CORNER") &&
            !project.secondaryMediaUri.isNullOrBlank()
        ) {
            val secUri = try { Uri.parse(project.secondaryMediaUri) } catch (_: Exception) { null }
            if (secUri != null) {
                val secMime = try { context.contentResolver.getType(secUri) } catch (_: Exception) { null }
                val isVideoGuess = secMime?.startsWith("video/") == true ||
                    secUri.toString().endsWith(".mp4", ignoreCase = true) ||
                    secUri.toString().endsWith(".mkv", ignoreCase = true) ||
                    secUri.toString().endsWith(".mov", ignoreCase = true) ||
                    secUri.toString().endsWith(".webm", ignoreCase = true)
                if (isVideoGuess) {
                    try {
                        secondaryRetriever = MediaMetadataRetriever().apply {
                            if (secUri.scheme == "file" && !secUri.path.isNullOrBlank()) {
                                setDataSource(secUri.path)
                            } else {
                                setDataSource(context, secUri)
                            }
                        }
                        secondaryDurationMs = secondaryRetriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull()?.coerceAtLeast(1000L) ?: 0L
                    } catch (_: Exception) {
                        try { secondaryRetriever?.release() } catch (_: Exception) {}
                        secondaryRetriever = null
                    }
                }
                if (secondaryRetriever == null) {
                    secondaryImageBitmap = loadBitmapFromUri(context, secUri)
                }
            }
        }

        val photoOverlayBitmap: Bitmap? = if (!project.photoOverlayUri.isNullOrBlank()) {
            try {
                val pUri = Uri.parse(project.photoOverlayUri)
                loadBitmapFromUri(context, pUri)
            } catch (_: Exception) { null }
        } else null

        val profile = resolveAdaptiveExportProfile(
            trimmedDurationMs = trimmedDurationMs,
            isFast = isFast,
            requestedFps = project.exportFps,
            videoWidth = videoWidth,
            videoHeight = videoHeight
        )
        val useExactFrameSeek = trimmedDurationMs <= 15 * 60_000L
        val frameRate = profile.frameRate
        val bitRate = profile.bitRate
        val totalFrames = ((trimmedDurationMs / 1000.0) * frameRate).toInt().coerceAtLeast(24)
        val rawVideoFile = File(context.cacheDir, "hk_news_raw_${System.currentTimeMillis()}.mp4")
        val finalMuxedFile = File(context.cacheDir, "hk_news_export_${System.currentTimeMillis()}.mp4")
        val scopeActiveCheck = { coroutineContext.isActive }

        var encodedOk = encodeVideoWithFallbackCodecs(
            context = context,
            project = project,
            retriever = retriever,
            sourceImageBitmap = sourceImageBitmap,
            secondaryRetriever = secondaryRetriever,
            secondaryDurationMs = secondaryDurationMs,
            secondaryImageBitmap = secondaryImageBitmap,
            photoOverlayBitmap = photoOverlayBitmap,
            totalFrames = totalFrames,
            videoDurationMs = videoDurationMs,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            frameRate = frameRate,
            iFrameIntervalSec = profile.iFrameIntervalSec,
            minSampleStepUs = profile.minSampleStepUs,
            useExactFrameSeek = useExactFrameSeek,
            bitRate = bitRate,
            splitPointRatio = splitPointRatio,
            outputFile = rawVideoFile,
            isActiveCheck = scopeActiveCheck,
            onProgress = onProgress
        )

        // Safe 480p / 20fps codec retry if high-res encoder failed
        if (!encodedOk && coroutineContext.isActive && !(isFast && effectiveRes == "480p")) {
            val (safeW, safeH) = resolveAlignedDimensions(project.aspectPreset, "480p")
            val safeFps = minOf(frameRate, 20)
            val safeTotalFrames = ((trimmedDurationMs / 1000.0) * safeFps).toInt().coerceAtLeast(24)
            encodedOk = encodeVideoWithFallbackCodecs(
                context = context,
                project = project,
                retriever = retriever,
                sourceImageBitmap = sourceImageBitmap,
                secondaryRetriever = secondaryRetriever,
                secondaryDurationMs = secondaryDurationMs,
                secondaryImageBitmap = secondaryImageBitmap,
                photoOverlayBitmap = photoOverlayBitmap,
                totalFrames = safeTotalFrames,
                videoDurationMs = videoDurationMs,
                videoWidth = safeW,
                videoHeight = safeH,
                frameRate = safeFps,
                iFrameIntervalSec = 1,
                minSampleStepUs = profile.minSampleStepUs,
                useExactFrameSeek = useExactFrameSeek,
                bitRate = 1_400_000,
                splitPointRatio = splitPointRatio,
                outputFile = rawVideoFile,
                isActiveCheck = scopeActiveCheck,
                onProgress = onProgress
            )
        }

        try { retriever?.release() } catch (_: Exception) {}
        try { sourceImageBitmap?.recycle() } catch (_: Exception) {}
        try { secondaryRetriever?.release() } catch (_: Exception) {}
        try { secondaryImageBitmap?.recycle() } catch (_: Exception) {}
        try { photoOverlayBitmap?.recycle() } catch (_: Exception) {}

        if (encodedOk && coroutineContext.isActive && rawVideoFile.exists() && rawVideoFile.length() > 1024L) {
            val trimStartMs = (videoDurationMs * trimStart).toLong()
            val trimEndMs = (videoDurationMs * trimEnd).toLong()
            val speedChanged = kotlin.math.abs(speedFactor - 1.0f) > 0.03f
            val isMuted = project.videoVolume <= 0.02f || project.audioVolumeBoost <= 0.02f || project.vnReversePlayback
            val voiceLayerUri = if (!project.voiceLayerUri.isNullOrBlank() && project.voiceLayerVolume > 0.02f) {
                try { Uri.parse(project.voiceLayerUri) } catch (_: Exception) { null }
            } else null
            val hasVoiceLayer = voiceLayerUri != null
            val needsAudioDsp = !isMuted && trimmedDurationMs <= 10 * 60_000L && (
                hasVoiceLayer ||
                    project.voiceChangerEffect != "NORMAL" ||
                    kotlin.math.abs(project.audioPitch - 1.0f) > 0.03f ||
                    kotlin.math.abs(project.audioVolumeBoost - 1.0f) > 0.05f ||
                    project.videoVolume < 0.96f ||
                    project.audioFadeIn ||
                    project.audioFadeOut ||
                    speedChanged
                )
            var audioMuxedOk = if (sourceVideoUri != null && !isMuted) {
                (if (needsAudioDsp) {
                    tryProcessAndMuxAudio(
                        context = context,
                        videoFile = rawVideoFile,
                        sourceAudioUri = sourceVideoUri,
                        outputFile = finalMuxedFile,
                        trimStartMs = trimStartMs,
                        trimEndMs = trimEndMs,
                        trimmedDurationMs = trimmedDurationMs,
                        speedFactor = speedFactor,
                        project = project,
                        extraVoiceUri = voiceLayerUri
                    )
                } else false) || (!speedChanged && !hasVoiceLayer && tryMuxWithSourceAudio(
                    context = context,
                    videoFile = rawVideoFile,
                    sourceAudioUri = sourceVideoUri,
                    outputFile = finalMuxedFile,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    trimmedDurationMs = trimmedDurationMs
                )) || (!needsAudioDsp && tryProcessAndMuxAudio(
                    context = context,
                    videoFile = rawVideoFile,
                    sourceAudioUri = sourceVideoUri,
                    outputFile = finalMuxedFile,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    trimmedDurationMs = trimmedDurationMs,
                    speedFactor = speedFactor,
                    project = project,
                    extraVoiceUri = voiceLayerUri
                ))
            } else if (voiceLayerUri != null) {
                tryProcessAndMuxAudio(
                    context = context,
                    videoFile = rawVideoFile,
                    sourceAudioUri = voiceLayerUri,
                    outputFile = finalMuxedFile,
                    trimStartMs = 0L,
                    trimEndMs = trimmedDurationMs,
                    trimmedDurationMs = trimmedDurationMs,
                    speedFactor = 1.0f,
                    project = project.copy(videoVolume = project.voiceLayerVolume, vnReversePlayback = false),
                    extraVoiceUri = null
                )
            } else false

            if (!audioMuxedOk && !isMuted && project.voiceChangerEffect != "NORMAL" && project.headline.isNotBlank()) {
                val ttsWavFile = File(context.cacheDir, "hk_tts_vo_${System.currentTimeMillis()}.wav")
                val scriptToSpeak = listOf(project.category, project.headline, project.subHeadline)
                    .filter { it.isNotBlank() }
                    .joinToString(". ")
                val ttsOk = com.example.audio.NewsAudioEffects.synthesizeVoiceoverWav(
                    context = context,
                    text = scriptToSpeak,
                    effectId = project.voiceChangerEffect,
                    pitch = project.audioPitch,
                    outFile = ttsWavFile
                )
                audioMuxedOk = if (ttsOk && ttsWavFile.exists() && ttsWavFile.length() > 1024L) {
                    tryProcessAndMuxWavFile(
                        videoFile = rawVideoFile,
                        wavFile = ttsWavFile,
                        outputFile = finalMuxedFile,
                        maxDurationMs = trimmedDurationMs,
                        project = project
                    )
                } else false
                ttsWavFile.delete()
            }

            val fileToSave = if (audioMuxedOk && finalMuxedFile.exists() && finalMuxedFile.length() > 1024L) {
                rawVideoFile.delete()
                finalMuxedFile
            } else {
                finalMuxedFile.delete()
                rawVideoFile
            }

            val savedUri = GalleryMediaSaver.saveLocalFileToVideoGallery(
                context = context,
                sourceFile = fileToSave,
                title = project.headline.ifBlank { "HK NEWS" }
            )
            rawVideoFile.delete()
            finalMuxedFile.delete()
            return@withContext savedUri
        } else {
            rawVideoFile.delete()
            finalMuxedFile.delete()
            if (coroutineContext.isActive && sourceVideoUri != null) {
                return@withContext GalleryMediaSaver.saveVideoToGallery(context, sourceVideoUri, project.headline)
            }
            return@withContext null
        }
    }

    private fun resolveAlignedDimensions(aspectPreset: String, resolution: String): Pair<Int, Int> {
        val raw = when (aspectPreset) {
            "9:16" -> when (resolution) {
                "1080p" -> 1088 to 1920
                "720p" -> 720 to 1280
                else -> 480 to 864
            }
            "1:1" -> when (resolution) {
                "1080p" -> 1088 to 1088
                "720p" -> 720 to 720
                else -> 480 to 480
            }
            "4:5" -> when (resolution) {
                "1080p" -> 864 to 1088
                "720p" -> 640 to 800
                else -> 480 to 608
            }
            else -> when (resolution) {
                "1080p" -> 1920 to 1088
                "720p" -> 1280 to 720
                else -> 864 to 480
            }
        }
        // Guarantee multiples of 16 for universal MediaCodec H.264 compatibility
        val w = (raw.first / 16) * 16
        val h = (raw.second / 16) * 16
        return w.coerceAtLeast(320) to h.coerceAtLeast(320)
    }

    private fun loadBitmapFromUri(context: Context, uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && uri.scheme != "file") {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val maxDim = 1280
                    if (info.size.width > maxDim || info.size.height > maxDim) {
                        val ratio = minOf(maxDim.toFloat() / info.size.width, maxDim.toFloat() / info.size.height)
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } else {
                val stream = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                    File(uri.path!!).inputStream()
                } else {
                    context.contentResolver.openInputStream(uri)
                }
                stream?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun resolveExportLogoBitmap(context: Context, project: NewsProject, logoSize: Int): Bitmap? {
        if (!project.customLogoUri.isNullOrBlank()) {
            try {
                val uri = Uri.parse(project.customLogoUri)
                val customBmp = loadBitmapFromUri(context, uri)
                if (customBmp != null) return customBmp
            } catch (_: Exception) {}
        }
        val logoDrawable = ContextCompat.getDrawable(context, R.drawable.hk_news_logo)
        return logoDrawable?.toBitmap(logoSize, logoSize)
    }

    private fun computeCenterCropSrcRect(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Float,
        dstHeight: Float,
        cLeft: Float,
        cTop: Float,
        cRight: Float,
        cBottom: Float,
        totalZoom: Float,
        panX: Float,
        panY: Float
    ): Rect {
        val baseX = srcWidth * cLeft.coerceIn(0f, 0.4f)
        val baseY = srcHeight * cTop.coerceIn(0f, 0.4f)
        val usableW = (srcWidth * (1f - cLeft - cRight)).coerceAtLeast(16f)
        val usableH = (srcHeight * (1f - cTop - cBottom)).coerceAtLeast(16f)

        val targetRatio = (dstWidth / dstHeight.coerceAtLeast(1f)).coerceIn(0.2f, 5f)
        val usableRatio = (usableW / usableH).coerceIn(0.2f, 5f)

        val fitW: Float
        val fitH: Float
        if (usableRatio > targetRatio) {
            fitH = usableH
            fitW = (fitH * targetRatio).coerceAtMost(usableW)
        } else {
            fitW = usableW
            fitH = (fitW / targetRatio).coerceAtMost(usableH)
        }

        val cropW = (fitW / totalZoom.coerceIn(1f, 4f)).toInt().coerceAtLeast(8)
        val cropH = (fitH / totalZoom.coerceIn(1f, 4f)).toInt().coerceAtLeast(8)

        val maxShiftX = (usableW - cropW).coerceAtLeast(0f)
        val maxShiftY = (usableH - cropH).coerceAtLeast(0f)
        val panXFactor = (0.5f - panX.coerceIn(-1f, 1f) * 0.5f).coerceIn(0f, 1f)
        val panYFactor = (0.5f - panY.coerceIn(-1f, 1f) * 0.5f).coerceIn(0f, 1f)

        val cropX = (baseX + maxShiftX * panXFactor).toInt().coerceIn(0, (srcWidth - cropW).coerceAtLeast(0))
        val cropY = (baseY + maxShiftY * panYFactor).toInt().coerceIn(0, (srcHeight - cropH).coerceAtLeast(0))
        return Rect(
            cropX,
            cropY,
            (cropX + cropW).coerceAtMost(srcWidth),
            (cropY + cropH).coerceAtMost(srcHeight)
        )
    }

    private data class EncoderCandidate(
        val codecName: String?,
        val colorFormat: Int,
        val useSurfaceApi: Boolean = false,
        val useImageApi: Boolean = false
    )

    private fun buildEncoderCandidates(): List<EncoderCandidate> {
        val candidates = mutableListOf<EncoderCandidate>()
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val avcInfos = list.codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            }
            // Prefer hardware encoders first, then software encoders (e.g. c2.android.avc.encoder / OMX.google.h264.encoder)
            val sortedInfos = avcInfos.sortedBy { info ->
                val n = info.name.lowercase()
                if (n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.contains("sw")) 1 else 0
            }
            for (info in sortedInfos) {
                val caps = try {
                    info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } catch (_: Exception) { null } ?: continue

                val formats = caps.colorFormats
                if (formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)) {
                    candidates.add(EncoderCandidate(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface, useSurfaceApi = true))
                }
                if (formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) {
                    candidates.add(EncoderCandidate(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible, useSurfaceApi = false, useImageApi = true))
                }
                if (formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)) {
                    candidates.add(EncoderCandidate(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar, useSurfaceApi = false, useImageApi = false))
                }
                if (formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)) {
                    candidates.add(EncoderCandidate(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, useSurfaceApi = false, useImageApi = false))
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // Guaranteed generic fallbacks if list inspection yielded nothing
        if (candidates.isEmpty()) {
            candidates.add(EncoderCandidate(null, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface, useSurfaceApi = true))
            candidates.add(EncoderCandidate(null, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible, useSurfaceApi = false, useImageApi = true))
            candidates.add(EncoderCandidate(null, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar, useSurfaceApi = false, useImageApi = false))
            candidates.add(EncoderCandidate(null, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, useSurfaceApi = false, useImageApi = false))
        }
        return candidates.distinct()
    }

    private fun encodeVideoWithFallbackCodecs(
        context: Context,
        project: NewsProject,
        retriever: MediaMetadataRetriever?,
        sourceImageBitmap: Bitmap?,
        secondaryRetriever: MediaMetadataRetriever?,
        secondaryDurationMs: Long,
        secondaryImageBitmap: Bitmap?,
        photoOverlayBitmap: Bitmap?,
        totalFrames: Int,
        videoDurationMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        frameRate: Int,
        iFrameIntervalSec: Int,
        minSampleStepUs: Long,
        useExactFrameSeek: Boolean,
        bitRate: Int,
        splitPointRatio: Float?,
        outputFile: File,
        isActiveCheck: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Boolean {
        val candidates = buildEncoderCandidates()
        for (candidate in candidates) {
            if (!isActiveCheck()) return false
            if (outputFile.exists()) outputFile.delete()
            val ok = if (candidate.useSurfaceApi) {
                encodeVideoWithSurface(
                    context = context,
                    project = project,
                    retriever = retriever,
                    sourceImageBitmap = sourceImageBitmap,
                    secondaryRetriever = secondaryRetriever,
                    secondaryDurationMs = secondaryDurationMs,
                    secondaryImageBitmap = secondaryImageBitmap,
                    photoOverlayBitmap = photoOverlayBitmap,
                    totalFrames = totalFrames,
                    videoDurationMs = videoDurationMs,
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    frameRate = frameRate,
                    iFrameIntervalSec = iFrameIntervalSec,
                    minSampleStepUs = minSampleStepUs,
                    useExactFrameSeek = useExactFrameSeek,
                    bitRate = bitRate,
                    splitPointRatio = splitPointRatio,
                    candidate = candidate,
                    outputFile = outputFile,
                    isActiveCheck = isActiveCheck,
                    onProgress = onProgress
                )
            } else {
                encodeVideoWithFrame(
                    context = context,
                    project = project,
                    retriever = retriever,
                    sourceImageBitmap = sourceImageBitmap,
                    secondaryRetriever = secondaryRetriever,
                    secondaryDurationMs = secondaryDurationMs,
                    secondaryImageBitmap = secondaryImageBitmap,
                    photoOverlayBitmap = photoOverlayBitmap,
                    totalFrames = totalFrames,
                    videoDurationMs = videoDurationMs,
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    frameRate = frameRate,
                    iFrameIntervalSec = iFrameIntervalSec,
                    minSampleStepUs = minSampleStepUs,
                    useExactFrameSeek = useExactFrameSeek,
                    bitRate = bitRate,
                    splitPointRatio = splitPointRatio,
                    candidate = candidate,
                    outputFile = outputFile,
                    isActiveCheck = isActiveCheck,
                    onProgress = onProgress
                )
            }
            if (ok && outputFile.exists() && outputFile.length() > 1024L) {
                return true
            }
        }
        return false
    }

    private fun encodeVideoWithSurface(
        context: Context,
        project: NewsProject,
        retriever: MediaMetadataRetriever?,
        sourceImageBitmap: Bitmap?,
        secondaryRetriever: MediaMetadataRetriever?,
        secondaryDurationMs: Long,
        secondaryImageBitmap: Bitmap?,
        photoOverlayBitmap: Bitmap?,
        totalFrames: Int,
        videoDurationMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        frameRate: Int,
        iFrameIntervalSec: Int,
        minSampleStepUs: Long,
        useExactFrameSeek: Boolean,
        bitRate: Int,
        splitPointRatio: Float?,
        candidate: EncoderCandidate,
        outputFile: File,
        isActiveCheck: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var inputSurface: android.view.Surface? = null
        var isMuxerStarted = false
        var trackIndex = -1
        var samplesWritten = 0
        val frameCache = FrameSourceCache(minSampleStepUs, useExactFrameSeek)
        val secondaryCache = FrameSourceCache(maxOf(minSampleStepUs, 200_000L), useExactFrameSeek)

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoWidth, videoHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSec)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

            codec = if (candidate.codecName != null) {
                MediaCodec.createByCodecName(candidate.codecName)
            } else {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val logoSize = if (videoWidth <= 864) 110 else 160
            val logoBitmap = resolveExportLogoBitmap(context, project, logoSize)

            val bufferInfo = MediaCodec.BufferInfo()
            val frameDurationUs = 1_000_000L / frameRate.coerceAtLeast(1)

            for (frameIndex in 0 until totalFrames) {
                if (!isActiveCheck()) return false
                val canvas = inputSurface.lockCanvas(null)
                try {
                    renderCompositeFrame(
                        canvas = canvas,
                        project = project,
                        retriever = retriever,
                        frameCache = frameCache,
                        sourceImageBitmap = sourceImageBitmap,
                        secondaryRetriever = secondaryRetriever,
                        secondaryDurationMs = secondaryDurationMs,
                        secondaryCache = secondaryCache,
                        secondaryImageBitmap = secondaryImageBitmap,
                        photoOverlayBitmap = photoOverlayBitmap,
                        logoBitmap = logoBitmap,
                        frameIndex = frameIndex,
                        totalFrames = totalFrames,
                        frameRate = frameRate,
                        videoDurationMs = videoDurationMs,
                        videoWidth = videoWidth,
                        videoHeight = videoHeight,
                        splitPointRatio = splitPointRatio
                    )
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }

                val res = drainCodec(
                    codec = codec,
                    muxer = muxer,
                    bufferInfo = bufferInfo,
                    muxerStarted = isMuxerStarted,
                    currentTrackIndex = trackIndex,
                    endOfStream = false,
                    overridePtsStartSample = samplesWritten,
                    frameDurationUs = frameDurationUs
                )
                isMuxerStarted = res.first
                trackIndex = res.second
                samplesWritten += res.third

                onProgress(0.1f + (frameIndex.toFloat() / totalFrames) * 0.8f)
            }

            codec.signalEndOfInputStream()
            val finalRes = drainCodec(
                codec = codec,
                muxer = muxer,
                bufferInfo = bufferInfo,
                muxerStarted = isMuxerStarted,
                currentTrackIndex = trackIndex,
                endOfStream = true,
                overridePtsStartSample = samplesWritten,
                frameDurationUs = frameDurationUs
            )
            isMuxerStarted = finalRes.first
            trackIndex = finalRes.second
            samplesWritten += finalRes.third

            return (isMuxerStarted && samplesWritten > 0)
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        } finally {
            frameCache.release()
            secondaryCache.release()
            try { inputSurface?.release() } catch (_: Exception) {}
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {}
            try {
                if (isMuxerStarted && samplesWritten > 0) {
                    muxer?.stop()
                }
                muxer?.release()
            } catch (_: Exception) {}
        }
    }

    private fun encodeVideoWithFrame(
        context: Context,
        project: NewsProject,
        retriever: MediaMetadataRetriever?,
        sourceImageBitmap: Bitmap?,
        secondaryRetriever: MediaMetadataRetriever?,
        secondaryDurationMs: Long,
        secondaryImageBitmap: Bitmap?,
        photoOverlayBitmap: Bitmap?,
        totalFrames: Int,
        videoDurationMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        frameRate: Int,
        iFrameIntervalSec: Int,
        minSampleStepUs: Long,
        useExactFrameSeek: Boolean,
        bitRate: Int,
        splitPointRatio: Float?,
        candidate: EncoderCandidate,
        outputFile: File,
        isActiveCheck: () -> Boolean,
        onProgress: (Float) -> Unit
    ): Boolean {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var isMuxerStarted = false
        var trackIndex = -1
        var samplesWritten = 0
        var frameBitmap: Bitmap? = null
        val frameCache = FrameSourceCache(minSampleStepUs, useExactFrameSeek)
        val secondaryCache = FrameSourceCache(maxOf(minSampleStepUs, 200_000L), useExactFrameSeek)

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, videoWidth, videoHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, candidate.colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSec)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

            codec = if (candidate.codecName != null) {
                MediaCodec.createByCodecName(candidate.codecName)
            } else {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            frameBitmap = Bitmap.createBitmap(videoWidth, videoHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frameBitmap)
            val argbPixels = IntArray(videoWidth * videoHeight)
            val yuvBuffer = ByteArray(videoWidth * videoHeight * 3 / 2)

            val logoSize = if (videoWidth <= 864) 110 else 160
            val logoBitmap = resolveExportLogoBitmap(context, project, logoSize)

            val bufferInfo = MediaCodec.BufferInfo()

            for (frameIndex in 0 until totalFrames) {
                if (!isActiveCheck()) return false
                renderCompositeFrame(
                    canvas = canvas,
                    project = project,
                    retriever = retriever,
                    frameCache = frameCache,
                    sourceImageBitmap = sourceImageBitmap,
                    secondaryRetriever = secondaryRetriever,
                    secondaryDurationMs = secondaryDurationMs,
                    secondaryCache = secondaryCache,
                    secondaryImageBitmap = secondaryImageBitmap,
                    photoOverlayBitmap = photoOverlayBitmap,
                    logoBitmap = logoBitmap,
                    frameIndex = frameIndex,
                    totalFrames = totalFrames,
                    frameRate = frameRate,
                    videoDurationMs = videoDurationMs,
                    videoWidth = videoWidth,
                    videoHeight = videoHeight,
                    splitPointRatio = splitPointRatio
                )

                // 3. Extract ARGB pixels
                frameBitmap.getPixels(argbPixels, 0, videoWidth, 0, 0, videoWidth, videoHeight)

                // 4. Acquire input buffer (bounded wait so last frame ALWAYS gets EOS queued)
                val isLastFrame = (frameIndex == totalFrames - 1)
                var inputBufferIndex = -1
                var waitTries = 0
                while (inputBufferIndex < 0 && waitTries < 60) {
                    inputBufferIndex = codec.dequeueInputBuffer(10_000)
                    if (inputBufferIndex < 0) {
                        val res = drainCodec(codec, muxer, bufferInfo, isMuxerStarted, trackIndex, false)
                        isMuxerStarted = res.first
                        trackIndex = res.second
                        samplesWritten += res.third
                        waitTries++
                    }
                }

                if (inputBufferIndex >= 0) {
                    val ptsUs = (frameIndex * 1_000_000L) / frameRate
                    val flags = if (isLastFrame) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    var inputImage: Image? = null
                    if (candidate.useImageApi) {
                        inputImage = try { codec.getInputImage(inputBufferIndex) } catch (_: Exception) { null }
                    }

                    if (inputImage != null) {
                        fillYuvImage(inputImage, argbPixels, videoWidth, videoHeight)
                        try { inputImage.close() } catch (_: Exception) {}
                        val bufSize = codec.getInputBuffer(inputBufferIndex)?.capacity() ?: yuvBuffer.size
                        codec.queueInputBuffer(inputBufferIndex, 0, bufSize, ptsUs, flags)
                    } else {
                        if (candidate.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                            encodeYUV420Planar(yuvBuffer, argbPixels, videoWidth, videoHeight)
                        } else {
                            encodeYUV420SP(yuvBuffer, argbPixels, videoWidth, videoHeight)
                        }
                        val inputBuffer = codec.getInputBuffer(inputBufferIndex)
                        inputBuffer?.clear()
                        val bytesToWrite = minOf(yuvBuffer.size, inputBuffer?.remaining() ?: yuvBuffer.size)
                        inputBuffer?.put(yuvBuffer, 0, bytesToWrite)
                        codec.queueInputBuffer(inputBufferIndex, 0, bytesToWrite, ptsUs, flags)
                    }
                }

                // 5. Drain encoded data into MediaMuxer
                val res = drainCodec(codec, muxer, bufferInfo, isMuxerStarted, trackIndex, false)
                isMuxerStarted = res.first
                trackIndex = res.second
                samplesWritten += res.third

                onProgress(0.1f + (frameIndex.toFloat() / totalFrames) * 0.8f)
            }

            // Drain remaining frames until EOS (with timeout guard)
            val finalRes = drainCodec(codec, muxer, bufferInfo, isMuxerStarted, trackIndex, true)
            isMuxerStarted = finalRes.first
            trackIndex = finalRes.second
            samplesWritten += finalRes.third

            return (isMuxerStarted && samplesWritten > 0)
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        } finally {
            frameCache.release()
            secondaryCache.release()
            try { frameBitmap?.recycle() } catch (_: Exception) {}
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {}
            try {
                if (isMuxerStarted && samplesWritten > 0) {
                    muxer?.stop()
                }
                muxer?.release()
            } catch (_: Exception) {}
        }
    }

    private fun renderCompositeFrame(
        canvas: Canvas,
        project: NewsProject,
        retriever: MediaMetadataRetriever?,
        frameCache: FrameSourceCache,
        sourceImageBitmap: Bitmap?,
        secondaryRetriever: MediaMetadataRetriever? = null,
        secondaryDurationMs: Long = 0L,
        secondaryCache: FrameSourceCache? = null,
        secondaryImageBitmap: Bitmap? = null,
        photoOverlayBitmap: Bitmap? = null,
        logoBitmap: Bitmap?,
        frameIndex: Int,
        totalFrames: Int,
        frameRate: Int = 15,
        videoDurationMs: Long,
        videoWidth: Int,
        videoHeight: Int,
        splitPointRatio: Float? = null
    ) {
        val baseProgress = frameIndex.toFloat() / totalFrames.coerceAtLeast(1)
        val curveProgress = when (project.vnSpeedCurve) {
            "MONTAGE" -> if (baseProgress < 0.5f) baseProgress * 1.4f else 0.7f + (baseProgress - 0.5f) * 0.6f
            "HERO" -> if (baseProgress in 0.3f..0.7f) 0.3f + (baseProgress - 0.3f) * 0.35f else baseProgress
            "BULLET" -> if (baseProgress in 0.25f..0.75f) 0.25f + (baseProgress - 0.25f) * 0.2f else baseProgress
            "FLASH_IN" -> (baseProgress * baseProgress)
            "FLASH_OUT" -> 1f - (1f - baseProgress) * (1f - baseProgress)
            else -> baseProgress
        }.coerceIn(0f, 1f)

        val trimStart = project.videoTrimStart.coerceIn(0f, 0.95f)
        val trimEnd = project.videoTrimEnd.coerceIn(trimStart + 0.02f, 1.0f)
        val trimProgress = trimStart + (trimEnd - trimStart) * curveProgress
        val effectiveTimeUs = when {
            project.vnFreezeFrameActive -> ((trimStart + trimEnd) * 0.5f * videoDurationMs * 1000L).toLong()
            project.vnReversePlayback -> ((trimEnd - (trimEnd - trimStart) * curveProgress) * videoDurationMs * 1000L).toLong()
            else -> (trimProgress * videoDurationMs * 1000L).toLong()
        }

        val canvasBgColor = when (project.vnBackgroundStyle) {
            "NAVY_STUDIO" -> android.graphics.Color.parseColor("#0A192F")
            "CRIMSON_NEWS" -> android.graphics.Color.parseColor("#3E0B12")
            "GOLD_ROYAL" -> android.graphics.Color.parseColor("#3B2F08")
            "GRADIENT_DARK" -> android.graphics.Color.parseColor("#0D1B2A")
            else -> android.graphics.Color.BLACK
        }
        canvas.drawColor(canvasBgColor)

        var bgFrame: Bitmap? = null
        if (retriever != null) {
            bgFrame = frameCache.getFrame(retriever, effectiveTimeUs)
        } else if (sourceImageBitmap != null && !sourceImageBitmap.isRecycled) {
            bgFrame = sourceImageBitmap
        }

        val borderPx = project.vnBorderWidthDp * (videoWidth / 360f)
        val innerRect = RectF(
            borderPx,
            borderPx,
            (videoWidth - borderPx).coerceAtLeast(borderPx + 10f),
            (videoHeight - borderPx).coerceAtLeast(borderPx + 10f)
        )

        // Draw studio backdrop behind Chroma Key foreground if enabled
        if (project.chromaKeyEnabled || bgFrame == null) {
            drawStudioBackdrop(canvas, frameIndex, totalFrames, videoWidth, videoHeight)
        }

        // In/Out Animation & Split Transition curves (matching NewsOverlayFrame)
        val inT = if (baseProgress < 0.14f) (baseProgress / 0.14f).coerceIn(0f, 1f) else 1f
        val outT = if (baseProgress > 0.86f) ((1f - baseProgress) / 0.14f).coerceIn(0f, 1f) else 1f
        val inScale = if (project.inAnimation == "POP_UP") 0.55f + 0.45f * inT else 1f
        val inTx = if (project.inAnimation == "SLIDE_RIGHT") -(1f - inT) * videoWidth else 0f
        val inTy = if (project.inAnimation == "SLIDE_UP") (1f - inT) * videoHeight else 0f
        val outTx = if (project.outAnimation == "SLIDE_LEFT") -(1f - outT) * videoWidth else 0f
        val outTy = if (project.outAnimation == "SLIDE_DOWN") (1f - outT) * videoHeight else 0f
        val inRot = if (project.inAnimation == "SPIN_CLOCKWISE") (1f - inT) * -360f else 0f
        val inAlpha = if (project.inAnimation == "FADE_IN") inT else 1f
        val outAlpha = if (project.outAnimation == "FADE_OUT") outT else 1f
        val transCenter = splitPointRatio ?: 0.06f
        val distToTrans = kotlin.math.abs(baseProgress - transCenter)
        val splitWindow = if (project.activeTransition != "NONE" && distToTrans < 0.07f) {
            (1f - (distToTrans / 0.07f)).coerceIn(0f, 1f)
        } else 0f
        val transScale = when (project.activeTransition) {
            "ZOOM_BURST" -> 1f + splitWindow * 0.35f
            "CUBE_ROTATE" -> 1f - splitWindow * 0.25f
            "3D_NEWS_FLIP" -> 1f - splitWindow * 0.15f
            else -> 1f
        }
        val transRot = when (project.activeTransition) {
            "3D_NEWS_FLIP" -> splitWindow * 18f
            "CUBE_ROTATE" -> splitWindow * -14f
            else -> 0f
        }
        val transAlpha = if (project.activeTransition == "CROSSFADE") (1f - splitWindow * 0.65f) else 1f

        canvas.save()
        val fxPhase = ((frameIndex % 18) / 18f)
        val fxScale = when (project.vnMotionFx) {
            "ZOOM_PULSE" -> 1f + (kotlin.math.sin(fxPhase * Math.PI * 2).toFloat() * 0.04f + 0.04f)
            "EXPANSION" -> 1f + fxPhase * 0.12f
            "JITTER" -> if (frameIndex % 4 < 2) 1.04f else 1.0f
            else -> 1f
        } * inScale * transScale
        val wipeTx = if (project.activeTransition == "WIPE_RIGHT") splitWindow * videoWidth * 0.25f else 0f
        val fxTx = (if (project.vnMotionFx == "SHAKE") kotlin.math.sin(fxPhase * Math.PI * 4).toFloat() * 10f else 0f) + inTx + outTx + wipeTx
        val fxTy = (if (project.vnMotionFx == "SHAKE") kotlin.math.cos(fxPhase * Math.PI * 4).toFloat() * 7f else 0f) + inTy + outTy

        canvas.translate(videoWidth / 2f + fxTx, videoHeight / 2f + fxTy)
        canvas.rotate(project.vnRotationDegrees + inRot + transRot)
        canvas.scale(
            if (project.vnMirrorHorizontal) -fxScale else fxScale,
            if (project.vnFlipVertical) -fxScale else fxScale
        )
        canvas.translate(-videoWidth / 2f, -videoHeight / 2f)

        val isSplitMode = project.layoutMode == "SPLIT_SCREEN"
        val primaryDstRect = if (isSplitMode) {
            RectF(innerRect.left, innerRect.top, innerRect.centerX() - 2f, innerRect.bottom)
        } else {
            innerRect
        }

        val secTimeUs = if (secondaryDurationMs > 0L) {
            effectiveTimeUs % (secondaryDurationMs * 1000L)
        } else effectiveTimeUs
        val secondaryFrame: Bitmap? = if (project.layoutMode == "SPLIT_SCREEN" || project.layoutMode == "PIP_CORNER") {
            when {
                secondaryRetriever != null && secondaryCache != null ->
                    secondaryCache.getFrame(secondaryRetriever, secTimeUs)
                secondaryImageBitmap != null && !secondaryImageBitmap.isRecycled ->
                    secondaryImageBitmap
                else -> null
            }
        } else null

        if (bgFrame != null) {
            val panZoomScale = if (project.panZoomLocked) {
                project.panZoomStartScale
            } else {
                project.panZoomStartScale + (project.panZoomEndScale - project.panZoomStartScale) * baseProgress
            }.coerceIn(1.0f, 2.5f)
            val effCropZoom = maxOf(
                project.videoCropZoom.coerceIn(1.0f, 3.0f),
                1f + maxOf(kotlin.math.abs(project.videoCropPanX), kotlin.math.abs(project.videoCropPanY)) * 0.45f
            )
            val totalZoom = (panZoomScale * effCropZoom).coerceIn(1.0f, 4.0f)

            val srcRect = computeCenterCropSrcRect(
                srcWidth = bgFrame.width,
                srcHeight = bgFrame.height,
                dstWidth = primaryDstRect.width(),
                dstHeight = primaryDstRect.height(),
                cLeft = project.videoCropLeft,
                cTop = project.videoCropTop,
                cRight = project.videoCropRight,
                cBottom = project.videoCropBottom,
                totalZoom = totalZoom,
                panX = project.videoCropPanX,
                panY = project.videoCropPanY
            )

            val cm = buildExportColorMatrix(project)
            val combinedAlpha = (project.vnVideoOpacity.coerceIn(0.2f, 1.0f) * inAlpha * outAlpha * transAlpha).coerceIn(0.05f, 1.0f)
            val framePaint = Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(cm)
                alpha = (combinedAlpha * 255f).toInt()
                isFilterBitmap = true
            }

            if (project.chromaKeyEnabled) {
                val keyedBmp = applyChromaKeyMask(
                    src = bgFrame,
                    srcRect = srcRect,
                    dstW = videoWidth.coerceAtMost(640),
                    dstH = videoHeight.coerceAtMost(640),
                    keyHex = project.chromaKeyColor,
                    similarity = project.chromaKeySimilarity
                )
                canvas.drawBitmap(keyedBmp, null, primaryDstRect, framePaint)
                keyedBmp.recycle()
            } else {
                canvas.drawBitmap(bgFrame, srcRect, primaryDstRect, framePaint)
            }
        }

        // Split Screen right pane or PIP floating window
        if (isSplitMode) {
            val rightRect = RectF(innerRect.centerX() + 2f, innerRect.top, innerRect.right, innerRect.bottom)
            if (secondaryFrame != null) {
                val secSrc = computeCenterCropSrcRect(
                    srcWidth = secondaryFrame.width,
                    srcHeight = secondaryFrame.height,
                    dstWidth = rightRect.width(),
                    dstHeight = rightRect.height(),
                    cLeft = 0f, cTop = 0f, cRight = 0f, cBottom = 0f,
                    totalZoom = 1f, panX = 0f, panY = 0f
                )
                canvas.drawBitmap(secondaryFrame, secSrc, rightRect, Paint().apply { isFilterBitmap = true })
            } else {
                val splitPlaceholder = Paint().apply { color = android.graphics.Color.parseColor("#131D31") }
                canvas.drawRect(rightRect, splitPlaceholder)
            }
            val dividerPaint = Paint().apply { color = android.graphics.Color.parseColor("#FFD54F") }
            canvas.drawRect(innerRect.centerX() - 2f, innerRect.top, innerRect.centerX() + 2f, innerRect.bottom, dividerPaint)
        } else if (project.layoutMode == "PIP_CORNER") {
            val pipW = (videoWidth * 0.28f).coerceIn(130f, 360f)
            val pipH = pipW * (9f / 16f)
            val pipLeft = videoWidth - pipW - (videoWidth * 0.03f)
            val pipTop = (videoHeight - pipH) * 0.44f
            val pipRect = RectF(pipLeft, pipTop, pipLeft + pipW, pipTop + pipH)
            canvas.drawRoundRect(
                RectF(pipLeft - 3f, pipTop - 3f, pipLeft + pipW + 3f, pipTop + pipH + 3f),
                10f, 10f,
                Paint().apply { color = android.graphics.Color.parseColor("#0D1528") }
            )
            if (secondaryFrame != null) {
                val secSrc = computeCenterCropSrcRect(
                    srcWidth = secondaryFrame.width,
                    srcHeight = secondaryFrame.height,
                    dstWidth = pipRect.width(),
                    dstHeight = pipRect.height(),
                    cLeft = 0f, cTop = 0f, cRight = 0f, cBottom = 0f,
                    totalZoom = 1f, panX = 0f, panY = 0f
                )
                canvas.save()
                val clipPath = Path().apply { addRoundRect(pipRect, 8f, 8f, Path.Direction.CW) }
                canvas.clipPath(clipPath)
                canvas.drawBitmap(secondaryFrame, secSrc, pipRect, Paint().apply { isFilterBitmap = true })
                canvas.restore()
            } else {
                canvas.drawRoundRect(pipRect, 8f, 8f, Paint().apply { color = android.graphics.Color.parseColor("#1E293B") })
            }
            canvas.drawRoundRect(
                pipRect, 8f, 8f,
                Paint().apply {
                    color = android.graphics.Color.parseColor("#FFD54F")
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                }
            )
            val pipTagRect = RectF(pipLeft, pipTop, pipLeft + pipW * 0.34f, pipTop + 24f)
            canvas.drawRoundRect(pipTagRect, 4f, 4f, Paint().apply { color = android.graphics.Color.parseColor("#D50000") })
            canvas.drawText(
                "लाइव",
                pipLeft + 8f,
                pipTop + 17f,
                Paint().apply { color = android.graphics.Color.WHITE; textSize = 14f; isFakeBoldText = true; isAntiAlias = true }
            )
        }
        canvas.restore()

        // Independent Photo-on-Video Overlay Layer (works alongside Fullscreen, Split, and PIP)
        if (photoOverlayBitmap != null && !photoOverlayBitmap.isRecycled) {
            val scale = project.photoOverlayScale.coerceIn(0.4f, 2.2f)
            val phW = (videoWidth * 0.22f * scale).coerceIn(72f, videoWidth * 0.65f)
            val phH = phW * 0.72f
            val phLeft = (videoWidth * 0.04f) + (project.photoOverlayOffsetX * (videoWidth / 360f))
            val phTop = ((videoHeight - phH) * 0.48f) + (project.photoOverlayOffsetY * (videoHeight / 640f))
            val phRect = RectF(phLeft, phTop, phLeft + phW, phTop + phH)
            val phAlpha = (project.photoOverlayOpacity.coerceIn(0.2f, 1.0f) * 255f).toInt()
            val phSrc = computeCenterCropSrcRect(
                srcWidth = photoOverlayBitmap.width,
                srcHeight = photoOverlayBitmap.height,
                dstWidth = phRect.width(),
                dstHeight = phRect.height(),
                cLeft = 0f, cTop = 0f, cRight = 0f, cBottom = 0f,
                totalZoom = 1f, panX = 0f, panY = 0f
            )
            canvas.save()
            val clipP = Path().apply { addRoundRect(phRect, 10f, 10f, Path.Direction.CW) }
            canvas.clipPath(clipP)
            canvas.drawBitmap(photoOverlayBitmap, phSrc, phRect, Paint().apply { alpha = phAlpha; isFilterBitmap = true })
            canvas.restore()
            canvas.drawRoundRect(
                phRect, 10f, 10f,
                Paint().apply {
                    color = android.graphics.Color.parseColor("#FFD54F")
                    style = Paint.Style.STROKE
                    strokeWidth = 3f
                    alpha = phAlpha
                    isAntiAlias = true
                }
            )
        }

        if (project.activeTransition == "GLITCH_TV" && splitWindow > 0.05f) {
            val gPaint1 = Paint().apply { color = 0x5500E5FF }
            val gPaint2 = Paint().apply { color = 0x55FF0055 }
            canvas.drawRect(0f, videoHeight * 0.3f, videoWidth.toFloat(), videoHeight * 0.36f, gPaint1)
            canvas.drawRect(0f, videoHeight * 0.62f, videoWidth.toFloat(), videoHeight * 0.67f, gPaint2)
        }

        // Preset & manual Crop matte bars (1:1, 4:5, 9:16, 4:3, 21:9)
        val pSide = when (project.videoCropPreset) {
            "1:1" -> 0.15f
            "4:5" -> 0.18f
            "9:16" -> 0.24f
            "4:3" -> 0.08f
            else -> 0f
        }
        val pVert = if (project.videoCropPreset == "21:9") 0.12f else 0f
        if (pSide > 0f || pVert > 0f) {
            val matte = Paint().apply { color = android.graphics.Color.BLACK }
            if (pSide > 0f) {
                val sidePx = videoWidth * pSide
                canvas.drawRect(0f, 0f, sidePx, videoHeight.toFloat(), matte)
                canvas.drawRect(videoWidth - sidePx, 0f, videoWidth.toFloat(), videoHeight.toFloat(), matte)
            }
            if (pVert > 0f) {
                val vertPx = videoHeight * pVert
                canvas.drawRect(0f, 0f, videoWidth.toFloat(), vertPx, matte)
                canvas.drawRect(0f, videoHeight - vertPx, videoWidth.toFloat(), videoHeight.toFloat(), matte)
            }
        }

        // Export Active VFX & Animation Filters + Flash Cut Motion FX
        drawExportAnimationFilter(canvas, project.activeAnimationFilter, frameIndex, totalFrames, videoWidth, videoHeight)
        drawExportVfxOverlay(canvas, project.activeVfx, frameIndex, videoWidth, videoHeight)
        if (project.vnMotionFx == "FLASH_CUT" && (frameIndex % 10) < 2) {
            canvas.drawColor(0x55FFFFFF)
        }

        when (project.vnMaskType) {
            "RECTANGLE" -> {
                val mattePaint = Paint().apply { color = android.graphics.Color.BLACK }
                val barH = videoHeight * 0.11f
                canvas.drawRect(0f, 0f, videoWidth.toFloat(), barH, mattePaint)
                canvas.drawRect(0f, videoHeight - barH, videoWidth.toFloat(), videoHeight.toFloat(), mattePaint)
            }
            "RADIAL", "LINEAR" -> {
                val vigPaint = Paint().apply {
                    shader = android.graphics.RadialGradient(
                        videoWidth / 2f, videoHeight / 2f, videoWidth * 0.65f,
                        intArrayOf(0x00000000, 0xBB000000.toInt()),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, videoWidth.toFloat(), videoHeight.toFloat(), vigPaint)
            }
        }

        if (project.vnVignette > 0.03f) {
            val alphaHex = ((project.vnVignette * 210f).toInt().coerceIn(0, 210) shl 24)
            val vigPaint = Paint().apply {
                shader = android.graphics.RadialGradient(
                    videoWidth / 2f, videoHeight / 2f, videoWidth * 0.65f,
                    intArrayOf(0x00000000, alphaHex),
                    null, Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, videoWidth.toFloat(), videoHeight.toFloat(), vigPaint)
        }

        if (borderPx > 1f) {
            val bColor = try {
                android.graphics.Color.parseColor(project.vnBorderColorHex)
            } catch (_: Exception) {
                android.graphics.Color.parseColor("#FFD54F")
            }
            val borderPaint = Paint().apply {
                color = bColor
                style = Paint.Style.STROKE
                strokeWidth = borderPx * 2f
            }
            canvas.drawRect(0f, 0f, videoWidth.toFloat(), videoHeight.toFloat(), borderPaint)
        }

        drawBroadcastOverlays(
            canvas = canvas,
            project = project,
            logoBitmap = logoBitmap,
            frameIndex = frameIndex,
            totalFrames = totalFrames,
            frameRate = frameRate,
            videoWidth = videoWidth,
            videoHeight = videoHeight
        )

        if (project.vnSubtitleText.isNotBlank()) {
            val subTextSize = if (videoWidth <= 864) 22f else 30f
            val subPaint = Paint().apply {
                color = if (project.vnSubtitleStyle == "YELLOW_BOLD") android.graphics.Color.parseColor("#FFD54F") else android.graphics.Color.WHITE
                textSize = subTextSize
                isFakeBoldText = true
                isAntiAlias = true
                textAlign = Paint.Align.CENTER
            }
            val subText = project.vnSubtitleText.take(60)
            val textW = subPaint.measureText(subText)
            val cx = videoWidth / 2f
            val cy = videoHeight * 0.62f
            if (project.vnSubtitleStyle != "MINIMAL") {
                val bgPaint = Paint().apply {
                    color = if (project.vnSubtitleStyle == "NEWS_BAR") android.graphics.Color.parseColor("#DD8E0000") else android.graphics.Color.parseColor("#BB000000")
                }
                canvas.drawRoundRect(
                    RectF(cx - textW / 2f - 18f, cy - subTextSize - 4f, cx + textW / 2f + 18f, cy + 12f),
                    8f, 8f, bgPaint
                )
            }
            canvas.drawText(subText, cx, cy, subPaint)
        }
    }

    private fun drainCodec(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        muxerStarted: Boolean,
        currentTrackIndex: Int,
        endOfStream: Boolean,
        overridePtsStartSample: Int = -1,
        frameDurationUs: Long = 0L
    ): Triple<Boolean, Int, Int> {
        var isStarted = muxerStarted
        var trackIdx = currentTrackIndex
        var samplesAdded = 0
        var emptyTries = 0

        while (emptyTries < 150) {
            val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break
                emptyTries++
            } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!isStarted) {
                    val newFormat = codec.outputFormat
                    trackIdx = muxer.addTrack(newFormat)
                    muxer.start()
                    isStarted = true
                }
            } else if (outputBufferIndex >= 0) {
                emptyTries = 0
                val encodedData = codec.getOutputBuffer(outputBufferIndex)
                if (encodedData != null && isStarted && trackIdx >= 0) {
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0
                    }
                    if (bufferInfo.size > 0) {
                        if (overridePtsStartSample >= 0 && frameDurationUs > 0L) {
                            bufferInfo.presentationTimeUs = (overridePtsStartSample + samplesAdded) * frameDurationUs
                        }
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIdx, encodedData, bufferInfo)
                        samplesAdded++
                    }
                }
                codec.releaseOutputBuffer(outputBufferIndex, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break
                }
            }
        }
        return Triple(isStarted, trackIdx, samplesAdded)
    }

    private fun tryMuxWithSourceAudio(
        context: Context,
        videoFile: File,
        sourceAudioUri: Uri,
        outputFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        trimmedDurationMs: Long
    ): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply {
                if (sourceAudioUri.scheme == "file" && !sourceAudioUri.path.isNullOrBlank()) {
                    setDataSource(sourceAudioUri.path!!)
                } else {
                    setDataSource(context, sourceAudioUri, null)
                }
            }

            var vTrackIdx = -1
            var vFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    vTrackIdx = i
                    vFormat = fmt
                    break
                }
            }

            var aTrackIdx = -1
            var aFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/mp4a-latm") || mime.startsWith("audio/aac")) {
                    aTrackIdx = i
                    aFormat = fmt
                    break
                }
            }

            if (vTrackIdx < 0 || vFormat == null || aTrackIdx < 0 || aFormat == null) {
                return false
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(vFormat)
            val muxAudioTrack = muxer.addTrack(aFormat)
            muxer.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()

            videoExtractor.selectTrack(vTrackIdx)
            while (true) {
                val size = videoExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = videoExtractor.sampleTime
                @Suppress("DEPRECATION")
                info.flags = videoExtractor.sampleFlags
                muxer.writeSampleData(muxVideoTrack, buffer, info)
                videoExtractor.advance()
            }

            val startUs = trimStartMs.coerceAtLeast(0L) * 1000L
            val endUs = trimEndMs.coerceAtLeast(trimStartMs + 1000L) * 1000L
            val maxOutputUs = trimmedDurationMs.coerceAtLeast(1000L) * 1000L
            audioExtractor.selectTrack(aTrackIdx)
            if (startUs > 0L) {
                audioExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            var firstAudioPts = -1L
            while (true) {
                val size = audioExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = audioExtractor.sampleTime
                if (pts < startUs) {
                    audioExtractor.advance()
                    continue
                }
                if (pts > endUs) break
                if (firstAudioPts < 0L) firstAudioPts = pts
                val outPts = (pts - firstAudioPts).coerceAtLeast(0L)
                if (outPts > maxOutputUs) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = outPts
                @Suppress("DEPRECATION")
                info.flags = audioExtractor.sampleFlags
                muxer.writeSampleData(muxAudioTrack, buffer, info)
                audioExtractor.advance()
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            try { videoExtractor?.release() } catch (_: Exception) {}
            try { audioExtractor?.release() } catch (_: Exception) {}
            try {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            } catch (_: Exception) {}
        }
    }

    internal fun buildExportColorMatrix(project: NewsProject): android.graphics.ColorMatrix {
        val cm = android.graphics.ColorMatrix()
        when (project.activeFilter) {
            "BW", "NOIR" -> cm.setSaturation(0f)
            "CINEMA" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.98f, 0.1f, 0.0f, 0f, 8f,
                        0.05f, 1.05f, 0.08f, 0f, 4f,
                        0.08f, 0.12f, 1.2f, 0f, 10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "WARM" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.18f, 0.12f, 0.0f, 0f, 16f,
                        0.05f, 1.06f, 0.0f, 0f, 6f,
                        0.0f, 0.0f, 0.86f, 0f, -12f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "VINTAGE" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.393f, 0.769f, 0.189f, 0f, 0f,
                        0.349f, 0.686f, 0.168f, 0f, 0f,
                        0.272f, 0.534f, 0.131f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "NIGHT_VISION" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.1f, 0.1f, 0.1f, 0f, 0f,
                        0.4f, 1.2f, 0.4f, 0f, 40f,
                        0.1f, 0.1f, 0.1f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "VIVID" -> cm.setSaturation(1.6f)
            "DRAMATIC" -> cm.setSaturation(0.4f)
            "BREAKING_ALERT" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.4f, 0.1f, 0.1f, 0f, 15f,
                        0.1f, 1.0f, 0.1f, 0f, 0f,
                        0.1f, 0.1f, 0.9f, 0f, -10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "COOL_STUDIO" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.9f, 0.0f, 0.1f, 0f, -10f,
                        0.0f, 1.0f, 0.1f, 0f, 0f,
                        0.1f, 0.2f, 1.3f, 0f, 25f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "GOLDEN_HOUR" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.2f, 0.2f, 0.0f, 0f, 20f,
                        0.1f, 1.1f, 0.0f, 0f, 10f,
                        0.0f, 0.0f, 0.8f, 0f, -20f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "CYBER" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.2f, 0.0f, 0.3f, 0f, 10f,
                        0.0f, 1.1f, 0.2f, 0f, 0f,
                        0.3f, 0.1f, 1.4f, 0f, 30f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "SAFFRON" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.3f, 0.1f, 0.0f, 0f, 25f,
                        0.1f, 1.0f, 0.0f, 0f, 5f,
                        0.0f, 0.0f, 0.7f, 0f, -15f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "CINE_TEAL" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.95f, 0.1f, 0.0f, 0f, 10f,
                        0.05f, 1.05f, 0.1f, 0f, 5f,
                        0.1f, 0.15f, 1.25f, 0f, 15f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "MOODY_NEWS" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        0.85f, 0.0f, 0.05f, 0f, -15f,
                        0.0f, 0.85f, 0.05f, 0f, -15f,
                        0.05f, 0.05f, 0.95f, 0f, -5f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "WARM_VLOG" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.2f, 0.1f, 0.0f, 0f, 15f,
                        0.05f, 1.08f, 0.0f, 0f, 8f,
                        0.0f, 0.0f, 0.85f, 0f, -10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            "FRESH_DAY" -> cm.postConcat(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1.05f, 0.05f, 0.0f, 0f, 12f,
                        0.0f, 1.15f, 0.05f, 0f, 14f,
                        0.0f, 0.05f, 1.1f, 0f, 10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        if (kotlin.math.abs(project.vnSaturation - 1.0f) > 0.02f) {
            val satCm = android.graphics.ColorMatrix().apply { setSaturation(project.vnSaturation.coerceIn(0f, 2f)) }
            cm.postConcat(satCm)
        }
        val c = (project.videoContrast + project.vnSharpen.coerceIn(0f, 1f) * 0.22f).coerceIn(0.5f, 2.5f)
        val b = project.videoBrightness * 255f
        val t = (128f * (1f - c)) + b
        val rWarm = if (project.vnWarmth > 0f) project.vnWarmth * 45f else 0f
        val bCool = if (project.vnWarmth < 0f) (-project.vnWarmth) * 45f else 0f
        cm.postConcat(
            android.graphics.ColorMatrix(
                floatArrayOf(
                    c, 0f, 0f, 0f, t + rWarm,
                    0f, c, 0f, 0f, t,
                    0f, 0f, c, 0f, t + bCool,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return cm
    }

    private fun applyChromaKeyMask(
        src: Bitmap,
        srcRect: Rect,
        dstW: Int,
        dstH: Int,
        keyHex: String,
        similarity: Float
    ): Bitmap {
        val w = dstW.coerceAtLeast(16)
        val h = dstH.coerceAtLeast(16)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val tmpCanvas = Canvas(out)
        tmpCanvas.drawBitmap(src, srcRect, Rect(0, 0, w, h), null)

        val targetColor = try {
            android.graphics.Color.parseColor(keyHex)
        } catch (_: Exception) {
            android.graphics.Color.parseColor("#00C853")
        }
        val tr = android.graphics.Color.red(targetColor)
        val tg = android.graphics.Color.green(targetColor)
        val tb = android.graphics.Color.blue(targetColor)
        val thresholdSq = ((similarity.coerceIn(0.05f, 0.9f) * 260f).let { it * it }).toInt()
        val softEdgeSq = (thresholdSq * 1.45f).toInt().coerceAtLeast(thresholdSq + 1)

        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val pr = (p shr 16) and 0xFF
            val pg = (p shr 8) and 0xFF
            val pb = p and 0xFF
            val dr = pr - tr
            val dg = pg - tg
            val db = pb - tb
            val distSq = dr * dr + dg * dg + db * db
            if (distSq <= thresholdSq) {
                pixels[i] = 0x00000000
            } else if (distSq < softEdgeSq) {
                val alphaFrac = ((distSq - thresholdSq).toFloat() / (softEdgeSq - thresholdSq)).coerceIn(0f, 1f)
                val newA = (((p ushr 24) and 0xFF) * alphaFrac).toInt().coerceIn(0, 255)
                pixels[i] = (newA shl 24) or (p and 0x00FFFFFF)
            }
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun drawExportAnimationFilter(
        canvas: Canvas,
        animFilter: String,
        frameIndex: Int,
        totalFrames: Int,
        width: Int,
        height: Int
    ) {
        if (animFilter == "NONE") return
        val phase = ((frameIndex % 36) / 36f)
        when (animFilter) {
            "NEON_PULSE_WAVE" -> {
                val waveX = -width * 0.25f + (width * 1.5f * phase)
                val p = Paint().apply {
                    shader = LinearGradient(
                        waveX - 80f, 0f, waveX + 90f, height.toFloat(),
                        intArrayOf(0x00000000, 0x4400E5FF, 0x44FF1744, 0x00000000),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
                val borderP = Paint().apply {
                    color = 0x8800E5FF.toInt()
                    style = Paint.Style.STROKE
                    strokeWidth = 6f
                }
                canvas.drawRect(3f, 3f, width - 3f, height - 3f, borderP)
            }
            "GOLDEN_SPARKLE" -> {
                val rng = kotlin.random.Random(108)
                val p = Paint().apply { color = android.graphics.Color.parseColor("#FFD54F") }
                for (i in 0..24) {
                    val bx = rng.nextFloat() * width
                    val by = ((rng.nextFloat() - phase * 0.6f + 1f) % 1f) * height
                    p.alpha = (110 + (120 * kotlin.math.abs(kotlin.math.sin((phase + i * 0.2) * Math.PI))).toInt()).coerceIn(60, 230)
                    canvas.drawCircle(bx, by, 3.5f + (i % 4) * 1.6f, p)
                }
            }
            "LIGHT_LEAK_SWEEP" -> {
                val lx = -width * 0.3f + width * 1.6f * phase
                val p = Paint().apply {
                    shader = android.graphics.RadialGradient(
                        lx, height * 0.25f, width * 0.55f,
                        intArrayOf(0x66FF6D00, 0x33FF1744, 0x00000000),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            }
            "VHS_RETRO_WAVE" -> {
                val barY = (phase * height) % height
                val barP = Paint().apply { color = 0x33FFFFFF }
                canvas.drawRect(0f, barY, width.toFloat(), barY + 18f, barP)
                val scanP = Paint().apply { color = 0x22000000; strokeWidth = 1.5f }
                var y = 0f
                while (y < height) {
                    canvas.drawLine(0f, y, width.toFloat(), y, scanP)
                    y += 8f
                }
            }
            "PRISM_AURORA" -> {
                val p = Paint().apply {
                    shader = LinearGradient(
                        0f, 0f, width.toFloat(), height.toFloat(),
                        intArrayOf(0x2A00E5FF, 0x30AA00FF, 0x2AFF4081, 0x28FFD54F),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            }
            "CYBER_MATRIX" -> {
                val cols = 14
                val colW = width.toFloat() / cols
                val p = Paint().apply { strokeWidth = 3f; color = 0x9900E676.toInt() }
                for (c in 0 until cols) {
                    val x = c * colW + colW * 0.5f
                    val dropY = ((phase * 1.4f + c * 0.19f) % 1f) * height
                    canvas.drawLine(x, (dropY - 70f).coerceAtLeast(0f), x, dropY, p)
                }
            }
            "FIRE_EMBERS" -> {
                val rng = kotlin.random.Random(77)
                val p = Paint()
                for (i in 0..26) {
                    val ex = (rng.nextFloat() * width + kotlin.math.sin((phase * 6.28 + i)).toFloat() * 14f).coerceIn(0f, width.toFloat())
                    val ey = height - (((rng.nextFloat() + phase * 1.3f) % 1f) * height)
                    p.color = if (i % 2 == 0) 0xCCFF6D00.toInt() else 0xCCFFD54F.toInt()
                    canvas.drawCircle(ex, ey, 3f + (i % 3) * 1.8f, p)
                }
            }
            "SNOW_FALL" -> {
                val rng = kotlin.random.Random(303)
                val p = Paint().apply { color = 0xBBFFFFFF.toInt() }
                for (i in 0..30) {
                    val sx = (rng.nextFloat() * width + phase * 35f * (if (i % 2 == 0) 1f else -1f) + width) % width
                    val sy = ((rng.nextFloat() + phase) % 1f) * height
                    canvas.drawCircle(sx, sy, 2.8f + (i % 3) * 1.2f, p)
                }
            }
        }
    }

    private fun drawExportVfxOverlay(
        canvas: Canvas,
        vfx: String,
        frameIndex: Int,
        width: Int,
        height: Int
    ) {
        when (vfx) {
            "SCANLINES" -> {
                val p = Paint().apply { color = 0x33000000; strokeWidth = 1.5f }
                var y = 0f
                while (y < height) {
                    canvas.drawLine(0f, y, width.toFloat(), y, p)
                    y += 6f
                }
            }
            "VIGNETTE" -> {
                val p = Paint().apply {
                    shader = android.graphics.RadialGradient(
                        width / 2f, height / 2f, width * 0.65f,
                        intArrayOf(0x00000000, 0x99000000.toInt()),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            }
            "FLASH_STROBE" -> {
                if ((frameIndex % 6) < 2) canvas.drawColor(0x38FF0000)
            }
            "EMERGENCY_SIREN" -> {
                canvas.drawColor(if ((frameIndex % 10) < 5) 0x33FF1744 else 0x332979FF)
            }
            "GLITCH" -> {
                val y1 = ((frameIndex % 20) / 20f) * height
                val p1 = Paint().apply { color = 0x3300E5FF }
                val p2 = Paint().apply { color = 0x33FF0055 }
                canvas.drawRect(0f, y1, width.toFloat(), y1 + 16f, p1)
                canvas.drawRect(0f, (y1 + 22f) % height, width.toFloat(), ((y1 + 22f) % height) + 8f, p2)
            }
            "RAIN_STORM" -> {
                val rng = kotlin.random.Random(42)
                val p = Paint().apply { color = 0x44B0BEC5; strokeWidth = 2f }
                val phase = (frameIndex % 15) / 15f
                for (i in 0..40) {
                    val sx = (rng.nextFloat() * width + phase * 120f) % width
                    val sy = (rng.nextFloat() * height + phase * 280f) % height
                    canvas.drawLine(sx, sy, sx - 7f, sy + 28f, p)
                }
            }
        }
    }

    /**
     * Decodes a voice audio URI to interleaved ShortArray matching targetSampleRate & targetChannels
     * (bounded cleanly in RAM up to 3 minutes for safe voice-over mixing onto long videos).
     */
    private fun decodeVoiceLayerToPcm(
        context: Context,
        voiceUri: Uri,
        targetSampleRate: Int,
        targetChannels: Int,
        maxFrames: Int
    ): ShortArray? {
        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        return try {
            extractor = MediaExtractor().apply {
                if (voiceUri.scheme == "file" && !voiceUri.path.isNullOrBlank()) {
                    setDataSource(voiceUri.path!!)
                } else {
                    setDataSource(context, voiceUri, null)
                }
            }
            var aTrack = -1
            var aFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    aTrack = i
                    aFmt = fmt
                    break
                }
            }
            if (aTrack < 0 || aFmt == null) return null
            val mime = aFmt.getString(MediaFormat.KEY_MIME) ?: return null
            val srcRate = if (aFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) aFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else targetSampleRate
            val srcCh = if (aFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) aFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2) else 1

            extractor.selectTrack(aTrack)
            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(aFmt, null, null, 0)
                start()
            }

            val rawList = mutableListOf<Short>()
            val capRawShorts = ((maxFrames.toLong() * srcRate) / targetSampleRate.coerceAtLeast(8000)).toInt()
                .coerceAtMost(srcRate * 180) * srcCh
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var loops = 0

            while (!outDone && loops < 20_000) {
                loops++
                if (!inDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)
                        if (buf != null) {
                            val sz = extractor.readSampleData(buf, 0)
                            if (sz < 0 || rawList.size >= capRawShorts) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 5_000)
                if (outIdx >= 0) {
                    val outBuf = decoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0 && rawList.size < capRawShorts) {
                        val sArr = ShortArray(info.size / 2)
                        outBuf.position(info.offset)
                        outBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(sArr)
                        for (s in sArr) {
                            if (rawList.size < capRawShorts) rawList.add(s) else break
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || rawList.size >= capRawShorts) {
                        outDone = true
                    }
                }
            }
            if (rawList.isEmpty()) return null
            val rawArr = rawList.toShortArray()
            val inFrames = rawArr.size / srcCh
            val rateRatio = srcRate.toFloat() / targetSampleRate.coerceAtLeast(8000)
            val outFrames = ((inFrames / rateRatio).toInt()).coerceIn(1, maxFrames)
            val converted = ShortArray(outFrames * targetChannels)
            for (f in 0 until outFrames) {
                val srcIdxF = (f * rateRatio).toInt().coerceIn(0, inFrames - 1)
                if (srcCh == targetChannels) {
                    for (c in 0 until targetChannels) {
                        converted[f * targetChannels + c] = rawArr[srcIdxF * srcCh + c]
                    }
                } else if (srcCh == 1 && targetChannels == 2) {
                    val v = rawArr[srcIdxF]
                    converted[f * 2] = v
                    converted[f * 2 + 1] = v
                } else {
                    val v = ((rawArr[srcIdxF * 2].toInt() + rawArr[srcIdxF * 2 + 1].toInt()) / 2).toShort()
                    converted[f] = v
                }
            }
            converted
        } catch (_: Exception) {
            null
        } finally {
            try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
            try { extractor?.release() } catch (_: Exception) {}
        }
    }

    /**
     * Real PCM Audio DSP Processor: decodes source audio -> applies Pitch shift,
     * Voice Changer Effects (DEEP_ANCHOR, FEMALE_ANCHOR, RADIO_MIC, ECHO_STUDIO,
     * CHIPMUNK, ROBOT, MEGAPHONE, SLOW_CINEMA, ChatGPT Personas), optional Voice Layer mixing,
     * Gain Boost (up to 200%) & Fade In/Out -> encodes back to AAC and muxes cleanly with MP4.
     */
    private fun tryProcessAndMuxAudio(
        context: Context,
        videoFile: File,
        sourceAudioUri: Uri,
        outputFile: File,
        trimStartMs: Long,
        trimEndMs: Long,
        trimmedDurationMs: Long,
        speedFactor: Float,
        project: NewsProject,
        extraVoiceUri: Uri? = null
    ): Boolean {
        var videoExtractor: MediaExtractor? = null
        var audioExtractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        return try {
            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            audioExtractor = MediaExtractor().apply {
                if (sourceAudioUri.scheme == "file" && !sourceAudioUri.path.isNullOrBlank()) {
                    setDataSource(sourceAudioUri.path!!)
                } else {
                    setDataSource(context, sourceAudioUri, null)
                }
            }

            var vTrackIdx = -1
            var vFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    vTrackIdx = i
                    vFormat = fmt
                    break
                }
            }

            var aTrackIdx = -1
            var aFormat: MediaFormat? = null
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    aTrackIdx = i
                    aFormat = fmt
                    break
                }
            }

            if (vTrackIdx < 0 || vFormat == null || aTrackIdx < 0 || aFormat == null) return false

            val audioMime = aFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = if (aFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) aFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            val channelCount = if (aFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) aFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2) else 2

            decoder = MediaCodec.createDecoderByType(audioMime).apply {
                configure(aFormat, null, null, 0)
                start()
            }

            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channelCount).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(vFormat)
            var muxAudioTrack = -1

            val startUs = trimStartMs.coerceAtLeast(0L) * 1000L
            val endUs = trimEndMs.coerceAtLeast(trimStartMs + 1000L) * 1000L
            val totalOutputDurationUs = trimmedDurationMs.coerceAtLeast(1000L) * 1000L
            val maxAudioFrames = ((totalOutputDurationUs * sampleRate) / 1_000_000L).coerceAtLeast(sampleRate.toLong())

            val voicePcm: ShortArray? = if (extraVoiceUri != null) {
                decodeVoiceLayerToPcm(
                    context = context,
                    voiceUri = extraVoiceUri,
                    targetSampleRate = sampleRate,
                    targetChannels = channelCount,
                    maxFrames = maxAudioFrames.toInt().coerceAtMost(sampleRate * 180)
                )?.also { vp ->
                    val voiceDsp = PcmVoiceDspProcessor(
                        sampleRate = sampleRate,
                        channels = channelCount,
                        voiceEffect = project.voiceChangerEffect,
                        pitch = project.audioPitch,
                        gain = project.voiceLayerVolume.coerceIn(0f, 1.5f),
                        fadeIn = false,
                        fadeOut = false,
                        totalDurationUs = totalOutputDurationUs
                    )
                    voiceDsp.processInPlace(vp, 0L)
                }
            } else null

            audioExtractor.selectTrack(aTrackIdx)
            if (startUs > 0L) {
                audioExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            val dspProcessor = PcmVoiceDspProcessor(
                sampleRate = sampleRate,
                channels = channelCount,
                voiceEffect = if (voicePcm != null) "NORMAL" else project.voiceChangerEffect,
                pitch = if (voicePcm != null) 1.0f else project.audioPitch,
                gain = (project.videoVolume * project.audioVolumeBoost * if (voicePcm != null && project.audioAutoDucking) 0.45f else 1.0f).coerceIn(0f, 2.0f),
                fadeIn = project.audioFadeIn,
                fadeOut = project.audioFadeOut,
                totalDurationUs = totalOutputDurationUs
            )

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var decInputDone = false
            var decOutputDone = false
            var encOutputDone = false
            var encodedAudioSamples = 0L
            var pendingVideoCopied = false

            fun copyVideoIfMuxerReady() {
                if (muxerStarted && !pendingVideoCopied) {
                    val vBuf = ByteBuffer.allocate(512 * 1024)
                    val vInfo = MediaCodec.BufferInfo()
                    videoExtractor.selectTrack(vTrackIdx)
                    while (true) {
                        val sz = videoExtractor.readSampleData(vBuf, 0)
                        if (sz < 0) break
                        vInfo.offset = 0
                        vInfo.size = sz
                        vInfo.presentationTimeUs = videoExtractor.sampleTime
                        @Suppress("DEPRECATION")
                        vInfo.flags = videoExtractor.sampleFlags
                        muxer.writeSampleData(muxVideoTrack, vBuf, vInfo)
                        videoExtractor.advance()
                    }
                    pendingVideoCopied = true
                }
            }

            var safetyLoops = 0
            while (!encOutputDone && safetyLoops < 50_000) {
                safetyLoops++
                if (!decInputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sz = audioExtractor.readSampleData(inBuf, 0)
                            val pts = audioExtractor.sampleTime
                            if (sz < 0 || pts > endUs || encodedAudioSamples >= maxAudioFrames) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                decInputDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, sz, pts, 0)
                                audioExtractor.advance()
                            }
                        }
                    }
                }

                if (!decOutputDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000)
                    if (outIdx >= 0) {
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        if (outBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= startUs && encodedAudioSamples < maxAudioFrames) {
                            val outPtsUs = (encodedAudioSamples * 1_000_000L) / sampleRate
                            val shortCount = decInfo.size / 2
                            val rawPcm = ShortArray(shortCount)
                            outBuf.position(decInfo.offset)
                            outBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rawPcm)
                            val pcm = if (kotlin.math.abs(speedFactor - 1.0f) > 0.03f) {
                                resampleInterleavedPcm(rawPcm, channelCount, speedFactor)
                            } else rawPcm
                            dspProcessor.processInPlace(pcm, outPtsUs)

                            if (voicePcm != null && voicePcm.isNotEmpty()) {
                                val startShortIdx = encodedAudioSamples * channelCount
                                val vSize = voicePcm.size
                                for (k in pcm.indices) {
                                    val vIdx = ((startShortIdx + k) % vSize).toInt()
                                    val mixed = pcm[k].toInt() + voicePcm[vIdx].toInt()
                                    pcm[k] = mixed.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                                }
                            }

                            var offsetShorts = 0
                            while (offsetShorts < pcm.size && encodedAudioSamples < maxAudioFrames) {
                                val encInIdx = encoder.dequeueInputBuffer(10_000)
                                if (encInIdx >= 0) {
                                    val encInBuf = encoder.getInputBuffer(encInIdx)
                                    if (encInBuf != null) {
                                        encInBuf.clear()
                                        val remainingAllowedShorts = ((maxAudioFrames - encodedAudioSamples) * channelCount).toInt().coerceAtLeast(0)
                                        val maxShorts = encInBuf.remaining() / 2
                                        val chunk = minOf(maxShorts, pcm.size - offsetShorts, remainingAllowedShorts)
                                        if (chunk <= 0) break
                                        encInBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, offsetShorts, chunk)
                                        val ptsUs = (encodedAudioSamples * 1_000_000L) / sampleRate
                                        encoder.queueInputBuffer(encInIdx, 0, chunk * 2, ptsUs, 0)
                                        offsetShorts += chunk
                                        encodedAudioSamples += (chunk / channelCount)
                                    }
                                } else break
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if (isEos || encodedAudioSamples >= maxAudioFrames) {
                            decOutputDone = true
                            val encInIdx = encoder.dequeueInputBuffer(10_000)
                            if (encInIdx >= 0) {
                                val ptsUs = (encodedAudioSamples * 1_000_000L) / sampleRate
                                encoder.queueInputBuffer(encInIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                        }
                    }
                }

                val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 5_000)
                if (encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        muxAudioTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                        copyVideoIfMuxerReady()
                    }
                } else if (encOutIdx >= 0) {
                    val encOutBuf = encoder.getOutputBuffer(encOutIdx)
                    if (encOutBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted && muxAudioTrack >= 0) {
                        encOutBuf.position(encInfo.offset)
                        encOutBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxAudioTrack, encOutBuf, encInfo)
                    }
                    encoder.releaseOutputBuffer(encOutIdx, false)
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encOutputDone = true
                    }
                }
            }
            muxerStarted && pendingVideoCopied
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            try { decoder?.stop(); decoder?.release() } catch (_: Exception) {}
            try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
            try { videoExtractor?.release() } catch (_: Exception) {}
            try { audioExtractor?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        }
    }

    /**
     * Reads synthesized PCM WAV audio (from TextToSpeech), applies ChatGPT/Voice DSP & pitch,
     * encodes to AAC, and muxes into the MP4 output file cleanly.
     */
    private fun tryProcessAndMuxWavFile(
        videoFile: File,
        wavFile: File,
        outputFile: File,
        maxDurationMs: Long,
        project: NewsProject
    ): Boolean {
        var videoExtractor: MediaExtractor? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            val wavBytes = wavFile.readBytes()
            if (wavBytes.size < 44) return false

            var channels = ((wavBytes[23].toInt() and 0xFF) shl 8) or (wavBytes[22].toInt() and 0xFF)
            channels = channels.coerceIn(1, 2)
            val sampleRate = ((wavBytes[27].toInt() and 0xFF) shl 24) or
                ((wavBytes[26].toInt() and 0xFF) shl 16) or
                ((wavBytes[25].toInt() and 0xFF) shl 8) or
                (wavBytes[24].toInt() and 0xFF)
            val safeRate = if (sampleRate in 8000..96000) sampleRate else 24000

            var dataOffset = 12
            var dataSize = 0
            while (dataOffset + 8 <= wavBytes.size) {
                val chunkId = String(wavBytes, dataOffset, 4, Charsets.US_ASCII)
                val chunkSz = ((wavBytes[dataOffset + 7].toInt() and 0xFF) shl 24) or
                    ((wavBytes[dataOffset + 6].toInt() and 0xFF) shl 16) or
                    ((wavBytes[dataOffset + 5].toInt() and 0xFF) shl 8) or
                    (wavBytes[dataOffset + 4].toInt() and 0xFF)
                if (chunkId == "data") {
                    dataOffset += 8
                    dataSize = minOf(chunkSz.coerceAtLeast(0), wavBytes.size - dataOffset)
                    break
                }
                dataOffset += 8 + chunkSz.coerceAtLeast(0)
            }
            if (dataSize < 2) return false

            val totalShorts = dataSize / 2
            val allPcm = ShortArray(totalShorts)
            java.nio.ByteBuffer.wrap(wavBytes, dataOffset, totalShorts * 2)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
                .get(allPcm)

            val maxSamplesPerCh = ((maxDurationMs.coerceAtLeast(1000L) * safeRate) / 1000L).toInt()
            val usableShorts = minOf(allPcm.size, maxSamplesPerCh * channels)
            val clippedPcm = if (usableShorts < allPcm.size) allPcm.copyOf(usableShorts) else allPcm

            val totalDurationUs = ((usableShorts.toLong() / channels) * 1_000_000L) / safeRate
            val dsp = PcmVoiceDspProcessor(
                sampleRate = safeRate,
                channels = channels,
                voiceEffect = project.voiceChangerEffect,
                pitch = 1.0f, // TTS already applied persona pitch; preserve clarity + apply EQ/room sheen
                gain = project.audioVolumeBoost.coerceIn(0.6f, 1.8f),
                fadeIn = project.audioFadeIn,
                fadeOut = project.audioFadeOut,
                totalDurationUs = totalDurationUs
            )
            dsp.processInPlace(clippedPcm, 0L)

            videoExtractor = MediaExtractor().apply { setDataSource(videoFile.absolutePath) }
            var vTrackIdx = -1
            var vFormat: MediaFormat? = null
            for (i in 0 until videoExtractor.trackCount) {
                val fmt = videoExtractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    vTrackIdx = i
                    vFormat = fmt
                    break
                }
            }
            if (vTrackIdx < 0 || vFormat == null) return false

            val encFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, safeRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxVideoTrack = muxer.addTrack(vFormat)
            var muxAudioTrack = -1
            var videoCopied = false
            val encInfo = MediaCodec.BufferInfo()
            var offsetShorts = 0
            var eosQueued = false
            var encDone = false
            var loops = 0

            while (!encDone && loops < 10_000) {
                loops++
                if (!eosQueued) {
                    val inIdx = encoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            if (offsetShorts >= clippedPcm.size) {
                                val ptsUs = ((offsetShorts.toLong() / channels) * 1_000_000L) / safeRate
                                encoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosQueued = true
                            } else {
                                val maxShorts = inBuf.remaining() / 2
                                val chunk = minOf(maxShorts, clippedPcm.size - offsetShorts)
                                inBuf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(clippedPcm, offsetShorts, chunk)
                                val ptsUs = ((offsetShorts.toLong() / channels) * 1_000_000L) / safeRate
                                encoder.queueInputBuffer(inIdx, 0, chunk * 2, ptsUs, 0)
                                offsetShorts += chunk
                            }
                        }
                    }
                }

                val outIdx = encoder.dequeueOutputBuffer(encInfo, 5_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        muxAudioTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                        if (!videoCopied) {
                            val vBuf = ByteBuffer.allocate(512 * 1024)
                            val vInfo = MediaCodec.BufferInfo()
                            videoExtractor.selectTrack(vTrackIdx)
                            while (true) {
                                val sz = videoExtractor.readSampleData(vBuf, 0)
                                if (sz < 0) break
                                vInfo.offset = 0
                                vInfo.size = sz
                                vInfo.presentationTimeUs = videoExtractor.sampleTime
                                @Suppress("DEPRECATION")
                                vInfo.flags = videoExtractor.sampleFlags
                                muxer.writeSampleData(muxVideoTrack, vBuf, vInfo)
                                videoExtractor.advance()
                            }
                            videoCopied = true
                        }
                    }
                } else if (outIdx >= 0) {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted && muxAudioTrack >= 0) {
                        outBuf.position(encInfo.offset)
                        outBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxAudioTrack, outBuf, encInfo)
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) encDone = true
                }
            }
            muxerStarted && videoCopied
        } catch (e: Exception) {
            e.printStackTrace()
            false
        } finally {
            try { encoder?.stop(); encoder?.release() } catch (_: Exception) {}
            try { videoExtractor?.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop(); muxer?.release() } catch (_: Exception) {}
        }
    }

    internal fun resampleInterleavedPcm(
        input: ShortArray,
        channels: Int,
        speedFactor: Float
    ): ShortArray {
        val ch = channels.coerceIn(1, 2)
        val inFrames = input.size / ch
        if (inFrames <= 1) return input
        val rate = speedFactor.coerceIn(0.25f, 3.0f)
        val outFrames = (inFrames / rate).toInt().coerceAtLeast(1)
        val output = ShortArray(outFrames * ch)
        for (outF in 0 until outFrames) {
            val srcPos = (outF * rate).coerceIn(0f, (inFrames - 1).toFloat())
            val i0 = srcPos.toInt()
            val i1 = (i0 + 1).coerceAtMost(inFrames - 1)
            val frac = srcPos - i0
            for (c in 0 until ch) {
                val s0 = input[i0 * ch + c].toFloat()
                val s1 = input[i1 * ch + c].toFloat()
                output[outF * ch + c] = (s0 + (s1 - s0) * frac).coerceIn(-32767f, 32767f).toInt().toShort()
            }
        }
        return output
    }

    internal class PcmVoiceDspProcessor(
        private val sampleRate: Int,
        private val channels: Int,
        private val voiceEffect: String,
        private val pitch: Float,
        private val gain: Float,
        private val fadeIn: Boolean,
        private val fadeOut: Boolean,
        private val totalDurationUs: Long
    ) {
        private val pitchBufSize = 2048
        private val halfBuf = pitchBufSize / 2
        private val pitchRing = Array(channels.coerceIn(1, 2)) { FloatArray(pitchBufSize) }
        private var writePos = 0
        private var phasor = 0f

        private val echoDelayLen = (sampleRate * 0.17f).toInt().coerceIn(512, 16000)
        private val echoRing = Array(channels.coerceIn(1, 2)) { FloatArray(echoDelayLen) }
        private var echoIdx = 0

        private var prevX = FloatArray(channels.coerceIn(1, 2))
        private var prevY = FloatArray(channels.coerceIn(1, 2))
        private var totalFramesProcessed = 0L

        fun processInPlace(samples: ShortArray, startPtsUs: Long) {
            val effPitch = pitch.coerceIn(0.5f, 1.8f)
            val doPitch = kotlin.math.abs(effPitch - 1.0f) > 0.03f
            val frames = samples.size / channels.coerceAtLeast(1)
            val fadeDurUs = 600_000L

            for (f in 0 until frames) {
                val curPtsUs = startPtsUs + ((f * 1_000_000L) / sampleRate)
                var env = gain
                if (fadeIn && curPtsUs < fadeDurUs) {
                    env *= (curPtsUs.toFloat() / fadeDurUs).coerceIn(0.05f, 1f)
                }
                if (fadeOut && totalDurationUs > fadeDurUs && curPtsUs > totalDurationUs - fadeDurUs) {
                    env *= ((totalDurationUs - curPtsUs).toFloat() / fadeDurUs).coerceIn(0.05f, 1f)
                }

                for (ch in 0 until channels) {
                    val idx = f * channels + ch
                    var x = samples[idx].toFloat()

                    // 1. Delay-line crossfaded pitch shifter (duration-preserving)
                    if (doPitch) {
                        val ring = pitchRing[ch]
                        ring[writePos] = x
                        val tap1 = (writePos - (phasor * halfBuf) + pitchBufSize) % pitchBufSize
                        val ph2 = (phasor + 0.5f) % 1.0f
                        val tap2 = (writePos - (ph2 * halfBuf) + pitchBufSize) % pitchBufSize
                        val i1 = tap1.toInt().coerceIn(0, pitchBufSize - 1)
                        val i2 = tap2.toInt().coerceIn(0, pitchBufSize - 1)
                        val w1 = 0.5f - 0.5f * kotlin.math.cos(2.0 * Math.PI * phasor).toFloat()
                        x = ring[i1] * w1 + ring[i2] * (1f - w1)
                    }

                    // 2. Voice character FX (Classic + ChatGPT AI Voice Personas)
                    x = when (voiceEffect) {
                        "ROBOT" -> {
                            val mod = kotlin.math.sin(2.0 * Math.PI * 42.0 * totalFramesProcessed / sampleRate).toFloat()
                            x * mod * 1.15f
                        }
                        "RADIO_MIC", "MEGAPHONE" -> {
                            val hp = 0.85f * (prevY[ch] + x - prevX[ch])
                            prevX[ch] = x
                            prevY[ch] = hp
                            val norm = (hp / 32767f) * 2.2f
                            norm.coerceIn(-0.6f, 0.6f) * 32767f * 1.35f
                        }
                        "ECHO_STUDIO" -> {
                            val er = echoRing[ch]
                            val delayed = er[echoIdx]
                            val out = x * 0.78f + delayed * 0.42f
                            er[echoIdx] = out.coerceIn(-32767f, 32767f)
                            out
                        }
                        "CHATGPT_COVE", "CHATGPT_SOL" -> {
                            // Warm conversational AI low-shelf + soft studio compression & micro-room sheen
                            val warmLp = prevY[ch] * 0.42f + x * 0.58f
                            prevY[ch] = warmLp
                            val er = echoRing[ch]
                            val studioAir = er[(echoIdx + echoDelayLen / 4) % echoDelayLen]
                            val blended = (x * 0.55f + warmLp * 0.52f + studioAir * 0.14f)
                            er[echoIdx] = x.coerceIn(-32767f, 32767f)
                            kotlin.math.tanh((blended / 24576f).toDouble()).toFloat() * 26500f
                        }
                        "CHATGPT_BREEZE", "CHATGPT_SKY", "CHATGPT_JUNIPER" -> {
                            // Bright conversational vocal presence + crisp studio reflection
                            val hpAir = (x - prevX[ch]) * 0.35f
                            prevX[ch] = x
                            val er = echoRing[ch]
                            val microEcho = er[(echoIdx + echoDelayLen / 5) % echoDelayLen]
                            er[echoIdx] = x.coerceIn(-32767f, 32767f)
                            (x * 0.94f + hpAir + microEcho * 0.16f)
                        }
                        "CHATGPT_EMBER" -> {
                            // Punchy confident broadcast anchor compression + crisp presence
                            val hpPunch = (x - prevX[ch]) * 0.25f
                            prevX[ch] = x
                            kotlin.math.tanh(((x + hpPunch) / 21000f).toDouble()).toFloat() * 28500f
                        }
                        "DEEP_ANCHOR", "SLOW_CINEMA" -> {
                            val lp = prevY[ch] * 0.35f + x * 0.65f
                            prevY[ch] = lp
                            lp * 1.1f
                        }
                        else -> x
                    }

                    samples[idx] = (x * env).coerceIn(-32767f, 32767f).toInt().toShort()
                }

                if (doPitch) {
                    writePos = (writePos + 1) % pitchBufSize
                    phasor = (phasor + (1.0f - effPitch) / halfBuf) % 1.0f
                    if (phasor < 0f) phasor += 1.0f
                }
                if (voiceEffect == "ECHO_STUDIO" || voiceEffect.startsWith("CHATGPT_")) {
                    echoIdx = (echoIdx + 1) % echoDelayLen
                }
                totalFramesProcessed++
            }
        }
    }

    private fun drawStudioBackdrop(canvas: Canvas, frameIndex: Int, totalFrames: Int, width: Int, height: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        val bgPaint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    android.graphics.Color.parseColor("#050914"),
                    android.graphics.Color.parseColor("#0D1B3E"),
                    android.graphics.Color.parseColor("#180A18")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Broadcast newsroom orbital rings & light sweep
        val phase = (frameIndex.toFloat() / totalFrames.coerceAtLeast(1))
        val cx = w * 0.5f
        val cy = h * 0.44f
        val ringPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = android.graphics.Color.parseColor("#2A4D8F")
            alpha = 95
            isAntiAlias = true
        }
        canvas.drawCircle(cx, cy, minOf(w, h) * 0.28f, ringPaint)
        canvas.drawCircle(cx, cy, minOf(w, h) * 0.42f, ringPaint)

        // Subtle studio perspective floor grid
        val horizonY = h * 0.68f
        val gridPaint = Paint().apply {
            color = android.graphics.Color.parseColor("#1E3A6E")
            alpha = 75
            strokeWidth = 1.5f
        }
        canvas.drawLine(0f, horizonY, w, horizonY, gridPaint)
        for (i in 1..4) {
            val y = horizonY + (h - horizonY) * (i / 4f)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }
        for (i in -4..4) {
            val xTop = cx + i * (w * 0.08f)
            val xBot = cx + i * (w * 0.22f)
            canvas.drawLine(xTop, horizonY, xBot, h, gridPaint)
        }

        // Studio spotlight sweep
        val lightX = w * (0.2f + 0.6f * kotlin.math.sin(phase * Math.PI).toFloat())
        val lightPaint = Paint().apply {
            shader = RadialGradient(
                lightX, h * 0.34f, w * 0.32f,
                intArrayOf(0x3800B0FF, 0x18FF1744, 0x00000000),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, lightPaint)
    }

    private fun drawSlantedPlate(canvas: Canvas, rect: RectF, slantPx: Float, paint: Paint) {
        val path = Path().apply {
            moveTo(rect.left, rect.top)
            lineTo(rect.right, rect.top)
            lineTo((rect.right - slantPx).coerceAtLeast(rect.left + 8f), rect.bottom)
            lineTo(rect.left, rect.bottom)
            close()
        }
        canvas.drawPath(path, paint)
    }

    private fun drawBroadcastOverlays(
        canvas: Canvas,
        project: NewsProject,
        logoBitmap: Bitmap?,
        frameIndex: Int,
        totalFrames: Int,
        frameRate: Int = 15,
        videoWidth: Int,
        videoHeight: Int
    ) {
        val w = videoWidth.toFloat()
        val h = videoHeight.toFloat()
        val minDim = minOf(w, h)
        val margin = (minDim * 0.025f).coerceIn(14f, 28f)
        val unitScale = (minDim / 480f).coerceIn(0.82f, 2.2f)

        val themeColor = try {
            android.graphics.Color.parseColor(project.themeColorHex)
        } catch (_: Exception) {
            android.graphics.Color.parseColor("#C62828")
        }
        val goldColor = android.graphics.Color.parseColor("#FFD54F")
        val darkNavy = android.graphics.Color.parseColor("#0A1224")

        val exportElapsedMs = (frameIndex.toLong() * 1000L) / frameRate.coerceAtLeast(1)
        val breakingState = BreakingNewsManager.resolveFrameState(
            project = project,
            elapsedMs = exportElapsedMs,
            isPlaying = true
        )
        val activeBreakingCat = breakingState.item.category
        val activeBreakingHeadline = breakingState.item.headline
        val activeBreakingSub = breakingState.item.subHeadline
        val activeBreakingTicker = breakingState.item.tickerText.ifBlank { project.tickerText }
        val activeBreakingIdxBadge = if (project.multiBreakingEnabled && breakingState.totalCount > 1) {
            "ब्रेकिंग ${breakingState.activeIndex + 1}/${breakingState.totalCount}"
        } else {
            null
        }

        // Subtle bottom gradient scrim so white/gold broadcast text is crisp over bright footage
        if (project.showHeadline || project.showTicker || project.showReporterCard) {
            val scrimPaint = Paint().apply {
                shader = LinearGradient(
                    0f, h * 0.66f, 0f, h,
                    intArrayOf(0x00050914, 0x99050914.toInt(), 0xD8050914.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, h * 0.66f, w, h, scrimPaint)
        }

        // ================= 1. CHANNEL LOGO (honors logoScale, logoOpacity, and position) =================
        var rightLogoBottomY = margin
        var leftLogoEndX = margin
        if (project.showLogo && logoBitmap != null) {
            val lScale = project.logoScale.coerceIn(0.6f, 1.8f)
            val baseLogoSize = 68f * unitScale * lScale
            val baseLogoX = if (project.logoPosition.contains("LEFT")) margin else (w - baseLogoSize - margin)
            val baseLogoY = if (project.logoPosition.contains("BOTTOM")) (h - baseLogoSize - 170f * unitScale) else margin

            val logoX = baseLogoX + (project.logoOffsetX * (w / 360f))
            val logoY = baseLogoY + (project.logoOffsetY * (h / 640f))

            val logoAlphaInt = (project.logoOpacity.coerceIn(0.2f, 1.0f) * 255f).toInt()
            val logoCard = RectF(logoX, logoY, logoX + baseLogoSize, logoY + baseLogoSize)

            // Drop shadow
            canvas.drawRoundRect(
                RectF(logoX + 2f, logoY + 3f, logoX + baseLogoSize + 2f, logoY + baseLogoSize + 3f),
                12f, 12f,
                Paint().apply { color = 0x77000000; alpha = (logoAlphaInt * 0.55f).toInt() }
            )
            val cardBg = Paint().apply {
                shader = LinearGradient(
                    logoX, logoY, logoX + baseLogoSize, logoY + baseLogoSize,
                    android.graphics.Color.parseColor("#0D47A1"),
                    android.graphics.Color.parseColor("#071C44"),
                    Shader.TileMode.CLAMP
                )
                alpha = logoAlphaInt
            }
            canvas.drawRoundRect(logoCard, 12f, 12f, cardBg)

            val goldBorder = Paint().apply {
                color = goldColor
                style = Paint.Style.STROKE
                strokeWidth = 2.4f * unitScale.coerceAtMost(1.4f)
                alpha = logoAlphaInt
                isAntiAlias = true
            }
            canvas.drawRoundRect(logoCard, 12f, 12f, goldBorder)

            val dstLogo = RectF(logoX + 4f, logoY + 4f, logoX + baseLogoSize - 4f, logoY + baseLogoSize - 4f)
            val bmpPaint = Paint().apply { alpha = logoAlphaInt; isFilterBitmap = true }
            canvas.drawBitmap(logoBitmap, null, dstLogo, bmpPaint)

            if (project.logoAnimation == "SHINE_SWEEP") {
                val shinePhase = (frameIndex % 30) / 30f
                val sweepX = logoX - 25f + ((baseLogoSize + 50f) * shinePhase)
                val shinePaint = Paint().apply {
                    shader = LinearGradient(
                        sweepX, logoY, sweepX + 28f, logoY + baseLogoSize,
                        intArrayOf(0x00FFFFFF, 0x77FFFFFF, 0x99FFD54F.toInt(), 0x00FFFFFF),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRoundRect(logoCard, 12f, 12f, shinePaint)
            }

            if (project.logoPosition == "TOP_RIGHT") {
                rightLogoBottomY = logoY + baseLogoSize + 6f * unitScale
            } else if (project.logoPosition == "TOP_LEFT") {
                leftLogoEndX = logoX + baseLogoSize + 8f * unitScale
            }
        }

        // ================= 2. LIVE BADGE (solid crimson pill + blinking live dot, zero overlap) =================
        var topLeftRowEndX = leftLogoEndX
        var topLeftBottomY = margin + 32f * unitScale
        if (project.showLiveBadge) {
            val liveScale = project.liveBadgeScale.coerceIn(0.7f, 1.5f)
            val liveTextStr = project.liveBadgeText.ifBlank { "LIVE" }.take(10)
            val liveTextPaint = Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 14f * unitScale * liveScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val textW = liveTextPaint.measureText(liveTextStr)
            val liveW = (28f * unitScale * liveScale) + textW + (10f * unitScale)
            val liveH = 26f * unitScale * liveScale

            val baseLiveX = if (project.liveBadgePosition == "TOP_RIGHT") {
                w - margin - liveW
            } else {
                leftLogoEndX
            }
            val baseLiveY = if (project.liveBadgePosition == "TOP_RIGHT" && project.logoPosition == "TOP_RIGHT") {
                rightLogoBottomY
            } else {
                margin
            }

            val liveX = baseLiveX + (project.liveBadgeOffsetX * (w / 360f))
            val liveY = baseLiveY + (project.liveBadgeOffsetY * (h / 640f))

            val liveRect = RectF(liveX, liveY, liveX + liveW, liveY + liveH)
            val liveBg = Paint().apply {
                shader = LinearGradient(
                    liveX, liveY, liveX + liveW, liveY,
                    android.graphics.Color.parseColor("#E53935"),
                    android.graphics.Color.parseColor("#B71C1C"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(liveRect, 5f, 5f, liveBg)
            canvas.drawRoundRect(
                liveRect, 5f, 5f,
                Paint().apply { color = 0xAAFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.2f }
            )

            val blink = (frameIndex % 16) < 9
            if (blink) {
                canvas.drawCircle(
                    liveX + 12f * unitScale * liveScale,
                    liveY + liveH / 2f,
                    4.2f * unitScale * liveScale,
                    Paint().apply { color = android.graphics.Color.WHITE; isAntiAlias = true }
                )
            }
            canvas.drawText(
                liveTextStr,
                liveX + 21f * unitScale * liveScale,
                liveY + liveH * 0.7f,
                liveTextPaint
            )

            if (project.liveBadgePosition != "TOP_RIGHT") {
                topLeftRowEndX = liveX + liveW + 8f * unitScale
                topLeftBottomY = maxOf(topLeftBottomY, liveY + liveH + 6f * unitScale)
            } else {
                rightLogoBottomY = liveY + liveH + 6f * unitScale
            }
        }

        // ================= 3. LOCATION BADGE (placed cleanly on top-left next to LIVE, never overlapping top-right logo) =================
        if (project.showLocation && project.location.isNotBlank()) {
            val locTextPaint = Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 12.5f * unitScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val locStr = project.location.trim().take(24)
            val locW = locTextPaint.measureText(locStr) + 28f * unitScale
            val locH = 24f * unitScale
            val fitsNextToLive = (topLeftRowEndX + locW) < (w * 0.72f)
            val baseLocX = if (fitsNextToLive) topLeftRowEndX else margin
            val baseLocY = if (fitsNextToLive) margin + 1f else topLeftBottomY

            val locX = baseLocX + (project.locationOffsetX * (w / 360f))
            val locY = baseLocY + (project.locationOffsetY * (h / 640f))
            val locRect = RectF(locX, locY, locX + locW, locY + locH)
            canvas.drawRoundRect(locRect, 5f, 5f, Paint().apply { color = 0xD90F172A.toInt() })
            canvas.drawRoundRect(
                locRect, 5f, 5f,
                Paint().apply { color = goldColor; style = Paint.Style.STROKE; strokeWidth = 1.2f }
            )
            // Gold pin dot
            canvas.drawCircle(
                locX + 11f * unitScale,
                locY + locH / 2f,
                4f * unitScale,
                Paint().apply { color = android.graphics.Color.parseColor("#FFB300"); isAntiAlias = true }
            )
            canvas.drawText(locStr, locX + 19f * unitScale, locY + locH * 0.7f, locTextPaint)
            topLeftBottomY = maxOf(topLeftBottomY, locY + locH + 6f * unitScale)
        }

        // ================= 4. LIVE CLOCK BADGE (previously missing in export!) =================
        if (project.showClock) {
            val cScale = project.clockScale.coerceIn(0.7f, 1.5f)
            val clockStr = project.manualClockText.ifBlank {
                val baseMs = System.currentTimeMillis() + ((frameIndex * 1000L) / frameRate.coerceAtLeast(1))
                SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date(baseMs))
            }.take(16)
            val clockPaint = Paint().apply {
                color = goldColor
                textSize = 11.5f * unitScale * cScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val clockW = clockPaint.measureText(clockStr) + 16f * unitScale
            val clockH = 22f * unitScale * cScale
            val baseClkX = if (project.clockPosition == "TOP_LEFT") margin else (w - margin - clockW)
            val baseClkY = if (project.clockPosition == "TOP_LEFT") topLeftBottomY else rightLogoBottomY
            val clkX = baseClkX + (project.clockOffsetX * (w / 360f))
            val clkY = baseClkY + (project.clockOffsetY * (h / 640f))
            val clkRect = RectF(clkX, clkY, clkX + clockW, clkY + clockH)
            canvas.drawRoundRect(clkRect, 4f, 4f, Paint().apply { color = 0xE6070B14.toInt() })
            canvas.drawRoundRect(
                clkRect, 4f, 4f,
                Paint().apply { color = 0x88FFD54F.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f }
            )
            canvas.drawText(clockStr, clkX + 8f * unitScale, clkY + clockH * 0.72f, clockPaint)
            if (project.clockPosition == "TOP_LEFT") {
                topLeftBottomY = clkY + clockH + 6f * unitScale
            }
        }

        // ================= 5. STICKERS ROW (previously missing in export!) =================
        if (project.showStickers && project.activeStickers.isNotBlank()) {
            val stickerDefs = mapOf(
                "EXCLUSIVE" to ("विशेष ख़बर" to (goldColor to android.graphics.Color.BLACK)),
                "BIG_BREAKING" to ("बड़ा खुलासा" to (android.graphics.Color.parseColor("#D50000") to android.graphics.Color.WHITE)),
                "GROUND_ZERO" to ("ग्राउंड ज़ीरो" to (android.graphics.Color.parseColor("#0D47A1") to android.graphics.Color.WHITE)),
                "VIRAL" to ("वायरल वीडियो" to (android.graphics.Color.parseColor("#E65100") to android.graphics.Color.WHITE)),
                "WEATHER_ALERT" to ("मौसम अलर्ट" to (android.graphics.Color.parseColor("#00838F") to android.graphics.Color.WHITE))
            )
            val tags = project.activeStickers.split(",").mapNotNull { stickerDefs[it.trim()] }
            if (tags.isNotEmpty()) {
                var sx = margin + (project.stickersOffsetX * (w / 360f))
                val sy = (topLeftBottomY + 4f) + (project.stickersOffsetY * (h / 640f))
                val stH = 21f * unitScale
                val stPaint = Paint().apply {
                    textSize = 11f * unitScale
                    isFakeBoldText = true
                    isAntiAlias = true
                }
                tags.forEach { (label, colors) ->
                    val stW = stPaint.measureText(label) + 16f * unitScale
                    if (sx + stW < w * 0.76f) {
                        val r = RectF(sx, sy, sx + stW, sy + stH)
                        canvas.drawRoundRect(r, 4f, 4f, Paint().apply { color = colors.first })
                        canvas.drawRoundRect(
                            r, 4f, 4f,
                            Paint().apply { color = 0xCCFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f }
                        )
                        stPaint.color = colors.second
                        canvas.drawText(label, sx + 8f * unitScale, sy + stH * 0.72f, stPaint)
                        sx += stW + 6f * unitScale
                    }
                }
            }
        }

        // ================= 6. ANIMATED SCROLLING TICKER (bottom or top) =================
        var bottomReservedH = margin
        if (project.showTicker && activeBreakingTicker.isNotBlank()) {
            val tickerScale = project.tickerScale.coerceIn(0.7f, 1.5f)
            val tickerH = 28f * unitScale * tickerScale
            val tagHeight = 20f * unitScale * tickerScale
            val baseTickerY = if (project.tickerPosition == "TOP") (tagHeight + margin) else (h - tickerH)
            val tickerY = baseTickerY + (project.tickerOffsetY * (h / 640f))
            val tickerX = (project.tickerOffsetX * (w / 360f))

            // Slanted "ताज़ा अपडेट" Tag directly above the ticker bar
            val cleanTag = project.tickerTagText.ifBlank { "ताज़ा अपडेट" }.take(20)
            val tagTextPaint = Paint().apply {
                textSize = 11.5f * unitScale * tickerScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val tagWidth = (tagTextPaint.measureText(cleanTag) + 34f * unitScale).coerceIn(110f, w * 0.55f)
            val tagY = tickerY - tagHeight
            val tagCard = RectF(tickerX, tagY, tickerX + tagWidth, tickerY)
            val flashToggle = (frameIndex % 14) < 7
            val tagBg = Paint().apply {
                shader = if (project.tickerAnimation == "FLASH_TAG" && flashToggle) {
                    LinearGradient(tickerX, tagY, tickerX + tagWidth, tickerY, themeColor, android.graphics.Color.RED, Shader.TileMode.CLAMP)
                } else {
                    LinearGradient(
                        tickerX, tagY, tickerX + tagWidth, tickerY,
                        goldColor,
                        android.graphics.Color.parseColor("#FF8F00"),
                        Shader.TileMode.CLAMP
                    )
                }
            }
            drawSlantedPlate(canvas, tagCard, 12f * unitScale, tagBg)
            canvas.drawCircle(
                tickerX + 12f * unitScale,
                tagY + tagHeight / 2f,
                3.6f * unitScale,
                Paint().apply { color = android.graphics.Color.RED; isAntiAlias = true }
            )
            tagTextPaint.color = if (project.tickerAnimation == "FLASH_TAG" && flashToggle) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            canvas.drawText(cleanTag, tickerX + 20f * unitScale, tagY + tagHeight * 0.72f, tagTextPaint)

            // Running Ticker Line (Full Width)
            val tickerBg = Paint().apply {
                shader = LinearGradient(
                    0f, tickerY, 0f, tickerY + tickerH,
                    android.graphics.Color.parseColor("#0A1329"),
                    android.graphics.Color.parseColor("#050914"),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, tickerY, w, tickerY + tickerH, tickerBg)

            if (project.tickerAnimation == "BREAKING_SWEEP" || project.tickerAnimation == "WAVE_GLOW") {
                val tPhase = (frameIndex % 28) / 28f
                val sweepStart = -100f + (w + 200f) * tPhase
                val tickerSweep = Paint().apply {
                    shader = LinearGradient(
                        sweepStart, tickerY, sweepStart + 120f, tickerY + tickerH,
                        intArrayOf(0x00FFFFFF, 0x38FFD54F, 0x00FFFFFF),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, tickerY, w, tickerY + tickerH, tickerSweep)
            }

            val tickerTopLine = Paint().apply {
                color = if (project.tickerAnimation == "PULSE_BORDER" && flashToggle) themeColor else goldColor
                strokeWidth = if (project.tickerAnimation == "PULSE_BORDER") 3f else 2f
            }
            canvas.drawLine(0f, tickerY, w, tickerY, tickerTopLine)

            val textPaint = Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 14.5f * unitScale * tickerScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val sep = "   ★   "
            val parts = listOf(activeBreakingTicker.trim(), project.channelName.trim(), project.helplineNumber.trim())
                .filter { it.isNotBlank() }
            val tickerUnit = parts.joinToString(sep) + sep
            val unitWidth = textPaint.measureText(tickerUnit).coerceAtLeast(200f)
            val elapsedSec = frameIndex.toFloat() / frameRate.coerceAtLeast(1)
            val pxPerSec = (w * 0.16f) * project.tickerSpeed.coerceIn(0.4f, 2.5f)
            val scrollShift = (elapsedSec * pxPerSec) % unitWidth

            canvas.save()
            canvas.clipRect(0f, tickerY, w, tickerY + tickerH)
            var drawX = -scrollShift
            while (drawX < w) {
                canvas.drawText(tickerUnit, drawX, tickerY + tickerH * 0.70f, textPaint)
                drawX += unitWidth
            }
            canvas.restore()

            if (project.tickerPosition != "TOP") {
                bottomReservedH = tickerH + tagHeight + 4f * unitScale
            }
        }

        // ================= 7. MAIN HEADLINE PLATE (Multi-Breaking Rotation + 6 Effects + Ribbon) =================
        var reporterAnchorBottomY = h - bottomReservedH
        if (project.showHeadline && activeBreakingHeadline.isNotBlank()) {
            val headScale = project.headlineScale.coerceIn(0.7f, 1.5f)
            val padH = 14f * unitScale
            val padV = 7f * unitScale
            val headlineTextPaint = TextPaint().apply {
                color = android.graphics.Color.WHITE
                textSize = 18.5f * unitScale * headScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val availTextW = (w - padH * 2f - 10f * unitScale).toInt().coerceAtLeast(120)
            val headlineLayout = StaticLayout.Builder
                .obtain(activeBreakingHeadline.trim(), 0, activeBreakingHeadline.trim().length, headlineTextPaint, availTextW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(2f, 1.05f)
                .build()

            val hasSub = activeBreakingSub.isNotBlank()
            val subSize = 12.5f * unitScale * headScale
            val subH = if (hasSub) subSize + 6f * unitScale else 0f
            val headBoxH = headlineLayout.height + subH + padV * 2f
            val ribbonH = 22f * unitScale * headScale

            val baseHeadY = when (project.headlinePosition) {
                "TOP" -> topLeftBottomY + ribbonH + 6f * unitScale
                "CENTER" -> (h - headBoxH) * 0.5f
                else -> h - bottomReservedH - headBoxH
            }
            val bp = breakingState.transitionProgress.coerceIn(0f, 1f)
            val bInv = 1f - bp
            val inFx = breakingState.isInTransition
            val bStyle = project.breakingEffectStyle
            val fxSlideX = when {
                inFx && bStyle == "SLIDE_FLASH" -> bInv * (w * 0.22f)
                inFx && bStyle == "NEON_STRIP_WIPE" -> -bInv * (w * 0.16f)
                else -> 0f
            }
            val fxScaleX = when {
                inFx && bStyle == "STAMP_SLAM" -> 1f + bInv * 0.20f
                inFx && bStyle == "ZOOM_BURST_ALERT" -> 0.85f + bp * 0.15f + (if (bp < 0.7f) 0.05f else 0f)
                else -> 1f
            }
            val fxScaleY = when {
                inFx && bStyle == "FLIP_TICKER" -> kotlin.math.abs(bp * 2f - 1f).coerceIn(0.18f, 1f)
                else -> fxScaleX
            }

            val headY = baseHeadY + (project.headlineOffsetY * (h / 640f))
            val headX = (project.headlineOffsetX * (w / 360f)) + fxSlideX
            val boxLeft = if (project.headlinePosition == "CENTER") headX + margin else headX
            val boxRight = if (project.headlinePosition == "CENTER") w - margin + headX else w + headX
            val pivotX = (boxLeft + boxRight) * 0.5f
            val pivotY = headY + headBoxH * 0.5f

            canvas.save()
            if (fxScaleX != 1f || fxScaleY != 1f) {
                canvas.scale(fxScaleX, fxScaleY, pivotX, pivotY)
            }

            val sirenCol = if (breakingState.sirenPhaseA) {
                android.graphics.Color.parseColor("#FF1744")
            } else {
                android.graphics.Color.parseColor("#00B0FF")
            }

            // Category Ribbon above headline plate
            val catStr = activeBreakingCat.ifBlank { "ब्रेकिंग न्यूज़" }.uppercase()
            val catPaint = Paint().apply {
                color = goldColor
                textSize = 12.5f * unitScale * headScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val ribbonW = (catPaint.measureText(catStr) + 42f * unitScale).coerceIn(130f, w * 0.65f)
            val ribbonY = headY - ribbonH
            val ribbonRect = RectF(boxLeft, ribbonY, boxLeft + ribbonW, headY)
            drawSlantedPlate(
                canvas,
                ribbonRect,
                14f * unitScale,
                Paint().apply {
                    shader = LinearGradient(
                        boxLeft, ribbonY, boxLeft + ribbonW, headY,
                        if (bStyle == "SIREN_PULSE" && inFx) sirenCol else themeColor,
                        android.graphics.Color.parseColor("#8E0000"),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            canvas.drawCircle(
                boxLeft + 12f * unitScale,
                ribbonY + ribbonH / 2f,
                3.6f * unitScale,
                Paint().apply {
                    color = if (bStyle == "SIREN_PULSE") sirenCol else goldColor
                    isAntiAlias = true
                }
            )
            canvas.drawText(catStr, boxLeft + 21f * unitScale, ribbonY + ribbonH * 0.72f, catPaint)

            if (activeBreakingIdxBadge != null) {
                val idxTextPaint = Paint().apply {
                    color = if (inFx) android.graphics.Color.BLACK else goldColor
                    textSize = 11f * unitScale * headScale
                    isFakeBoldText = true
                    isAntiAlias = true
                }
                val idxW = idxTextPaint.measureText(activeBreakingIdxBadge) + 20f * unitScale
                val idxRect = RectF(boxLeft + ribbonW + 4f * unitScale, ribbonY, boxLeft + ribbonW + 4f * unitScale + idxW, headY)
                drawSlantedPlate(
                    canvas,
                    idxRect,
                    10f * unitScale,
                    Paint().apply { color = if (inFx) goldColor else darkNavy }
                )
                canvas.drawText(activeBreakingIdxBadge, idxRect.left + 8f * unitScale, ribbonY + ribbonH * 0.72f, idxTextPaint)
            }

            // Main Headline Glass Plate
            val headRect = RectF(boxLeft, headY, boxRight, headY + headBoxH)
            canvas.drawRect(
                headRect,
                Paint().apply {
                    shader = LinearGradient(
                        0f, headY, 0f, headY + headBoxH,
                        android.graphics.Color.parseColor("#F00A1224"),
                        android.graphics.Color.parseColor("#F7131D33"),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            // Left crimson accent bar
            canvas.drawRect(boxLeft, headY, boxLeft + 6f * unitScale, headY + headBoxH, Paint().apply { color = themeColor })

            val headPhase = (frameIndex % 36) / 36f
            if (inFx && bStyle == "SLIDE_FLASH") {
                val flashAlpha = (bInv * 95f).toInt().coerceIn(0, 95)
                canvas.drawRect(headRect, Paint().apply { color = (flashAlpha shl 24) or 0x00FFFFFF })
            } else if (inFx && bStyle == "NEON_STRIP_WIPE") {
                val wipeX = boxLeft + (boxRight - boxLeft) * bp
                val wipePaint = Paint().apply {
                    shader = LinearGradient(
                        wipeX - 70f, headY, wipeX + 70f, headY + headBoxH,
                        intArrayOf(0x0000E5FF, 0x8000E5FF.toInt(), 0x0000E5FF),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(headRect, wipePaint)
            } else if (inFx && bStyle == "ZOOM_BURST_ALERT") {
                val burstAlpha = (bInv * 90f).toInt().coerceIn(0, 90)
                canvas.drawRect(headRect, Paint().apply { color = (burstAlpha shl 24) or 0x00E53935 })
            } else if (project.headlineAnimation == "SHINE_SWEEP" || project.headlineAnimation == "SLIDE_REVEAL") {
                val sweepStart = -120f + (w + 240f) * headPhase
                val sweepPaint = Paint().apply {
                    shader = LinearGradient(
                        sweepStart, headY, sweepStart + 140f, headY + headBoxH,
                        intArrayOf(0x00FFFFFF, 0x3DFFCA28, 0x00FFFFFF),
                        null, Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(headRect, sweepPaint)
            }

            val lineFlash = (frameIndex % 16) < 8
            val topRulePaint = Paint().apply {
                color = when {
                    bStyle == "SIREN_PULSE" -> sirenCol
                    inFx && bStyle == "STAMP_SLAM" -> android.graphics.Color.WHITE
                    project.headlineAnimation == "NEON_FLASH" && lineFlash -> android.graphics.Color.CYAN
                    project.headlineAnimation == "PULSE_GLOW" && lineFlash -> themeColor
                    else -> goldColor
                }
                strokeWidth = if (bStyle == "SIREN_PULSE" || inFx || project.headlineAnimation != "NONE") 3.5f else 2f
            }
            canvas.drawLine(boxLeft, headY, boxRight, headY, topRulePaint)

            canvas.save()
            canvas.translate(boxLeft + padH + 6f * unitScale, headY + padV)
            headlineLayout.draw(canvas)
            canvas.restore()

            if (hasSub) {
                val subPaint = TextPaint().apply {
                    color = android.graphics.Color.parseColor("#FFCA28")
                    textSize = subSize
                    isFakeBoldText = true
                    isAntiAlias = true
                }
                val clippedSub = TextUtils.ellipsize(activeBreakingSub.trim(), subPaint, availTextW.toFloat(), TextUtils.TruncateAt.END).toString()
                canvas.drawText(
                    clippedSub,
                    boxLeft + padH + 6f * unitScale,
                    headY + padV + headlineLayout.height + subSize + 2f,
                    subPaint
                )
            }

            canvas.restore()

            if (project.headlinePosition == "BOTTOM") {
                reporterAnchorBottomY = ribbonY - 6f * unitScale
            }
        }

        // ================= 8. REPORTER LOWER THIRD (cleanly docked above Headline, never overlapping) =================
        if (project.showReporterCard && project.reporterName.isNotBlank() && project.headlinePosition != "CENTER") {
            val repScale = project.reporterScale.coerceIn(0.7f, 1.5f)
            val namePaint = Paint().apply {
                color = android.graphics.Color.WHITE
                textSize = 14f * unitScale * repScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val subStr = buildString {
                if (project.reporterRole.isNotBlank()) append(project.reporterRole.trim())
                if (project.reporterRole.isNotBlank() && project.location.isNotBlank()) append(" • ")
                if (project.location.isNotBlank()) append(project.location.trim())
            }
            val rolePaint = Paint().apply {
                color = goldColor
                textSize = 11f * unitScale * repScale
                isFakeBoldText = true
                isAntiAlias = true
            }
            val textW = maxOf(namePaint.measureText(project.reporterName), rolePaint.measureText(subStr))
            val repW = (textW + 58f * unitScale * repScale).coerceIn(190f * unitScale, w * 0.72f)
            val repH = 42f * unitScale * repScale
            val baseRepY = reporterAnchorBottomY - repH
            val baseRepX = if (project.reporterPosition == "BOTTOM_RIGHT") (w - repW - margin) else margin

            val repX = baseRepX + (project.reporterOffsetX * (w / 360f))
            val repY = baseRepY + (project.reporterOffsetY * (h / 640f))

            val repCard = RectF(repX, repY, repX + repW, repY + repH)
            drawSlantedPlate(
                canvas,
                repCard,
                10f * unitScale,
                Paint().apply {
                    shader = LinearGradient(
                        repX, repY, repX + repW, repY,
                        darkNavy,
                        android.graphics.Color.parseColor("#E61E293B"),
                        Shader.TileMode.CLAMP
                    )
                }
            )
            // Crimson accent bar + gold top border
            canvas.drawRect(repX, repY, repX + 6f * unitScale, repY + repH, Paint().apply { color = themeColor })
            canvas.drawLine(repX, repY, repX + repW, repY, Paint().apply { color = goldColor; strokeWidth = 1.6f })

            // Mic icon circle
            val micCx = repX + 20f * unitScale * repScale
            val micCy = repY + repH / 2f
            canvas.drawCircle(micCx, micCy, 10f * unitScale * repScale, Paint().apply { color = themeColor; isAntiAlias = true })
            canvas.drawCircle(micCx, micCy - 2f, 3.5f * unitScale * repScale, Paint().apply { color = android.graphics.Color.WHITE; isAntiAlias = true })

            canvas.drawText(project.reporterName.take(26), repX + 36f * unitScale * repScale, repY + repH * 0.48f, namePaint)
            if (subStr.isNotEmpty()) {
                canvas.drawText(subStr.take(36), repX + 36f * unitScale * repScale, repY + repH * 0.84f, rolePaint)
            }
        }
    }

    private fun fillYuvImage(image: Image, argb: IntArray, width: Int, height: Int) {
        val planes = image.planes
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        var index = 0
        for (j in 0 until height) {
            val yRowOffset = j * yRowStride
            val uvRow = j shr 1
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride

            for (i in 0 until width) {
                val c = argb[index++]
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yBuf.put(yRowOffset + i * yPixelStride, y.coerceIn(0, 255).toByte())

                if ((j and 1) == 0 && (i and 1) == 0) {
                    val uvCol = i shr 1
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    uBuf.put(uRowOffset + uvCol * uPixelStride, u.coerceIn(0, 255).toByte())
                    vBuf.put(vRowOffset + uvCol * vPixelStride, v.coerceIn(0, 255).toByte())
                }
            }
        }
    }

    private fun encodeYUV420SP(yuv420sp: ByteArray, argb: IntArray, width: Int, height: Int) {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize
        var index = 0
        for (j in 0 until height) {
            for (i in 0 until width) {
                val c = argb[index++]
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128

                yuv420sp[yIndex++] = y.coerceIn(0, 255).toByte()
                if (j % 2 == 0 && i % 2 == 0) {
                    yuv420sp[uvIndex++] = u.coerceIn(0, 255).toByte()
                    yuv420sp[uvIndex++] = v.coerceIn(0, 255).toByte()
                }
            }
        }
    }

    private fun encodeYUV420Planar(yuv420p: ByteArray, argb: IntArray, width: Int, height: Int) {
        val frameSize = width * height
        val chromaSize = frameSize / 4
        var yIndex = 0
        var uIndex = frameSize
        var vIndex = frameSize + chromaSize
        var index = 0
        for (j in 0 until height) {
            for (i in 0 until width) {
                val c = argb[index++]
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val b = c and 0xff

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128

                yuv420p[yIndex++] = y.coerceIn(0, 255).toByte()
                if (j % 2 == 0 && i % 2 == 0) {
                    yuv420p[uIndex++] = u.coerceIn(0, 255).toByte()
                    yuv420p[vIndex++] = v.coerceIn(0, 255).toByte()
                }
            }
        }
    }
}
