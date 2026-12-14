package `in`.nishantapps.vesper.playback

import `in`.nishantapps.vesper.*
import `in`.nishantapps.vesper.core.diagnostics.*
import `in`.nishantapps.vesper.data.catalog.*
import `in`.nishantapps.vesper.data.lossless.MonochromeMatchLog
import `in`.nishantapps.vesper.data.lossless.LosslessCatalog
import `in`.nishantapps.vesper.data.lossless.LosslessTag
import kotlinx.coroutines.cancel
import `in`.nishantapps.vesper.playback.history.*
import `in`.nishantapps.vesper.playback.audio.*
import `in`.nishantapps.vesper.playback.insights.PlaybackInsights
import `in`.nishantapps.vesper.widget.WidgetUpdates
import kotlinx.coroutines.flow.collect

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.math.sqrt

/** PCM observer: reads decoded playback only; no microphone or recording permission. */
object AudioPulse {
    @Volatile var energy: Float = 0f
    @Volatile var bass: Float = 0f
    @Volatile var beat: Float = 0f
}

internal data class PulseFrame(val energy:Float=0f,val bass:Float=0f,val beat:Float=0f)

private fun publishPulse(frame:PulseFrame) {
    AudioPulse.energy=frame.energy
    AudioPulse.bass=frame.bass
    AudioPulse.beat=frame.beat
}

/** Each decoder reports its own PCM observations. Muted/preparing decks cannot drive
 * the shared visuals, and the mixer uses the engine's audible gains during overlap. */
internal class AudiblePulseMixer(private val publish:(PulseFrame)->Unit=::publishPulse) {
    private var primary=PulseFrame()
    private var secondary=PulseFrame()
    private var a=0f
    private var b=0f
    @Synchronized fun sample(incoming:Boolean,frame:PulseFrame) {
        if(incoming)secondary=frame else primary=frame
        emit()
    }
    @Synchronized fun gains(primaryGain:Float,secondaryGain:Float) {
        a=primaryGain.coerceIn(0f,1f);b=secondaryGain.coerceIn(0f,1f)
        emit()
    }
    private fun emit() {
        fun mix(x:Float,y:Float)=sqrt((x*a)*(x*a)+(y*b)*(y*b)).coerceIn(0f,1f)
        publish(PulseFrame(mix(primary.energy,secondary.energy),
            mix(primary.bass,secondary.bass),maxOf(primary.beat*a,secondary.beat*b).coerceIn(0f,1f)))
    }
}

@UnstableApi
internal class PulseProcessor(private val publish:(PulseFrame)->Unit=::publishPulse) : BaseAudioProcessor() {
    private var low = 0f
    private var baseline = .02f
    private var envelope = 0f
    private var scratch: ByteBuffer = ByteBuffer.allocate(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val byteCount = inputBuffer.remaining()
        if (byteCount == 0) return

        // Media3 may hand back the exact ByteBuffer instance returned by getOutput(). Because
        // replaceOutputBuffer() clears and reuses BaseAudioProcessor's internal buffer, writing
        // inputBuffer straight into it throws "The source buffer is this buffer" when both
        // references point to that same buffer. Stage through a private scratch buffer that is
        // never exposed via getOutput() so reading and forwarding are always alias-safe.
        if (scratch.capacity() < byteCount) {
            scratch = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        } else {
            scratch.clear()
        }
        scratch.put(inputBuffer).flip()

        val read = scratch.duplicate().order(ByteOrder.nativeOrder())
        var total = 0.0
        var bassTotal = 0.0
        var n = 0
        while (read.remaining() >= 2) {
            val sample=read.short
            val x = sample / 32768f
            low += .025f * (x - low)
            total += (x * x).toDouble()
            bassTotal += abs(low).toDouble()
            n++
        }
        if (n > 0) {
            val rms = sqrt(total / n).toFloat()
            val b = (bassTotal / n).toFloat()
            baseline = baseline * .96f + b * .04f
            val hit = ((b - baseline * 1.18f) * 30f).coerceIn(0f, 1f)
            envelope = maxOf(hit, envelope * .86f)
            publish(PulseFrame((rms * 3.8f).coerceIn(0f,1f),
                (b * 7f).coerceIn(0f,1f),envelope))
        }
        replaceOutputBuffer(byteCount).put(scratch).flip()
    }

