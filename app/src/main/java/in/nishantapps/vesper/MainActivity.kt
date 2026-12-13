package `in`.nishantapps.vesper

import `in`.nishantapps.vesper.core.diagnostics.*
import `in`.nishantapps.vesper.core.model.*
import `in`.nishantapps.vesper.core.state.*
import `in`.nishantapps.vesper.data.session.SessionChallengeLayer
import `in`.nishantapps.vesper.data.home.*
import `in`.nishantapps.vesper.data.updates.*
import `in`.nishantapps.vesper.playback.*
import `in`.nishantapps.vesper.playback.insights.*
import `in`.nishantapps.vesper.ui.insights.*
import `in`.nishantapps.vesper.playback.audio.EqPreset
import `in`.nishantapps.vesper.ui.account.*
import `in`.nishantapps.vesper.ui.adaptive.AdaptiveRoom
import `in`.nishantapps.vesper.ui.adaptive.LocalAdaptiveLayout
import `in`.nishantapps.vesper.ui.album.*
import `in`.nishantapps.vesper.ui.components.*
import `in`.nishantapps.vesper.ui.home.*
import `in`.nishantapps.vesper.ui.library.*
import `in`.nishantapps.vesper.ui.navigation.*
import `in`.nishantapps.vesper.ui.onboarding.*
import `in`.nishantapps.vesper.ui.player.*
import `in`.nishantapps.vesper.ui.player.share.ShareClipContent
import `in`.nishantapps.vesper.ui.player.share.SongShareSheet
import `in`.nishantapps.vesper.ui.player.share.ClipShareTarget
import `in`.nishantapps.vesper.ui.playlists.*
import `in`.nishantapps.vesper.ui.search.*
import `in`.nishantapps.vesper.ui.settings.*
import `in`.nishantapps.vesper.ui.theme.*

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.*

