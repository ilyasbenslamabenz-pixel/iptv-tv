package ch.ilyas.iptvtv.player

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import ch.ilyas.iptvtv.core.Net

/**
 * Fabrique de lecteurs Media3 réglés pour l'IPTV.
 *
 * - [Mode.LIVE]    : démarrage rapide, tampon moyen, tolérant aux flux TS imparfaits.
 * - [Mode.VOD]     : grosse réserve de tampon pour éviter les coupures sur films et séries.
 * - [Mode.PREVIEW] : aperçu muet, résolution limitée pour économiser la bande passante.
 */
object PlayerFactory {

    enum class Mode { LIVE, VOD, PREVIEW }

    fun create(context: Context, mode: Mode): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Net.USER_AGENT)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(if (mode == Mode.VOD) 30_000 else 20_000)
            .setAllowCrossProtocolRedirects(true)
        val dataSource = DefaultDataSource.Factory(context, http)

        // Flux TS des serveurs IPTV : tolère les images clés non-IDR et détecte mieux les trames.
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(1500 * 188)
            .setConstantBitrateSeekingEnabled(true)

        val mediaSources = DefaultMediaSourceFactory(dataSource, extractors)
            // Plus d'essais automatiques avant d'abandonner un segment.
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(if (mode == Mode.VOD) 8 else 6))

        val loadControl = when (mode) {
            Mode.LIVE -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, 50_000, 1_500, 3_000)
            Mode.VOD -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
                .setBackBuffer(30_000, true)
            Mode.PREVIEW -> DefaultLoadControl.Builder()
                .setBufferDurationsMs(8_000, 20_000, 1_000, 2_000)
        }.setPrioritizeTimeOverSizeThresholds(true).build()

        val trackSelector = DefaultTrackSelector(context).apply {
            val p = buildUponParameters()
                .setPreferredAudioLanguages("fr", "fre", "fra")
                .setPreferredTextLanguages("fr", "fre", "fra")
                .setExceedRendererCapabilitiesIfNecessary(true)
            if (mode == Mode.PREVIEW) p.setMaxVideoSize(1280, 720)
            setParameters(p)
        }

        val renderers = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(mediaSources)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(audio, mode != Mode.PREVIEW)
            .setHandleAudioBecomingNoisy(mode != Mode.PREVIEW)
            .setWakeMode(if (mode == Mode.PREVIEW) C.WAKE_MODE_NONE else C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
            .apply {
                if (mode == Mode.PREVIEW) volume = 0f
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            }
    }

    /** Construit l'élément à lire en précisant le type quand l'extension le permet. */
    fun item(url: String, live: Boolean): MediaItem {
        val path = url.substringBefore('?').lowercase()
        val b = MediaItem.Builder().setUri(url)
        when {
            path.endsWith(".m3u8") -> b.setMimeType(MimeTypes.APPLICATION_M3U8)
            path.endsWith(".mpd") -> b.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        if (live) {
            b.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(8_000)
                    .setMinPlaybackSpeed(0.97f)
                    .setMaxPlaybackSpeed(1.03f)
                    .build()
            )
        }
        return b.build()
    }
}
