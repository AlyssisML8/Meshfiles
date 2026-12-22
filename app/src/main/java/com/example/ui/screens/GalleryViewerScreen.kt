package com.example.ui.screens

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import com.example.data.contracts.CacheTier
import com.example.data.contracts.FileItem
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.ui.GalleryUiState
import com.example.ui.theme.StatusCached
import com.example.ui.theme.StatusLoading
import com.example.ui.theme.StatusPinned

@Composable
fun GalleryViewerScreen(
    state: GalleryUiState,
    node: MeshNode?,
    prefetchWindow: Int,
    slotStates: Map<String, CacheTier>,
    resolveUrl: (FileItem) -> String,
    resolveHeaders: (FileItem) -> Map<String, String>,
    onPageChanged: (Int) -> Unit,
    onClose: () -> Unit,
    onPreloadFolder: () -> Unit,
    onTogglePin: (FileItem) -> Unit,
    onOpenExternally: (FileItem) -> Unit,
) {
    BackHandler { onClose() }
    val pagerState = rememberPagerState(
        initialPage = state.initialIndex.coerceIn(0, (state.items.size - 1).coerceAtLeast(0)),
        pageCount = { state.items.size.coerceAtLeast(1) },
    )
    var showHud by remember { mutableStateOf(true) }
    var hudResetKey by remember { mutableStateOf(0) }
    var playerControllerVisible by remember { mutableStateOf(false) }
    var zoomLocked by remember { mutableStateOf(false) }
    var infoItem by remember { mutableStateOf<FileItem?>(null) }

    // Showing the HUD (re)starts its auto-hide timer; a page change does too.
    val onToggleHud: () -> Unit = {
        if (showHud) {
            showHud = false
        } else {
            showHud = true
            hudResetKey++
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        onPageChanged(pagerState.currentPage)
        zoomLocked = false
    }

    // The gallery HUD never stays up forever: it hides after a few seconds of
    // inactivity (images and videos) and returns on tap.
    LaunchedEffect(showHud, hudResetKey, pagerState.currentPage) {
        if (showHud) {
            delay(HUD_AUTO_HIDE_MS)
            showHud = false
        }
    }

    val activeItem = state.items.getOrNull(pagerState.currentPage)
    val isLocal = node?.isLocal == true || activeItem?.isLocal == true
    // While a video's own controller (play/pause + seek bar) is on screen the
    // gallery HUD must not cover it; it returns when the controller hides.
    val effectiveHud = showHud &&
        !(activeItem?.category == MediaCategory.Videos && playerControllerVisible)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (state.items.isNotEmpty()) {
            HorizontalPager(
                state = pagerState,
                // While the active image is zoomed, horizontal drags pan it
                // instead of changing page; swiping returns at exactly 1x.
                userScrollEnabled = !zoomLocked,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = state.items[page]
                val url = remember(item.key) { resolveUrl(item) }
                val headers = remember(item.key) { resolveHeaders(item) }
                if (item.category == MediaCategory.Videos) {
                    VideoGalleryPage(
                        url = url,
                        headers = headers,
                        isActive = pagerState.currentPage == page,
                        onToggleHud = onToggleHud,
                        onPlayerControllerVisibility = { visible ->
                            playerControllerVisible = visible
                            if (!visible) {
                                showHud = true
                                hudResetKey++
                            }
                        },
                    )
                } else {
                    ZoomableImagePage(
                        url = url,
                        headers = headers,
                        contentDescription = item.name,
                        isActive = pagerState.currentPage == page,
                        onToggleHud = onToggleHud,
                        onZoomedChange = { zoomLocked = it },
                    )
                }
            }
        }

        // Top HUD
        AnimatedVisibility(
            visible = effectiveHud && activeItem != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("gallery_close_button")) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeItem?.name.orEmpty(),
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${pagerState.currentPage + 1} / ${state.items.size}",
                            color = Color.White.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    StatusPill(
                        label = node?.prefix ?: "local",
                        containerColor = Color.White.copy(alpha = 0.18f),
                        contentColor = Color.White,
                    )
                    StatusPill(
                        label = if (isLocal) "Local" else "±$prefetchWindow",
                        containerColor = if (isLocal) Color.White.copy(alpha = 0.22f)
                        else StatusLoading.copy(alpha = 0.35f),
                        contentColor = Color.White,
                    )
                }
            }
        }

        // Bottom HUD + centered NOW Prefetch Window strip (remote only)
        AnimatedVisibility(
            visible = effectiveHud && activeItem != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!isLocal) {
                        PrefetchWindowStrip(
                            items = state.items,
                            activeIndex = pagerState.currentPage,
                            radius = prefetchWindow,
                            slotStates = slotStates,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LegendDot("Loading", StatusLoading)
                            LegendDot("Cached", StatusCached)
                            LegendDot("Pinned", StatusPinned)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        if (!isLocal) {
                            GalleryAction(Icons.Rounded.CloudDownload, "Preload folder", onPreloadFolder)
                            GalleryAction(Icons.Rounded.PushPin, "Pin offline") {
                                activeItem?.let(onTogglePin)
                            }
                        }
                        GalleryAction(Icons.AutoMirrored.Rounded.OpenInNew, "Open externally") {
                            activeItem?.let(onOpenExternally)
                        }
                        GalleryAction(Icons.Rounded.Info, "Info") {
                            infoItem = activeItem
                        }
                    }
                }
            }
        }
    }

    infoItem?.let { FileInfoDialog(it, onDismiss = { infoItem = null }) }
}