class MainActivity : ComponentActivity() {
    private val room by viewModels<RoomModel>()
    private val updates by viewModels<UpdateController>()
    private var widgetOpen by mutableStateOf(false)
    private fun handleWidgetIntent(intent:Intent?) {
        widgetOpen=intent?.action==`in`.nishantapps.vesper.widget.WidgetActionReceiver.OPEN
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideStatusBar()
        handleWidgetIntent(intent)
        updates.start()
        setContent {
            LaunchedEffect(widgetOpen,room.currentRecord) {
                if(widgetOpen){room.showPlayer();widgetOpen=false}
            }
            Box(Modifier.fillMaxSize()) {
                RecordRoom(room,updates)
                SessionChallengeLayer()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        room.setUiVisible(true)
        `in`.nishantapps.vesper.data.session.VesperSession.warm()
        // Renews a stored Monochrome playback session before it expires; a no-op when no
        // session exists, so it never prompts anyone who is not using that gate.
        `in`.nishantapps.vesper.data.monochrome.MonochromeSessions.of(this).renewIfStale()
    }
    override fun onStop() {
        room.setUiVisible(false)
        super.onStop()
    }

    private fun hideStatusBar() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }
}
@Composable
internal fun RecordRoom(m:RoomModel,updates:UpdateController) {
    val playingRecord=m.currentRecord
    val playingTrack=playingRecord?.tracks?.getOrNull(m.trackIndex)
    val themeRecord=playingRecord?.let { r -> playingTrack?.let(r::forQueueTrack) ?: r }
    val prepared=rememberPreparedFluid(themeRecord,m.youtubeAccountRevision)
    val target=remember(prepared) { artworkAccent(prepared?.takeIf { it.fromArtwork }?.pigment) }
    val accent by androidx.compose.animation.animateColorAsState(target,
        tween(1800,easing=FastOutSlowInEasing),label="artwork accent")
    MaterialTheme(colorScheme=darkColorScheme(background=Night,surface=Color(0xff251d27),onSurface=Ink,
        primary=accent,onPrimary=Night,primaryContainer=artworkTrackColor(accent),onPrimaryContainer=Ink,
        secondary=accent,tertiary=accent)) {
        Box(Modifier.fillMaxSize()) {
            AdaptiveRoom(m) { RecordRoomContent(m,themeRecord,prepared,updates) }
            // Monochrome's playback gate lives here: it renders nothing until a session needs
            // renewing, then shows the 300×65 Turnstile widget (off-screen while it solves itself).
            val gateContext=androidx.compose.ui.platform.LocalContext.current
            val monochromeSession=remember(gateContext) {
                `in`.nishantapps.vesper.data.monochrome.MonochromeSessions.of(gateContext)
            }
            MonochromeChallengeHost(monochromeSession,
                Modifier.align(Alignment.BottomCenter).padding(bottom=96.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
private fun RecordRoomContent(m:RoomModel,themeRecord:Record?,prepared:PreparedFluid?,updates:UpdateController) {
    val audio=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ it?.let { uri->m.importAudio(uri) } }
    val offlineAudio=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ it?.let { uri->m.importAudio(uri,downloaded=true) } }
    val playlistImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(m::importPlaylistFile) }
    var exportId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val exportJson=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        exportId?.let { id -> if(uri!=null)m.exportPlaylistFile(id,uri) }
        exportId=null
    }
    val exportM3u=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        exportId?.let { id -> if(uri!=null)m.exportPlaylistFile(id,uri,true) }
        exportId=null
    }
    fun exportPlaylist(record:Record,m3u:Boolean) {
        exportId=record.id
        val name=record.title.replace(Regex("""[^\p{L}\p{N} _-]"""),"_").take(70).ifBlank { "playlist" }
        if(m3u)exportM3u.launch("$name.m3u") else exportJson.launch("$name.vesper.json")
    }
    var coverFor by remember { mutableStateOf<Record?>(null) }
    val cover=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){ uri -> val record=coverFor; if(uri!=null && record!=null)m.setCover(record,uri) }
    val chooseCover:(Record)->Unit={ coverFor=it;cover.launch(arrayOf("image/*")) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var insightPeriod by remember { mutableStateOf(InsightPeriod.WEEK) }
    var chosenMix by remember(m.youtubeAccountRevision) { mutableStateOf<Record?>(null) }
    val insightScope=rememberCoroutineScope()
    var playlistSong by remember { mutableStateOf<SongMenuTarget?>(null) }
    var clipSong by remember { mutableStateOf<Record?>(null) }
    var sharePosition by remember { mutableLongStateOf(0L) }
    var storyTarget by remember { mutableStateOf<ClipShareTarget?>(null) }
    var playlistSort by remember(m.selected?.id) { mutableStateOf(PlaylistSort.MANUAL) }
    var libraryLayoutTarget by remember { mutableStateOf(LibraryLayoutTarget.ALL) }
    var confirmHomeReset by remember { mutableStateOf(false) }
    var showAccountLogin by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var homeEditing by remember { mutableStateOf(false) }
    var homePicker by remember { mutableStateOf(false) }
    var homeMenu by remember { mutableStateOf<HomeMenuAnchor?>(null) }
    LaunchedEffect(m.screen) { if (m.screen != Screen.HOME) homeEditing = false }
    LaunchedEffect(homeEditing) { if(!homeEditing) { homePicker=false;homeMenu=null } }
    val editingHome = m.screen==Screen.HOME && homeEditing
    val context=androidx.compose.ui.platform.LocalContext.current
    val releasePrefs=remember(context){context.getSharedPreferences("release_notes",0)}
    val previousVersion=remember { releasePrefs.getString("seen_version",null) }
    LaunchedEffect(Unit) {
        val updated=runCatching {
            @Suppress("DEPRECATION")
            val info=context.packageManager.getPackageInfo(context.packageName,0)
            info.lastUpdateTime>info.firstInstallTime
        }.getOrDefault(false)
        if(`in`.nishantapps.vesper.data.updates.shouldShowChangelog(previousVersion,BuildConfig.VERSION_NAME,updated,BuildConfig.DEBUG)) {
            sheet="What's new"
        } else releasePrefs.edit().putString("seen_version",BuildConfig.VERSION_NAME).apply()
    }
    // Download progress is only useful if notifications are allowed; ask once, when useful.
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if(m.hasActiveDownloads && android.os.Build.VERSION.SDK_INT>=33) {
        LaunchedEffect(Unit) {
            val granted=context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if(!granted)notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val tour=remember(context){TourController(context.applicationContext)}
    val tourRegistry=remember{TourRegistry()}
    val tourTarget=tour.step?.target?.let { tourRegistry.bounds[it] }?.takeIf{it.width>0 && it.height>0}

    val homeViewport=remember(m.youtubeAccountRevision) { HomeViewportStore(context,playbackScope(context)) }
    var homeHeaderCollapsed by remember(homeViewport) { mutableStateOf(homeViewport.headerCollapsed) }
    val homeScroll = key(m.youtubeAccountRevision) { rememberLazyListState() }
    val searchScroll = rememberLazyListState()
    val libraryScroll = rememberLazyListState()
    val settingsScroll = rememberScrollState()
    val playbackOptionsScroll = rememberScrollState()
    val browseScroll = rememberLazyListState()
    val adaptiveLayout=LocalAdaptiveLayout.current
    val effectiveMiniStyle=if(adaptiveLayout.compact || adaptiveLayout.short)MiniPlayerStyle.COMPACT else m.miniPlayerStyle
    val miniRecord = m.currentRecord?.takeIf { !it.isDemo && it.tracks.getOrNull(m.trackIndex) != null }
    // Only reserve room at the end of scrollable content, never shrink its viewport.
    val chromeClearance = 82.dp + if (miniRecord != null) effectiveMiniStyle.height.dp else 0.dp
    val homeClearance by animateDpAsState(if(editingHome)0.dp else chromeClearance,tween(300,easing=FastOutSlowInEasing),label="home edit clearance")
    // Reserve the header/cutout only at the beginning of scrollable feeds.
    // The viewport itself extends behind the former status-bar area.
    val topClearance = 64.dp + WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val feedInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
    LaunchedEffect(m.remoteBrowseTitle) { browseScroll.scrollToItem(0) }
    LaunchedEffect(m.searchInput, m.searchTab, m.playlistSearchFilter, m.source) { searchScroll.scrollToItem(0) }
    LaunchedEffect(m.message) { m.message?.let { message=it; m.message=null } }
    LaunchedEffect(message) { if(message!=null) { delay(2800);message=null } }
    BackHandler(m.screen!=Screen.HOME || sheet!=null || m.songMenu!=null || m.qualityDetails!=null || homeEditing || confirmHomeReset) {
        if(m.qualityDetails!=null)m.closeQualityDetails() else if(m.songMenu!=null) m.closeSongMenu() else if(confirmHomeReset) confirmHomeReset=false else if(sheet!=null) sheet=null else if(homePicker) homePicker=false else if(homeEditing) homeEditing=false else m.back()
    }
    val showChrome=m.screen in listOf(Screen.HOME,Screen.SEARCH,Screen.LIBRARY,Screen.BROWSE,Screen.SETTINGS)
    val bottomModalOpen = sheet!=null || m.songMenu!=null || showAccountLogin || confirmHomeReset || homePicker || homeMenu!=null
    val searchKeyboardVisible=m.screen==Screen.SEARCH && WindowInsets.ime.getBottom(LocalDensity.current)>0
    val showMini = !editingHome && !bottomModalOpen && !searchKeyboardVisible && miniRecord != null && (showChrome || m.screen == Screen.ALBUM)
    val miniVisibility=remember { MutableTransitionState(showMini) }
    miniVisibility.targetState=showMini
    val miniLens=miniVisibility.currentState || miniVisibility.targetState
    val atTop by remember(m.screen) { derivedStateOf {
        when(m.screen) {
            Screen.HOME -> !homeScroll.canScrollBackward
            Screen.SEARCH -> !searchScroll.canScrollBackward
            Screen.LIBRARY -> !libraryScroll.canScrollBackward
            Screen.SETTINGS -> !settingsScroll.canScrollBackward
            Screen.BROWSE -> !browseScroll.canScrollBackward
            else -> true
        }
    } }
    val scrolling by remember(m.screen) { derivedStateOf {
        when(m.screen) {
            Screen.HOME -> homeScroll.isScrollInProgress
            Screen.SEARCH -> searchScroll.isScrollInProgress
            Screen.LIBRARY -> libraryScroll.isScrollInProgress
            Screen.SETTINGS -> settingsScroll.isScrollInProgress
            Screen.BROWSE -> browseScroll.isScrollInProgress
            else -> false
        }
    } }
    var headerCollapsed by remember(m.screen) { mutableStateOf(false) }
    LaunchedEffect(atTop,m.screen) { if(atTop && m.screen!=Screen.HOME) headerCollapsed = false }
    fun collapseHeader(value: Boolean) {
        if(m.screen==Screen.HOME) {
            homeHeaderCollapsed=value
            homeViewport.setHeaderCollapsed(value)
        } else headerCollapsed=value
    }
    val threshold = with(LocalDensity.current) { 12.dp.toPx() }
    val headerScroll = remember(m.screen,threshold,homeViewport) {
        object : NestedScrollConnection {
            private var travel = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                // Observe vertical feed motion without consuming it or changing the scroll position.
                if (source == NestedScrollSource.UserInput && abs(consumed.y) > abs(consumed.x) && consumed.y != 0f) {
                    if (travel * consumed.y < 0f) travel = 0f
                    travel += consumed.y
                    if (travel <= -threshold) { collapseHeader(true); travel = 0f }
                    else if (travel >= threshold) { collapseHeader(false); travel = 0f }
                }
                return Offset.Zero
            }
        }
    }
    val showHeader = m.screen !in listOf(Screen.SEARCH,Screen.LIBRARY) && showChrome && (atTop || !(if(m.screen==Screen.HOME)homeHeaderCollapsed else headerCollapsed) || homeEditing)
    val glassHeader = showChrome && !atTop
    val headerVisibility = remember { MutableTransitionState(showHeader) }
    headerVisibility.targetState = showHeader
    var interacting by remember { mutableStateOf(false) }
    var activityTick by remember { mutableIntStateOf(0) }
    var navIdle by remember { mutableStateOf(false) }
    val idleAllowed = tour.group==null && m.hideIdleNavigation && showChrome && showMini && m.playing && !homeEditing && sheet == null && !showAccountLogin && !confirmHomeReset && !homePicker && homeMenu==null
    LaunchedEffect(idleAllowed, interacting, scrolling, activityTick, m.screen, m.searchInput, m.source) {
        navIdle = false
        if (idleAllowed && !interacting && !scrolling) {
            delay(5_000L)
            navIdle = true
        }
    }
    val showNav = !editingHome && !bottomModalOpen && !searchKeyboardVisible && showChrome && (!idleAllowed || !navIdle || interacting || scrolling)
    // Wait for real controls and navigation animations; never spotlight a missing mini-player.
    val candidateTour=when {
        bottomModalOpen || editingHome || searchKeyboardVisible -> null
        m.screen==Screen.HOME && tour.progress.canShow(TourGroup.HOME) -> TourGroup.HOME
        m.screen==Screen.PLAYER && miniRecord!=null && tour.progress.canShow(TourGroup.PLAYER) -> TourGroup.PLAYER
        showMini && tour.progress.canShow(TourGroup.MINI) -> TourGroup.MINI
        else -> null
    }
    LaunchedEffect(candidateTour,tour.group) {
        if(tour.group!=null && tour.group!=candidateTour)tour.suspendTour()
        if(candidateTour!=null && tour.group==null) {
            delay(550)
            tour.start(candidateTour)
        }
    }
    LaunchedEffect(tour.group,tour.index,tourTarget!=null) {
        if(tour.group!=null && tourTarget==null) {
            delay(1800)
            if(tour.step?.target?.let{tourRegistry.bounds[it]}?.let{it.width>0 && it.height>0}!=true)tour.next()
        }
    }
    val navVisibility = remember { MutableTransitionState(showNav) }
    navVisibility.targetState = showNav
    val headerLens = glassHeader && (headerVisibility.currentState || headerVisibility.targetState)
    val navLens = navVisibility.currentState || navVisibility.targetState
    var navBounds by remember { mutableStateOf<Rect?>(null) }
    var miniBounds by remember { mutableStateOf<Rect?>(null) }
    var headerBounds by remember { mutableStateOf<Rect?>(null) }
    var addWidgetBounds by remember { mutableStateOf<Rect?>(null) }
    var doneBounds by remember { mutableStateOf<Rect?>(null) }
    var modalBounds by remember { mutableStateOf<Rect?>(null) }
    val activePopup=when {
        showAccountLogin -> "login"
        confirmHomeReset -> "reset"
        m.qualityDetails!=null -> "quality-details"
        m.songMenu!=null -> "song-menu"
        sheet!=null -> "sheet:"+sheet
        editingHome && homePicker -> "widgets"
        editingHome && homeMenu!=null -> "layout"
        else -> null
    }
    // Collect progress inside the update sheet; only observe readiness here,
    // to avoid recomposing the entire playback UI with every downloaded chunk.
    val readyTag by produceState<String?>(null,updates) {
        updates.state.collect { state -> value=(state as? AppUpdateState.Ready)?.update?.release?.tag }
    }
    LaunchedEffect(readyTag,activePopup,editingHome,storyTarget) {
        val tag=readyTag ?: return@LaunchedEffect
        if(activePopup=="sheet:Software update")updates.claimPrompt(tag)
        else if(activePopup==null && !editingHome && storyTarget==null && updates.claimPrompt(tag)) {
            sheet="Software update"
        }
    }
    var lastPopup by remember { mutableStateOf<String?>(null) }
    var lastSong by remember { mutableStateOf<SongMenuTarget?>(null) }
    var lastQuality by remember { mutableStateOf(m.qualityDetails) }
    var lastMenu by remember { mutableStateOf<HomeMenuAnchor?>(null) }
    SideEffect {
        if(activePopup!=null) lastPopup=activePopup
        if(homeMenu!=null) lastMenu=homeMenu
        m.songMenu?.let { lastSong=it }
        m.qualityDetails?.let{lastQuality=it}
    }
    val modalVisibility=remember { MutableTransitionState(false) }
    modalVisibility.targetState=activePopup!=null
    val modalLens=modalVisibility.currentState || modalVisibility.targetState
    val shownPopup=activePopup ?: lastPopup
    val modalFocus=androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(activePopup) {
        if(activePopup!=null) modalFocus.clearFocus(force=true)
    }
    LaunchedEffect(homeMenu,m.remoteHomeSections,m.remoteHome,m.remoteExplore) {
        val key=homeMenu?.key
        if(key!=null && homeSections(m).none { it.homeKey()==key })homeMenu=null
    }
    fun dismissPopup(returnToParent:Boolean=false) {
        when(shownPopup) {
            "login" -> if(!m.youtubeAccountBusy) { m.cancelYoutubeLogin();showAccountLogin=false }
            "reset" -> confirmHomeReset=false
            "widgets" -> homePicker=false
            "layout" -> homeMenu=null
            "quality-details" -> m.closeQualityDetails()
            "song-menu" -> m.closeSongMenu()
            "sheet:Equalizer preset" -> sheet=if(returnToParent)"Playback settings" else null
            "sheet:Personal mix" -> sheet=if(returnToParent)"Made for you" else null
            else -> sheet=null
        }
    }
    val editVisibility=remember { MutableTransitionState(editingHome) }
    editVisibility.targetState=editingHome
    val editLens=editVisibility.currentState || editVisibility.targetState
    var feedOrigin by remember { mutableStateOf(Offset.Zero) }
    var homeDrag by remember { mutableStateOf<HomeDragOverlay?>(null) }
    val dragOverlay = homeDrag.takeIf { m.screen == Screen.HOME && homeEditing }
    val density = LocalDensity.current
    val dragInset = with(density) { HomeEditFrameInset.toPx() }
    val dragRect = dragOverlay?.bounds?.let { Rect(it.left+dragInset,it.top,it.right-dragInset,it.bottom) }
    val fullRefraction=m.backgroundPreferences.fullRefraction
    val lensEffect = rememberGlassRefraction(
        navBounds?.takeIf { navLens }?.translate(-feedOrigin),
        miniBounds?.takeIf { miniLens }?.translate(-feedOrigin),
        headerBounds?.takeIf { headerLens }?.translate(-feedOrigin),
        dragRect?.translate(-feedOrigin),
        addWidgetBounds?.takeIf { editLens }?.translate(-feedOrigin),
        doneBounds?.takeIf { editLens }?.translate(-feedOrigin),
        modalBounds?.takeIf { modalLens }?.translate(-feedOrigin),
        fullRefraction && (headerLens || navLens || miniLens || editLens || modalLens || dragRect != null),
        miniCornerRadius=effectiveMiniStyle.radius.dp
    )
    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalTourRegistry provides tourRegistry) {
    SharedTransitionLayout(Modifier.fillMaxSize().then(if(tourTarget!=null)Modifier.clearAndSetSemantics{} else Modifier)
        .tourBackdrop(tourTarget)) {
    val playerShared=this
    Box(Modifier.fillMaxSize().background(Night)
        .onPreviewKeyEvent { activityTick++; navIdle = false; false }
        .pointerInput(Unit) {
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.any { it.pressed }
                        if (pressed != interacting) {
                            interacting = pressed
                            activityTick++
                            navIdle = false
                        }
                    }
                }
            } finally { interacting = false }
        }) {
        SharedTransitionLayout(Modifier.fillMaxSize().then(if(modalLens) Modifier.clearAndSetSemantics {} else Modifier)
            .onGloballyPositioned { if(fullRefraction)feedOrigin = it.positionInRoot() }
            .then(if(lensEffect != null) Modifier.graphicsLayer { renderEffect = lensEffect } else Modifier)) {
            Box(Modifier.fillMaxSize()) {
            AppBackground(themeRecord,m.playing,m.youtubeAccountRevision,prepared,m.backgroundPreferences,
                motionEnabled=m.motionBackground,busy=scrolling || interacting,modifier=Modifier.fillMaxSize())
            AnimatedContent(targetState=m.screen,modifier=Modifier.fillMaxSize(),transitionSpec={
                if (initialState==Screen.LOADING && targetState==Screen.ALBUM) {
                    fadeIn(tween(630)) togetherWith fadeOut(tween(420,delayMillis=80))
                } else if(initialState==Screen.PLAYER) {
                    fadeIn(tween(380,delayMillis=30)) togetherWith
                        (slideOutVertically(tween(420,easing=FastOutSlowInEasing)){(it*.62f).toInt()}+
                            fadeOut(tween(300))+scaleOut(tween(420),targetScale=.88f))
                } else if(targetState==Screen.PLAYER) {
                    (slideInVertically(tween(420,easing=FastOutSlowInEasing)){(it*.42f).toInt()}+
                        fadeIn(tween(320))+scaleIn(tween(420),initialScale=.94f)) togetherWith fadeOut(tween(300))
                } else {
                    (fadeIn(tween(300,delayMillis=35))+scaleIn(tween(340),initialScale=.985f)) togetherWith
                        (fadeOut(tween(220))+scaleOut(tween(250),targetScale=1.014f))
                }
            },label="screen") { route ->
                val detail=route in listOf(Screen.LOADING,Screen.ALBUM,Screen.PLAYER)
                val backdrop=if(route==Screen.PLAYER)m.currentRecord ?:m.selected else m.selected
                val artHandoff=if(backdrop != null && (route==Screen.ALBUM||route==Screen.LOADING)) {
                    Modifier.sharedElement(
                        state=rememberSharedContentState(key="sleeve-${backdrop.id}"),
                        animatedVisibilityScope=this@AnimatedContent,
                        boundsTransform={ _,_->tween(630,easing=FastOutSlowInEasing) }
                    )
                } else Modifier
                AlbumBannerContrastScope(if(route==Screen.ALBUM)backdrop else null) {
                    // Album artwork stays visible, but fades into the shared fluid instead of
                    // replacing it with a separate opaque background.
                    if(route==Screen.ALBUM && backdrop != null) AlbumBackdrop(backdrop,artHandoff,transparentBody=true)
                    Column(Modifier.fillMaxSize().windowInsetsPadding(if (detail) WindowInsets.safeDrawing else feedInsets)) {
                        Box(Modifier.weight(1f).then(if (!detail) Modifier.nestedScroll(headerScroll) else Modifier)) {
                            when(route) {
                                Screen.HOME -> HomeScreen(m,homeScroll,{ sheet="About" },homeClearance,topClearance,homeEditing,{ homeEditing=it },{ homeDrag=it },homeViewport,homePicker,{homePicker=it},homeMenu,{homeMenu=it})
                                Screen.SEARCH -> SearchScreen(m,searchScroll,if(searchKeyboardVisible)0.dp else chromeClearance,topClearance)
                                Screen.LIBRARY -> LibraryScreen(m,libraryScroll,{sheet="Add to library"},chromeClearance,topClearance,
                                    onLayout={target->libraryLayoutTarget=target;sheet="Library layout"},
                                    importDownload={offlineAudio.launch(arrayOf("audio/*"))},downloadAudio={m.clearDownloadError();sheet="Download audio"},
                                    manageDownloads={sheet="Downloads"},
                                    clearHistory={sheet="Clear listening history"},
                                    refreshPlaylists={sheet="Sync playlists"},openMixes={sheet="Made for you"})
                                Screen.BROWSE -> BrowseScreen(m,browseScroll,chromeClearance,topClearance)
                                Screen.LOADING -> LoadingScreen(m,artHandoff)
                                Screen.ALBUM -> {
                                    val r=m.selected
                                    if(r?.isNativePlaylist==true)NativePlaylistScreen(m,r,{sheet=it},if(miniRecord!=null)effectiveMiniStyle.albumClearance.dp else 0.dp,playlistSort)
                                    else AlbumScreen(m,{ sheet=it },if(miniRecord != null) effectiveMiniStyle.albumClearance.dp else 0.dp)
                                }
                                Screen.PLAYER -> {
                                    val visibility=this@AnimatedContent
                                    val handoff=with(playerShared) {
                                        Modifier.sharedBounds(rememberSharedContentState("now-playing-artwork"),
                                            animatedVisibilityScope=visibility,
                                            boundsTransform={_,_->tween(460,easing=FastOutSlowInEasing)},
                                            resizeMode=SharedTransitionScope.ResizeMode.ScaleToBounds(),
                                            enter=fadeIn(tween(260)),exit=fadeOut(tween(260)))
                                    }
                                    val metadata=with(playerShared) {
                                        Modifier.sharedBounds(rememberSharedContentState("now-playing-metadata"),
                                            animatedVisibilityScope=visibility,
                                            boundsTransform={_,_->tween(460,easing=FastOutSlowInEasing)},
                                            resizeMode=SharedTransitionScope.ResizeMode.ScaleToBounds(),
                                            enter=fadeIn(tween(220)),exit=fadeOut(tween(220)))
                                    }
                                    PlayerScreen(m,chooseCover,{sheet=it},artHandoff=handoff,metadataHandoff=metadata)
                                }
                                Screen.SETTINGS -> SettingsScreen(m,settingsScroll,topClearance,chromeClearance,
                                    account={sheet="YouTube Music account"},
                                    customize={m.navigate(Screen.HOME);homeEditing=true},
                                    playback={sheet="Playback settings"},resetHome={confirmHomeReset=true},
                                    background={sheet="Background"},openInsights={sheet="Insights"},playerAppearance={sheet="Player layout"},miniAppearance={sheet="Mini-player style"},lyricsAppearance={sheet="Lyrics appearance"},replayTour={tour.replay();m.navigate(Screen.HOME)},checkUpdates={sheet="Software update"},changelog={sheet="Changelog"},playerSettings={sheet="Player settings"},downloads={sheet="Downloads"})
                            }
                        }
                    }
                }
            }
        }
        }
        dragOverlay?.let { lifted ->
            val rect=lifted.bounds
            // Root-space position matches the drag gesture and the glass shader.
            LiftedHomeShelf(lifted,m,lensEffect!=null,Modifier
                .offset { IntOffset(rect.left.roundToInt(),rect.top.roundToInt()) }
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .width(with(density){rect.width.toDp()})
                .height(with(density){rect.height.toDp()}))
        }
        // Independent overlay chrome: the feed never shrinks as the header or navigation hides.
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).then(if(modalLens) Modifier.clearAndSetSemantics {} else Modifier)) {
            AnimatedVisibility(headerVisibility, Modifier.align(Alignment.TopStart),
                enter=slideInVertically(tween(300,easing=FastOutSlowInEasing)) { -it } + fadeIn(tween(180)),
                exit=slideOutVertically(tween(240,easing=FastOutSlowInEasing)) { -it } + fadeOut(tween(170))) {
                Header(Modifier.padding(horizontal=8.dp,vertical=6.dp),
                    glass=glassHeader, backdropBlurred=headerLens && lensEffect != null && headerBounds != null) { headerBounds = it }
            }
            AnimatedVisibility(editVisibility,Modifier.align(Alignment.TopEnd).padding(horizontal=12.dp,vertical=10.dp),
                enter=slideInVertically(tween(300,easing=FastOutSlowInEasing)){-it}+fadeIn(tween(200)),
                exit=slideOutVertically(tween(240,easing=FastOutSlowInEasing)){-it}+fadeOut(tween(170))) {
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                    HomeEditControl(RecordIcons.AddWidget,"Add widgets",homePicker,
                        backdropBlurred=editLens && lensEffect!=null && addWidgetBounds!=null,
                        onBounds={ addWidgetBounds=it }) { homePicker=!homePicker }
                    HomeEditControl(RecordIcons.Done,"Finish customizing",true,
                        backdropBlurred=editLens && lensEffect!=null && doneBounds!=null,
                        onBounds={ doneBounds=it }) { homePicker=false;homeEditing=false }
                }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                val miniBottom by animateDpAsState(if(showNav) 0.dp else 14.dp,
                    tween(300,easing=FastOutSlowInEasing),label="mini player clearance")
                AnimatedVisibility(miniVisibility,
                    enter=slideInVertically(tween(320,easing=FastOutSlowInEasing)){it}+expandVertically(tween(300),expandFrom=Alignment.Top,clip=false)+fadeIn(tween(220)),
                    exit=slideOutVertically(tween(300,easing=FastOutSlowInEasing)){it}+shrinkVertically(tween(300),shrinkTowards=Alignment.Top,clip=false)+fadeOut(tween(200))) {
                    Box(Modifier.fillMaxWidth().padding(bottom=miniBottom)) {
                        val visibility=this@AnimatedVisibility
                        val handoff=with(playerShared) {
                            Modifier.sharedBounds(rememberSharedContentState("now-playing-artwork"),
                                animatedVisibilityScope=visibility,
                                boundsTransform={_,_->tween(460,easing=FastOutSlowInEasing)},
                                resizeMode=SharedTransitionScope.ResizeMode.ScaleToBounds(),
                                enter=fadeIn(tween(260)),exit=fadeOut(tween(260)))
                        }
                        val metadata=with(playerShared) {
                            Modifier.sharedBounds(rememberSharedContentState("now-playing-metadata"),
                                animatedVisibilityScope=visibility,
                                boundsTransform={_,_->tween(460,easing=FastOutSlowInEasing)},
                                resizeMode=SharedTransitionScope.ResizeMode.ScaleToBounds(),
                                enter=fadeIn(tween(220)),exit=fadeOut(tween(220)))
                        }
                        miniRecord?.let{ MiniPlayer(m,it,backdropBlurred=lensEffect != null && miniBounds != null,
                            artHandoff=handoff,metadataHandoff=metadata) { miniBounds = it } }
                    }
                }
                AnimatedVisibility(navVisibility,
                    enter=slideInVertically(tween(320,easing=FastOutSlowInEasing)) { it } +
                        expandVertically(tween(320,easing=FastOutSlowInEasing),expandFrom=Alignment.Top,clip=false) + fadeIn(tween(230)),
                    exit=slideOutVertically(tween(300,easing=FastOutSlowInEasing)) { it } +
                        shrinkVertically(tween(300,easing=FastOutSlowInEasing),shrinkTowards=Alignment.Top,clip=false) + fadeOut(tween(220))) {
                    Box(Modifier.fillMaxWidth(), contentAlignment=Alignment.Center) {
                        NavBar(m,m.screen,Modifier.padding(top=12.dp,bottom=14.dp),backdropBlurred=lensEffect != null && navBounds != null) { navBounds = it }
                    }
                }
            }
        }
        AnimatedVisibility(message!=null,Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom=86.dp)) {
            Text(message.orEmpty(),Modifier.padding(horizontal=20.dp).frostedChrome(19,false).padding(16.dp),color=Ink,fontSize=13.sp)
        }
        AnimatedVisibility(modalVisibility,Modifier.fillMaxSize(),
            enter=fadeIn(tween(240)),exit=fadeOut(tween(180))) {
            val blurred=lensEffect!=null && modalBounds!=null
            val bounds:(Rect)->Unit={modalBounds=it}
            val bottomAnimation=Modifier.animateEnterExit(
                enter=slideInVertically(tween(330,easing=FastOutSlowInEasing)){it},
                exit=slideOutVertically(tween(250,easing=FastOutSlowInEasing)){it})
            VesperSheet(shownPopup ?: "sheet:Options",blurred,bounds,{dismissPopup()},bottomAnimation,
                dismissible=shownPopup!="login" || !m.youtubeAccountBusy) { popup ->
            when(popup) {
                "reset" -> GlassConfirmContent(
                    title="Reset Home layout?",
                    message="This restores default layouts and hidden shelves. Your saved music and account are unchanged.",
                    confirmText="Reset",dismissText="Cancel",
                    onDismiss={confirmHomeReset=false},
                    onConfirm={m.updateHomePreferences(HomePreferences());confirmHomeReset=false})
                "widgets" -> {
                    HomeWidgetPickerContent(m){homePicker=false}
                }
                "layout" -> (homeMenu ?: lastMenu)?.let { menu ->
                    homeSections(m).firstOrNull { it.homeKey()==menu.key }?.let { section ->
                        HomeLayoutPopupContent(m,section){homeMenu=null}
                    }
                }
                "login" -> YouTubeLoginScreen(m) {
                    if (!m.youtubeAccountConnected) m.cancelYoutubeLogin()
                    showAccountLogin=false
                }
                "quality-details" -> (m.qualityDetails ?: lastQuality)?.let{(track,profile)->
                    QualityDetailsContent(track,profile,m::closeQualityDetails,m.qualityDetailsLoading,m.qualityDetailsError,m::refreshQualityDetails)
                }
                "song-menu" -> (m.songMenu ?: lastSong)?.let { target ->
                    Box(Modifier.fillMaxWidth()) {
                        SongMenuContent(m,target,m::closeSongMenu,
                            onPlaylist={playlistSong=it;m.closeSongMenu();sheet="Add to playlist"},
                            onShareClip={clipSong=it;sharePosition=if(m.currentRecord?.tracks?.getOrNull(m.trackIndex)?.id==it.tracks.firstOrNull()?.id)m.position else 0L;storyTarget=null;m.closeSongMenu();sheet="Share"})
                    }
                }
                "sheet:Add to library" -> LibraryAddContent(
                    onCreate={playlistSong=null;sheet="New playlist"},
                    onImportPlaylist={sheet=null;playlistImport.launch(arrayOf("*/*"))},
                    onUpload={sheet=null;audio.launch(arrayOf("audio/*"))},
                    onDownload={m.clearDownloadError();sheet="Download audio"},importBusy=m.playlistTransferBusy)
                "sheet:Share" -> clipSong?.let { song ->
                    SongShareSheet(song,sharePosition,onDismiss={sheet=null},onClip={target->
                        storyTarget=target;sheet="Share music clip"
                    })
                }
                "sheet:Download audio" -> if(FeatureFlags.DOWNLOADS)DownloadAudioContent(m) {sheet=null}
                "sheet:Downloads" -> if(FeatureFlags.DOWNLOADS)DownloadsManagerContent(m,
                    onDownloadAudio={m.clearDownloadError();sheet="Download audio"},
                    onImport={sheet=null;offlineAudio.launch(arrayOf("audio/*"))},onClose={sheet=null})
                "sheet:Add to playlist" -> playlistSong?.let { target ->
                    Box(Modifier.fillMaxWidth()) {
                        AddToPlaylistContent(m,target,onNew={sheet="New playlist"},onDone={sheet=null})
                    }
                }
                "sheet:New playlist" -> Box(Modifier.fillMaxWidth()) {
                    PlaylistEditor(m,song=playlistSong,onDone={id->
                        sheet=null
                        if(playlistSong==null)m.nativePlaylistRecords.firstOrNull { it.id==id }?.let(m::open)
                        playlistSong=null
                    },onCancel={sheet=null;playlistSong=null})
                }
                "sheet:Playlist songs" -> m.selected?.takeIf { it.isNativePlaylist }?.let { r ->
                    Box(Modifier.fillMaxWidth()) {
                        QueueSongPicker(m,true,{sheet=null},playlistId=r.id)
                    }
                }
                "sheet:Playlist options" -> m.selected?.takeIf { it.isNativePlaylist }?.let { r ->
                    Box(Modifier.fillMaxWidth()) {
                        PlaylistOptions(r,{sheet="Edit playlist"},{sheet=null;chooseCover(r)},{sheet="Delete playlist"},
                            onExport={sheet="Export playlist"},
                            onSync=if(m.canRefreshPlaylist(r.id))({sheet=null;m.refreshLinkedPlaylist(r.id)}) else null,
                            syncBusy=m.playlistSyncBusy,onPin={m.toggleSpeedDial(r);sheet=null},pinned=m.isPinned(r))
                    }
                }
                "sheet:Export playlist" -> m.selected?.takeIf { it.isNativePlaylist }?.let { r ->
                    Box(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal=22.dp).padding(bottom=22.dp),
                            verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Headline("Export playlist",28)
                            Text("Vesper JSON stores song references, not audio files or account credentials. Import local audio on the receiving device first.",color=Muted,fontSize=13.sp)
                            GlassActionButton(onClick={sheet=null;exportPlaylist(r,false)},enabled=!m.playlistTransferBusy,
                                modifier=Modifier.fillMaxWidth()) { Text("Vesper JSON · all songs") }
                            GlassActionButton(onClick={sheet=null;exportPlaylist(r,true)},enabled=r.hasRemoteTracks && !m.playlistTransferBusy,
                                modifier=Modifier.fillMaxWidth()) { Text("M3U · online songs only") }
                        }
                    }
                }
                "sheet:Sync playlists" -> Box(Modifier.fillMaxWidth()) {
                    val scope=rememberCoroutineScope()
                    Column(Modifier.fillMaxWidth().heightIn(max=440.dp).padding(horizontal=22.dp).padding(bottom=22.dp)) {
                        Headline("YouTube Music playlists",26)
                        Text("Refresh your saved playlists. Sync a playlist to create or update a Vesper copy without changing YouTube Music.",color=Muted,fontSize=13.sp)
                        if(!m.youtubeAccountConnected)GlassActionButton(onClick={sheet="YouTube Music account"}){Text("Connect account")}
                        else {
                            GlassActionButton(enabled=!m.remoteLikedPlaylistsLoading,onClick={scope.launch { m.loadLikedPlaylists() }}) { Text("Refresh library") }
                            if(m.remoteLikedPlaylistsLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if(m.playlistSyncBusy)Text("Syncing playlist…",color=Muted,fontSize=12.sp)
                            if(m.remoteLikedPlaylistsFailed)Text("Couldn't refresh playlists. Try again.",color=Muted,fontSize=12.sp)
                            LazyColumn(Modifier.heightIn(max=280.dp)) {
                                items(m.remoteLikedPlaylists,key={it.id}) { r ->
                                    Row(Modifier.fillMaxWidth().padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Cover(r,Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                                        Text(r.title,Modifier.weight(1f).padding(horizontal=10.dp),color=Ink,maxLines=2)
                                        GlassActionButton(onClick={m.syncYoutubePlaylist(r)},enabled=!m.playlistSyncBusy){Text("Sync")}
                                    }
                                }
                            }
                        }
                    }
                }
                "sheet:Edit playlist" -> m.nativePlaylists.firstOrNull { it.id==m.selected?.id }?.let { p ->
                    Box(Modifier.fillMaxWidth()) {
                        PlaylistEditor(m,existing=p,onDone={sheet=null},onCancel={sheet=null})
                    }
                }
                "sheet:Delete playlist" -> m.selected?.takeIf { it.isNativePlaylist }?.let { r ->
                    GlassConfirmContent(title="Delete playlist?",message="Delete ${r.title}? Your songs and current queue will not be deleted.",
                        confirmText="Delete",dismissText="Cancel",
                        onDismiss={sheet=null},onConfirm={sheet=null;m.deletePlaylist(r.id)})
                }
                "sheet:Queue" -> Box(Modifier.fillMaxWidth()) {
                    EditableQueue(m)
                }
                "sheet:Insights" -> InsightsContent(m.youtubeAccountRevision.toLong(),insightPeriod,{insightPeriod=it},{sheet="Clear insights"})
                "sheet:Made for you" -> MixesContent(m,onMix={chosenMix=it;sheet="Personal mix"})
                "sheet:Personal mix" -> chosenMix?.let { mix ->
                    MixDetailContent(mix,onPlay={index->sheet=null;m.play(mix,index)},onSave={m.saveMix(mix)},
                        onBack={sheet="Made for you"})
                }
                "sheet:Clear insights" -> GlassConfirmContent(
                    title="Clear listening insights?",message="Remove the listening statistics for this account on this device? Your music and recent history are unchanged.",
                    confirmText="Clear",dismissText="Cancel",onDismiss={sheet="Insights"},onConfirm={
                        val scope=playbackScope(context)
                        insightScope.launch {
                            val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { InsightsStore.get(context).clear(scope) }
                            }
                            m.message=if(result.isSuccess)"Insights cleared" else "Couldn't clear insights."
                            sheet="Insights"
                        }
                    })
                "sheet:Clear listening history" -> GlassConfirmContent(
                    title="Clear listening history?",message="Remove your recent listening history from Vesper on this device? Listening insights and saved music will remain.",
                    confirmText="Clear",dismissText="Cancel",
                    onDismiss={sheet=null},onConfirm={m.clearListeningHistory();sheet=null})
                "sheet:Equalizer preset" -> SheetChoices("Equalizer preset",
                    EqPreset.entries.filter { it!=EqPreset.CUSTOM }.map { it.label },
                    m.soundSettings.preset.label, onChoose={label ->
                        EqPreset.entries.firstOrNull { it.label==label }?.let { preset ->
                            m.updateSoundSettings(m.soundSettings.copy(preset=preset,bands=preset.bands))
                        }
                        sheet="Playback settings"
                    })
                "sheet:Playlist sort" -> SheetChoices("Sort playlist",
                    PlaylistSort.entries.map { it.label },playlistSort.label,onChoose={label ->
                        PlaylistSort.entries.firstOrNull { it.label==label }?.let { playlistSort=it }
                        sheet=null
                    })
                "sheet:Software update" -> UpdateOptions(updates,onChangelog={sheet="Changelog"}){sheet=null}
                "sheet:Changelog" -> ChangelogContent {sheet=null}
                "sheet:What's new" -> {
                    LaunchedEffect(Unit) { releasePrefs.edit().putString("seen_version",BuildConfig.VERSION_NAME).apply() }
                    ChangelogContent(previousVersion=previousVersion,automatic=true){sheet=null}
                }
                "sheet:Player layout" -> PlayerLayoutOptions(m) {sheet=null}
                "sheet:Mini-player style" -> MiniPlayerStyleOptions(m) {sheet=null}
                "sheet:Lyrics appearance" -> LyricsAppearanceOptions(m) {sheet=null}
                "sheet:Background" -> Box(Modifier.fillMaxWidth()) {
                    BackgroundSettings(m.backgroundPreferences,prepared?.pigment,
                        onApply={m.updateBackgroundPreferences(it);sheet=null})
                }
                "sheet:Library layout" -> Box(Modifier.fillMaxWidth()) {
                    LayoutChoiceContent(libraryLayoutTarget.label,m.libraryViews.choice(libraryLayoutTarget),
                        onChoose={choice->m.updateLibraryLayout(libraryLayoutTarget,choice);sheet=null},
                        description=if(libraryLayoutTarget==LibraryLayoutTarget.ALL)
                            "Choose a layout for all sections except dated History" else "Choose a layout for this section")
                }
                else -> if(popup.startsWith("sheet:")) {
                    val name=popup.removePrefix("sheet:")
                    val r=if(m.screen==Screen.PLAYER)m.currentRecord?.let { q -> q.tracks.getOrNull(m.trackIndex)?.let { t -> q.forQueueTrack(t) } } ?:m.selected else m.selected
                    Box(Modifier.fillMaxWidth()) {
                        key(name) {
                Column(Modifier.fillMaxWidth().verticalScroll(if(name=="Playback settings")playbackOptionsScroll else rememberScrollState()).padding(horizontal=22.dp).padding(bottom=28.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Headline(name,28)
                    when(name) {
                        "YouTube Music account" -> {
                            Text(if (m.youtubeAccountBusy) "Checking account…" else if (m.youtubeAccountConnected)
                                m.youtubeAccountName ?: "Connected" else "Not connected", color=Ink, fontSize=17.sp)
                            m.youtubeAccountInfo?.let { info ->
                                listOfNotNull(info.email, info.channelHandle).takeIf { it.isNotEmpty() }?.let {
                                    Text(it.joinToString(" · "), color=Muted, fontSize=12.sp)
                                }
                            }
                            Text("Connect your account to personalize browsing and authenticate playback requests. Some tracks may still be unavailable.",
                                color=Muted, fontSize=13.sp)
                            m.youtubeAccountError?.let { Text(it, color=Accent, fontSize=13.sp) }
                            if (m.youtubeAccountSaved) {
                                GlassActionButton(onClick=m::disconnectYoutubeAccount, enabled=!m.youtubeAccountBusy){Text("Disconnect account")}
                            }
                            if (!m.youtubeAccountConnected) {
                                GlassActionButton(onClick={sheet=null;showAccountLogin=true}, enabled=!m.youtubeAccountBusy, modifier=Modifier.fillMaxWidth()){
                                    Text(if(m.youtubeAccountSaved) "Reconnect account" else "Sign in with Google")
                                }
                            }
                        }
                        "Share music clip" -> clipSong?.let { song ->
                            ShareClipContent(m,song,storyTarget)
                        }
                        "Player settings" -> PlayerOptionsMenu(m,m.currentRecord?.let { q -> q.tracks.getOrNull(m.trackIndex)?.let { q.forQueueTrack(it) } },onOpen={sheet=it},onCover={chooseCover(it);sheet=null})
                        "Related music" -> {
                            m.remoteRelatedRecords.forEach { item ->
                                RecordRow(item,item.artist,{sheet=null;m.open(item)})
                            }
                        }
                        "Playback settings" -> PlaybackOptions(m,onChoosePreset={sheet="Equalizer preset"})
                        "Saved records" -> {
                            val saved=m.records.filter { it.id in m.liked }
                            if(saved.isEmpty()) Text("No saved records yet.",color=Muted)
                            saved.forEach { record -> RecordRow(record,"Saved record",{ sheet=null;m.open(record) }) }
                        }
                        "About" -> {
                            Text("Vesper\nMusic, in your hands.\n\nYouTube Music browsing uses our own Kotlin client. Remote playback uses Media3 when a direct audio stream is available. Import local audio for native playback and cover-reactive atmosphere.",color=Muted,lineHeight=24.sp)
                            Text("Open-source software · GNU GPL v3. Distributed modifications must remain GPL-compliant with corresponding source available to recipients. Contributions upstream are welcome.",color=Muted,fontSize=13.sp,lineHeight=19.sp)
                            if (BuildConfig.DEBUG) {
                                Text("Development diagnostics: only sanitized error types and code locations are sent to your local server.",color=Muted,fontSize=12.sp)
                                GlassActionButton(onClick={
                                    ErrorReporter.report("app","test_report")
                                    m.message="Diagnostic test queued."
                                }) { Text("Send test report") }
                            }
                        }
                        else -> if(r != null) {
                            Text(r.title+" · "+r.artist,color=Muted)
                            if(r.isGeneratedMix)GlassActionButton(onClick={m.saveMix(r);sheet=null}){Text("Save as playlist")}
                            if(!r.isGeneratedMix && (name=="Album options" || r.remoteKind==`in`.nishantapps.vesper.data.catalog.YouTubeKind.ARTIST))
                                GlassActionButton(onClick={m.toggleSpeedDial(r);sheet=null}){Text(if(m.isPinned(r))"Remove from Speed Dial" else "Pin to Speed Dial")}
                            if(name=="Album options") r.remoteRadioEndpoint?.let { endpoint ->
                                GlassActionButton(onClick={sheet=null;m.playRemoteEndpoint(endpoint)}) { Text("Start radio") }
                            }
                            if(name=="Album options" && r.remoteKind==`in`.nishantapps.vesper.data.catalog.YouTubeKind.PLAYLIST)
                                GlassActionButton(enabled=!m.playlistSyncBusy,onClick={sheet=null;m.syncYoutubePlaylist(r)}) { Text("Sync to Vesper") }
                            if(!r.isGeneratedMix)GlassActionButton(onClick={m.toggleLike(r);sheet=null}){Text(if(r.id in m.liked)"Remove from your shelf" else "Save to your shelf")}
                        }
                    }
                }
                        }
                    }
                }
            }
        }
        }
        // Registered after child screen handlers: a modal always owns the Back action.
        BackHandler(modalLens) { dismissPopup(returnToParent=true) }
    }
    }
    }
    // The overlay is a sibling above the recorded/blurred app layer.
    if(tourTarget!=null)TourOverlay(tour,tourTarget)
    BackHandler(tour.group!=null){tour.skip()}
    }
}