    override fun onFlush() {
        low = 0f
        baseline = .02f
        envelope = 0f
        publish(PulseFrame())
    }

    override fun onReset() {
        onFlush()
        scratch = ByteBuffer.allocate(0)
    }
}

@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var debugHaptics: DebugHapticPlayback? = null
    private val catalogLogScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private var catalogLogJob: kotlinx.coroutines.Job? = null
    private var catalogLogItem: Pair<String,Int>? = null
    private var lastMatchedRefresh: Pair<String,String>? = null
    private var debugHapticJob: kotlinx.coroutines.Job? = null
    private var audioProvider: DirectAudioProvider? = null
    private lateinit var lastPlayback: LastPlaybackStore
    private lateinit var insights:PlaybackInsights
    private lateinit var audioPrefs:android.content.SharedPreferences
    private var deviceEqMonitor:DeviceEqMonitor?=null
    private var deviceEqObserver:((EqRouteSnapshot)->Unit)?=null
    private lateinit var crossfade:CrossfadeEngine
    private var audioListener:android.content.SharedPreferences.OnSharedPreferenceChangeListener?=null
    private val checkpointHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val checkpoint = object : Runnable {
        override fun run() {
            session?.player?.let { if(it.isPlaying)deviceEqMonitor?.refresh();insights.sample(it);lastPlayback.save(it);WidgetUpdates.publish(applicationContext,it);ensureWidgetTick() }
            checkpointHandler.postDelayed(this, 5000L)
        }
    }

    // Only a visible lyrics-capable widget needs sub-checkpoint updates.
    // Read the real player position and avoid a launcher transaction unless the rendered line changes.
    private var widgetTickScheduled=false
    private val widgetTick=object:Runnable {
        override fun run() {
            widgetTickScheduled=false
            if(WidgetUpdates.needsLyricTicks()) {
                session?.player?.let { WidgetUpdates.publish(applicationContext,it) }
                ensureWidgetTick()
            }
        }
    }
    private fun ensureWidgetTick() {
        if(!widgetTickScheduled && session!=null && WidgetUpdates.needsLyricTicks()) {
            widgetTickScheduled=true
            checkpointHandler.postDelayed(widgetTick,500L)
        }
    }

    private fun logCatalogPlayback(player: androidx.media3.common.Player) {
        if (!BuildConfig.DEBUG) return
        val item = player.currentMediaItem
        MonochromeMatchLog.onPlayback(item?.mediaId,player.currentMediaItemIndex,player.isPlaying)
        val key = item?.let { it.mediaId to player.currentMediaItemIndex }
        if (key != catalogLogItem) {
            catalogLogJob?.cancel()
            catalogLogJob = null
            catalogLogItem = null
        }
        if (!player.isPlaying || item == null || key == null || key == catalogLogItem) return
        catalogLogItem = key
        if (MonochromeMatchLog.hasMatch(item.mediaId)) return
        if (!item.mediaId.startsWith("yt-track-")) {
            android.util.Log.d("VesperMonochrome","catalog_lookup_skipped non_remote_track")
            return
        }
        val title = item.mediaMetadata.title?.toString().orEmpty()
        val artist = item.mediaMetadata.artist?.toString().orEmpty()
        val metadataSeconds = item.mediaMetadata.extras?.getInt("vesper.seconds") ?: 0
        val seconds = player.duration.takeIf { it in 1000L..86_400_000L }?.let { ((it + 500L) / 1000L).toInt() }
            ?: metadataSeconds
        if (title.isBlank() || artist.isBlank()) {
            android.util.Log.d("VesperMonochrome","catalog_lookup_skipped missing_metadata")
            return
        }
        android.util.Log.d("VesperMonochrome","catalog_lookup_started on_playback title=" +
            LosslessCatalog.describe(title) + " artist=" + LosslessCatalog.describe(artist) + " duration=" + seconds)
        catalogLogJob = catalogLogScope.launch {
            try {
                val collected = linkedMapOf<String,LosslessCatalog.Candidate>()
                for (query in LosslessCatalog.lookupQueries(title,artist)) {
                    if (MonochromeMatchLog.hasMatch(item.mediaId)) return@launch
                    val candidates = LosslessCatalog.search(query,YouTubeKind.SONG)
                    candidates.forEach { collected[it.id] = it }
                    val match = LosslessCatalog.bestMatch(YouTubeKind.SONG,title,artist,seconds,collected.values.toList())
                    if (match != null) {
                        MonochromeMatchLog.remember(mapOf(item.mediaId to LosslessTag(match.id,YouTubeKind.SONG)))
                        return@launch
                    }
                }

                if (!MonochromeMatchLog.hasMatch(item.mediaId)) {
                    LosslessCatalog.logRejections(title,artist,seconds,collected.values.toList())
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("VesperMonochrome","catalog_lookup_failed " + e.javaClass.simpleName) }
        }
    }

    private fun refreshMatchedCurrentTrack(trackId: String) {
        val player = session?.player ?: return
        val active = player.currentMediaItem ?: return
        if (active.mediaId != trackId || !trackId.startsWith("yt-track-") ||
            active.mediaMetadata.extras?.getString("vesper.scope") != playbackScope(applicationContext)) return
        val key = trackId to active.uid
        if (lastMatchedRefresh == key) return
        lastMatchedRefresh = key
        val index = player.currentMediaItemIndex
        val position = player.currentPosition
        val shouldPlay = player.playWhenReady
        android.os.Handler(player.applicationLooper).post {
            if (player.currentMediaItem != active || player.currentMediaItemIndex != index) return@post
            player.stop()
            player.replaceMediaItem(index,active.buildUpon().setTag("vesper-match-refresh").build())
            player.seekTo(index,position)
            player.prepare()
            player.playWhenReady=shouldPlay
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioPrefs=audioPreferences(applicationContext)
        val eqStore=DeviceEqStore(audioPrefs)
        val eqMonitor=DeviceEqMonitor.get(applicationContext)
        deviceEqMonitor=eqMonitor
        eqMonitor.refresh(true)
        // Each AudioSink owns its processors; a shared processor instance would mix two decode threads.
        val toneProcessors=CopyOnWriteArrayList<ToneProcessor>()
        val primaryTones=CopyOnWriteArrayList<ToneProcessor>()
        val pulses=AudiblePulseMixer()
        fun renderers(incoming:Boolean)=object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(PulseProcessor{pulses.sample(incoming,it)},ToneProcessor(eqStore.effective(eqMonitor.snapshot)).also{tone->toneProcessors.add(tone);if(!incoming)primaryTones.add(tone)}))
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(false)
                .build()
        }
        val youtube = InnerTubeClient(applicationContext)
        val provider = InnerTubeXAudioProvider(youtube)
        audioProvider = provider
        val http = DefaultHttpDataSource.Factory().setUserAgent(youtube.agent)
            .setConnectTimeoutMs(10000).setReadTimeoutMs(15000)
        val sources = RemoteMediaSourceFactory(
            applicationContext, provider, DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)), http
        )
        val player = ExoPlayer.Builder(this, renderers(false))
            .setMediaSourceFactory(sources.setLoadErrorHandlingPolicy(
                object : DefaultLoadErrorHandlingPolicy() {
                    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                        val causes = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.toList()
                        if (causes.any { it is RemoteAudioUnavailable || it is AuthorizedFlacFailure }) return C.TIME_UNSET
                        val responseCode = causes.filterIsInstance<MediaHttpFailure>().firstOrNull()?.status
                            ?: causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                        // Rebuild the source rather than retry a stale HLS manifest or SABR store.
                        if (responseCode == 403 || responseCode == 401 ||
                            responseCode == 410 || causes.any { it is MediaTransientFailure }) {
                            return C.TIME_UNSET
                        }
                        return super.getRetryDelayMsFor(loadErrorInfo)
                    }
                }
            ))
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000,30_000,1_000,2_000)
                .setPrioritizeTimeOverSizeThresholds(true).build())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Native playlist preloading reuses the next media period, avoiding a second decoder
        // and preserving encoder delay/padding for supported gapless formats.
        player.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(10_000_000L))
        // The crossfade deck mirrors the primary audio chain but never takes audio focus or noisy routing:
        // it only overlaps the incoming track while the primary player keeps the MediaSession.
        crossfade = CrossfadeEngine(deckFactory = {
            ExoPlayer.Builder(this, renderers(true))
                .setMediaSourceFactory(sources)
                .setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(8_000,16_000,750,1_500)
                    .setPrioritizeTimeOverSizeThresholds(true).build())
                .setAudioAttributes(AudioAttributes.DEFAULT, false)
                .setHandleAudioBecomingNoisy(false)
                .build()
        },onAudibleGains=pulses::gains,analyze=AdaptiveAudioAnalysis(applicationContext)::plan,
            downloadedEdge={from,to->adaptiveCrossfadeReady(applicationContext,from,to)})
        fun applyAudioPreferences() {
            val settings=eqStore.effective(eqMonitor.snapshot)
            toneProcessors.forEach { it.preferences=settings }
            player.skipSilenceEnabled=settings.skipSilence
            crossfade.updateCrossfade(settings.crossfadeSeconds,settings.adaptiveCrossfade)
        }
        applyAudioPreferences()
        crossfade.attach(player)
        deviceEqObserver=({ _:EqRouteSnapshot -> applyAudioPreferences() }).also(eqMonitor::observe)
        audioListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,_ ->
            checkpointHandler.post { if(session!=null)applyAudioPreferences() }
        }.also(audioPrefs::registerOnSharedPreferenceChangeListener)
        lastPlayback = LastPlaybackStore(applicationContext)
        insights=PlaybackInsights(applicationContext)
        // Restore the queue but do not prepare or autoplay on launch.
        lastPlayback.read()?.let { saved ->
            val items = saved.record.tracks.mapNotNull { playbackItem(applicationContext, saved.record, it) }
            if (items.size == saved.record.tracks.size && saved.index in items.indices) {
                player.setMediaItems(items, saved.index, saved.position)
                player.shuffleModeEnabled = saved.shuffled
                player.repeatMode = saved.repeatMode
            }
        }
        val history=ListeningHistory(applicationContext)
        player.addListener(object : androidx.media3.common.Player.Listener {
            private var recordedItem: androidx.media3.common.MediaItem? = null
            private var recordedIndex = -1
            override fun onEvents(player: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                logCatalogPlayback(player)
                if(player.isPlaying)eqMonitor.refresh()
                insights.sample(player,events.contains(androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION))
                if(player.currentMediaItem!=recordedItem || player.currentMediaItemIndex!=recordedIndex) {
                    recordedItem=null
                    recordedIndex=-1
                }
                if(player.isPlaying && player.currentMediaItem!=null && recordedItem==null) {
                    history.record(player)
                    recordedItem=player.currentMediaItem
                    recordedIndex=player.currentMediaItemIndex
                }
                if (events.contains(androidx.media3.common.Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(androidx.media3.common.Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                    events.contains(androidx.media3.common.Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(androidx.media3.common.Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                    events.contains(androidx.media3.common.Player.EVENT_REPEAT_MODE_CHANGED)) lastPlayback.save(player)
                WidgetUpdates.publish(applicationContext,player)
                ensureWidgetTick()
            }
            private var recoveredItem: androidx.media3.common.MediaItem? = null
            private var recoveredIndex = -1
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                primaryTones.forEach{it.newTrack()}
                if (mediaItem != recoveredItem || player.currentMediaItemIndex != recoveredIndex) {
                    recoveredItem = null
                    recoveredIndex = -1
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                debugPlayback("state_" + when (state) {
                    androidx.media3.common.Player.STATE_IDLE -> "idle"
                    androidx.media3.common.Player.STATE_BUFFERING -> "buffering"
                    androidx.media3.common.Player.STATE_READY -> "ready"
                    androidx.media3.common.Player.STATE_ENDED -> "ended"
                    else -> "unknown"
                })
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                debugPlayback("play_when_ready_${playWhenReady}_reason_$reason")
            }
            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason:Int) {
                debugPlayback("playback_suppression_$playbackSuppressionReason")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                debugPlayback("is_playing_" + isPlaying)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val active = player.currentMediaItem
                if (active != null && sources.fallbackFromFlac(active.mediaId)) {
                    val index=player.currentMediaItemIndex
                    val position=player.currentPosition
                    val shouldPlay=player.playWhenReady
                    debugPlayback("authorized_flac_fallback playback_error_" + error.errorCode)
                    android.os.Handler(player.applicationLooper).post {
                        if(player.currentMediaItem != active || player.currentMediaItemIndex != index || player.playerError !== error) return@post
                        player.stop()
                        // Replace the failed source, retaining its stable ID, queue and position.
                        player.replaceMediaItem(index,active.buildUpon().setTag("vesper-flac-fallback").build())
                        player.seekTo(index,position)
                        player.prepare()
                        player.playWhenReady=shouldPlay
                    }
                    return
                }
                debugPlayback("player_error_" + error.errorCode)
                ErrorReporter.report("playback", "player_error", error, error.errorCode)
                val item = player.currentMediaItem ?: return
                if (item.localConfiguration?.uri?.scheme != "vesper-yt" ||
                    !canReprepareMedia(error)) return
                val index = player.currentMediaItemIndex
                if (recoveredItem == item && recoveredIndex == index) return
                recoveredItem = item
                recoveredIndex = index
                val revision = provider.sessionRevision
                val position = player.currentPosition
                val shouldPlay = player.playWhenReady
                android.os.Handler(player.applicationLooper).post {
                    if (player.currentMediaItem != item || player.currentMediaItemIndex != index ||
                        provider.sessionRevision != revision || player.playerError !== error) return@post
                    debugPlayback("transport_recovery_reprepare")
                    sources.invalidate()
                    player.stop()
                    player.seekTo(index, position)
                    player.prepare()
                    player.playWhenReady = shouldPlay
                }
            }
        })
        val activity = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(activity).build()
        catalogLogScope.launch {
            MonochromeMatchLog.newMatches.collect(::refreshMatchedCurrentTrack)
        }
        if (BuildConfig.DEBUG) {
            debugHaptics = DebugHapticPlayback(this, player)
            debugHapticJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                DebugHapticTracks.track.collect { debugHaptics?.refresh() }
            }
        }
        WidgetUpdates.publish(applicationContext,player)
        checkpointHandler.postDelayed(checkpoint, 5000L)
        ensureWidgetTick()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        checkpointHandler.removeCallbacks(checkpoint)
        checkpointHandler.removeCallbacks(widgetTick)
        audioListener?.let(audioPrefs::unregisterOnSharedPreferenceChangeListener)
        audioListener=null
        deviceEqObserver?.let{deviceEqMonitor?.unobserve(it)}
        deviceEqObserver=null;deviceEqMonitor=null
        catalogLogScope.cancel()
        MonochromeMatchLog.onPlayback(null,-1,false)
        debugHapticJob?.cancel()
        debugHaptics?.close()
        debugHaptics=null
        crossfade.release()
        session?.let { insights.sample(it.player);lastPlayback.save(it.player); WidgetUpdates.publish(applicationContext,it.player,stopped=true); it.player.release(); it.release() }
        session = null
        WidgetUpdates.detach()
        audioProvider?.close()
        audioProvider = null
        super.onDestroy()
    }
}