@Composable
private fun PrefetchWindowStrip(
    items: List<FileItem>,
    activeIndex: Int,
    radius: Int,
    slotStates: Map<String, CacheTier>,
) {
    val r = radius.coerceIn(1, 5)
    // Fixed symmetric range (-r..+r) keeps NOW strictly centered at all indices.
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag("prefetch_window_strip"),
    ) {
        for (offset in -r..r) {
            val targetIdx = activeIndex + offset
            val exists = targetIdx in items.indices
            val isNow = offset == 0
            val item = if (exists) items[targetIdx] else null
            val tier = item?.let { slotStates[it.key] ?: it.cacheTier } ?: CacheTier.NONE
            val dotColor = when {
                !exists -> Color.White.copy(alpha = 0.14f)
                tier == CacheTier.PINNED -> StatusPinned
                tier == CacheTier.TEMP_CACHED -> StatusCached
                tier == CacheTier.LOADING -> StatusLoading
                else -> Color.White.copy(alpha = 0.35f)
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isNow) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.08f),
                modifier = Modifier
                    .width(if (isNow) 52.dp else 32.dp)
                    .height(28.dp)
                    .alpha(if (exists) 1f else 0.35f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isNow) {
                        Text(
                            "NOW",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                        )
                    } else if (exists) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun GalleryAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label, tint = Color.White)
        }
        Text(label, color = Color.White.copy(alpha = 0.88f), style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

private const val HUD_AUTO_HIDE_MS = 3_000L
private const val MIN_SCALE = 1f
private const val MAX_SCALE = 4f
private const val DOUBLE_TAP_SCALE = 2.5f

/**
 * Fit-displayed (unzoomed) size of the image inside a `vw`x`vh` viewport.
 * Falls back to the viewport itself before the painter reports an intrinsic
 * size, which only ever loosens the pan clamp below.
 */
private fun fittedSize(intrinsic: Size, vw: Float, vh: Float): Size {
    if (intrinsic == Size.Unspecified || intrinsic.width <= 0f || intrinsic.height <= 0f || vw <= 0f || vh <= 0f) {
        return Size(vw, vh)
    }
    val fit = minOf(vw / intrinsic.width, vh / intrinsic.height)
    return Size(intrinsic.width * fit, intrinsic.height * fit)
}

@Composable
private fun ZoomableImagePage(
    url: String,
    headers: Map<String, String>,
    contentDescription: String,
    isActive: Boolean,
    onToggleHud: () -> Unit,
    onZoomedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    // Keyed on the image so pager slot reuse can never carry zoom across items.
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var intrinsicSize by remember(url) { mutableStateOf(Size.Unspecified) }

    LaunchedEffect(scale, isActive) {
        if (isActive) onZoomedChange(scale > 1f)
    }

    // Keep the scaled image reachable: per axis its centre may move at most
    // half the overflow, so an edge always stays on screen (never lost).
    fun clampOffset(s: Float, off: Offset): Offset {
        val vw = viewportSize.width.toFloat()
        val vh = viewportSize.height.toFloat()
        if (vw <= 0f || vh <= 0f) return Offset.Zero
        val fitted = fittedSize(intrinsicSize, vw, vh)
        val maxX = maxOf(0f, (fitted.width * s - vw) / 2f)
        val maxY = maxOf(0f, (fitted.height * s - vh) / 2f)
        return Offset(off.x.coerceIn(-maxX, maxX), off.y.coerceIn(-maxY, maxY))
    }

    val request = remember(url, headers) {
        ImageRequest.Builder(context)
            .data(url)
            .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
            .crossfade(true)
            .build()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .pointerInput(url) {
                detectTapGestures(
                    onTap = { onToggleHud() },
                    onDoubleTap = { tap ->
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            // Zoom toward the tapped point: keep that layer
                            // point under the finger after scaling.
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val delta = tap - center
                            scale = DOUBLE_TAP_SCALE
                            offset = clampOffset(
                                DOUBLE_TAP_SCALE,
                                Offset(delta.x * (1f - DOUBLE_TAP_SCALE), delta.y * (1f - DOUBLE_TAP_SCALE)),
                            )
                        }
                    },
                )
            }
            // Custom pinch/pan arbitration (instead of `transformable`, which
            // would swallow single-finger drags at 1x and block page swipes):
            //  - 1 finger at 1x: never consume, the pager owns the swipe.
            //  - 1 finger while zoomed: pan (consumed, pager is also locked).
            //  - 2+ fingers: pinch zoom from any scale, including 1x.
            .pointerInput(url) {
                var prevCentroid: Offset? = null
                var prevDistance = 0f
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        when {
                            pressed.size >= 2 -> {
                                val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
                                    pressed.size.toFloat()
                                val distance = (pressed[0].position - pressed[1].position).getDistance()
                                val pc = prevCentroid
                                if (pc != null && prevDistance > 0f && distance > 0f) {
                                    val nextScale = (scale * (distance / prevDistance)).coerceIn(MIN_SCALE, MAX_SCALE)
                                    scale = nextScale
                                    offset = if (nextScale > 1f) {
                                        clampOffset(nextScale, offset + (centroid - pc))
                                    } else {
                                        Offset.Zero
                                    }
                                }
                                prevCentroid = centroid
                                prevDistance = distance
                                pressed.forEach { it.consume() }
                            }
                            pressed.size == 1 && scale > 1f -> {
                                val change = pressed.single()
                                val pan = change.position - change.previousPosition
                                if (pan != Offset.Zero) {
                                    offset = clampOffset(scale, offset + pan)
                                }
                                if (!change.isConsumed) change.consume()
                                prevCentroid = null
                                prevDistance = 0f
                            }
                            else -> {
                                // 1 finger at 1x (pager swipe) or all released:
                                // observe only, consume nothing.
                                prevCentroid = null
                                prevDistance = 0f
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            onState = { state ->
                if (state is AsyncImagePainter.State.Success) {
                    intrinsicSize = state.painter.intrinsicSize
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y,
                ),
        )
    }
}

/** Finds the PlayerView controller subtree (media3's PlayerControlView). */
private fun findPlayerController(root: View): View? {
    if (root.javaClass.simpleName.contains("PlayerControlView")) return root
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) {
            findPlayerController(root.getChildAt(i))?.let { return it }
        }
    }
    return null
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoGalleryPage(
    url: String,
    headers: Map<String, String>,
    isActive: Boolean,
    onToggleHud: () -> Unit,
    onPlayerControllerVisibility: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val player = remember(url) {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)
        val dsFactory = DefaultDataSource.Factory(context, httpFactory)
        val mediaSource = ProgressiveMediaSource.Factory(dsFactory)
            .createMediaSource(MediaItem.fromUri(Uri.parse(url)))
        ExoPlayer.Builder(context).build().apply {
            setMediaSource(mediaSource)
            prepare()
        }
    }

    LaunchedEffect(isActive) {
        player.playWhenReady = isActive
    }

    // Coordinate with PlayerView's own controller instead of fighting it:
    // poll the controller subtree's visibility (pure Android View APIs, no
    // media3-version-specific callback) and report only while this page is
    // the active one. The gallery HUD hides itself while the controller —
    // and its seek bar — is shown, and returns when the controller goes away.
    val playerViewHolder = remember(url) { mutableStateOf<PlayerView?>(null) }
    val isActiveState = rememberUpdatedState(isActive)
    val visibilityCallback = rememberUpdatedState(onPlayerControllerVisibility)
    val controllerPoll = remember(url) {
        object : Runnable {
            private var lastVisible: Boolean? = null

            override fun run() {
                val view = playerViewHolder.value ?: return
                if (isActiveState.value) {
                    val visible = findPlayerController(view)?.visibility == View.VISIBLE
                    if (lastVisible != visible) {
                        lastVisible = visible
                        visibilityCallback.value(visible)
                    }
                }
                view.postDelayed(this, 200)
            }
        }
    }

    DisposableEffect(player) {
        onDispose {
            playerViewHolder.value?.removeCallbacks(controllerPoll)
            player.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onToggleHud() })
            },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    playerViewHolder.value = this
                    postDelayed(controllerPoll, 200)
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
