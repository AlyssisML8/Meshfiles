package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.ui.GalleryUiState
import com.alyssis.meshfiles.ui.theme.StatusCached
import com.alyssis.meshfiles.ui.theme.StatusLoading
import com.alyssis.meshfiles.ui.theme.StatusPinned
import com.alyssis.meshfiles.ui.util.FormatUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun GalleryViewerScreen(
    state: GalleryUiState,
    node: MeshNode?,
    prefetchWindow: Int,
    slotStates: Map<String, CacheTier>,
    resolveUrl: (FileItem) -> String,
    resolveHeaders: (FileItem) -> Map<String, String>,
    resolveArchiveUrl: (suspend (FileItem) -> Result<String>)? = null,
    onPageChanged: (Int) -> Unit,
    onClose: () -> Unit,
    onPreloadFolder: () -> Unit,
    onTogglePin: (FileItem) -> Unit,
    onOpenExternally: (FileItem) -> Unit,
    rootPaths: Map<String, String> = emptyMap(),
    rootLabels: Map<String, String> = emptyMap(),
) {
    BackHandler { onClose() }
    val pagerState = rememberPagerState(
        initialPage = state.initialIndex.coerceIn(0, (state.items.size - 1).coerceAtLeast(0)),
        pageCount = { state.items.size.coerceAtLeast(1) },
    )
    var showHud by remember { mutableStateOf(true) }
    var videoControlsVisible by remember { mutableStateOf(true) }
    var hudResetKey by remember { mutableStateOf(0) }
    var zoomLocked by remember { mutableStateOf(false) }
    var infoItem by remember { mutableStateOf<FileItem?>(null) }

    val activeItem = state.items.getOrNull(pagerState.currentPage)
    val isVideoActive = activeItem?.category == MediaCategory.Videos
    val isLocal = node?.isLocal == true || activeItem?.isLocal == true
    val isHudVisible = if (isVideoActive) videoControlsVisible else showHud

    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(view) { view.context.findActivity() }
    DisposableEffect(activity, view) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val prevBehavior = controller?.systemBarsBehavior
        val prevLightStatus = controller?.isAppearanceLightStatusBars
        val prevLightNav = controller?.isAppearanceLightNavigationBars
        if (controller != null) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
        onDispose {
            if (controller != null) {
                controller.show(WindowInsetsCompat.Type.systemBars())
                prevBehavior?.let { controller.systemBarsBehavior = it }
                prevLightStatus?.let { controller.isAppearanceLightStatusBars = it }
                prevLightNav?.let { controller.isAppearanceLightNavigationBars = it }
            }
        }
    }
    LaunchedEffect(activity, view, isHudVisible) {
        val window = activity?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (isHudVisible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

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
        showHud = true
        videoControlsVisible = true
        hudResetKey++
    }

    // Images auto-hide HUD after 3s; videos manage their own auto-hide
    // so paused/seeking/errored videos keep controls visible.
    LaunchedEffect(showHud, hudResetKey, pagerState.currentPage, isVideoActive) {
        if (showHud && !isVideoActive) {
            delay(HUD_AUTO_HIDE_MS)
            showHud = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        if (state.items.isNotEmpty()) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomLocked,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = state.items[page]
                val isArchiveItem = state.archivePath != null && resolveArchiveUrl != null
                val urlState by produceState<Pair<String?, String?>>(
                    initialValue = if (isArchiveItem) null to null else resolveUrl(item) to null,
                    item.key,
                    state.archivePath,
                ) {
                    if (isArchiveItem) {
                        val res = resolveArchiveUrl!!.invoke(item)
                        value = res.fold(
                            onSuccess = { u ->
                                if (u.isNotBlank()) u to null
                                else null to context.getString(R.string.mf_extract_entry_error)
                            },
                            onFailure = { e ->
                                null to (e.message ?: context.getString(R.string.mf_extract_entry_error))
                            },
                        )
                    }
                }
                val url = urlState.first
                val resolveError = urlState.second
                val headers = remember(item.key) { resolveHeaders(item) }
                if (url == null) {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                        Surface(
                            color = Color.Black.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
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
                                        contentDescription = stringResource(R.string.mf_back),
                                        tint = Color.White,
                                    )
                                }
                                Text(
                                    text = item.name,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        if (resolveError != null) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.align(Alignment.Center).padding(24.dp),
                            ) {
                                Text(resolveError, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                                Button(onClick = { onOpenExternally(item) }) {
                                    Text(stringResource(R.string.mf_open_externally))
                                }
                            }
                        } else {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.align(Alignment.Center).size(44.dp),
                            )
                        }
                    }
                } else if (item.category == MediaCategory.Videos) {
                    VideoGalleryPage(
                        item = item,
                        pageIndex = page,
                        totalItems = state.items.size,
                        items = state.items,
                        isLocal = isLocal,
                        prefetchWindow = prefetchWindow,
                        slotStates = slotStates,
                        url = url,
                        headers = headers,
                        isActive = pagerState.currentPage == page,
                        onClose = onClose,
                        onPreloadFolder = onPreloadFolder,
                        onTogglePin = { onTogglePin(item) },
                        onOpenExternally = { onOpenExternally(item) },
                        onShowInfo = { infoItem = item },
                        onControlsVisibleChanged = { videoControlsVisible = it },
                    )
                } else {
                    ZoomableImagePage(
                        cacheKeyBase = "${item.key}:${item.modifiedEpochMs}",
                        isLocal = item.isLocal,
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

        // Image-only Top & Bottom HUD (videos render ONE unified overlay inside VideoGalleryPage).
        if (!isVideoActive) {
            AnimatedVisibility(
                visible = showHud && activeItem != null,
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
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back), tint = Color.White)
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
                        if (!isLocal) {
                            StatusPill(
                                label = "±$prefetchWindow",
                                containerColor = StatusLoading.copy(alpha = 0.35f),
                                contentColor = Color.White,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = showHud && activeItem != null,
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
                                LegendDot(stringResource(R.string.mf_loading), StatusLoading)
                                LegendDot(stringResource(R.string.mf_cached), StatusCached)
                                LegendDot(stringResource(R.string.mf_pinned), StatusPinned)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            if (!isLocal) {
                                GalleryAction(Icons.Rounded.CloudDownload, stringResource(R.string.mf_save_folder), onPreloadFolder)
                                GalleryAction(Icons.Rounded.PushPin, stringResource(R.string.mf_pin_offline)) {
                                    activeItem?.let(onTogglePin)
                                }
                            }
                            GalleryAction(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.mf_open_externally)) {
                                activeItem?.let(onOpenExternally)
                            }
                            GalleryAction(Icons.Rounded.Info, stringResource(R.string.mf_info)) {
                                infoItem = activeItem
                            }
                        }
                    }
                }
            }
        }
    }

    infoItem?.let {
        FileInfoDialog(
            item = it,
            onDismiss = { infoItem = null },
            rootPaths = rootPaths,
            rootLabels = rootLabels,
        )
    }
}

@Composable
private fun PrefetchWindowStrip(
    items: List<FileItem>,
    activeIndex: Int,
    radius: Int,
    slotStates: Map<String, CacheTier>,
) {
    val r = radius.coerceIn(1, 5)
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
                            stringResource(R.string.mf_now_badge),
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
private const val VIDEO_HUD_AUTO_HIDE_MS = 3_500L
private const val MIN_SCALE = 1f
private const val MAX_SCALE = 4f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val ZOOMED_THRESHOLD = 1.02f
private const val ZOOM_ANIM_MS = 260

private fun fittedSize(intrinsic: Size, vw: Float, vh: Float): Size {
    if (intrinsic == Size.Unspecified || intrinsic.width <= 0f || intrinsic.height <= 0f || vw <= 0f || vh <= 0f) {
        return Size(vw, vh)
    }
    val fit = minOf(vw / intrinsic.width, vh / intrinsic.height)
    return Size(intrinsic.width * fit, intrinsic.height * fit)
}

@Composable
private fun ZoomableImagePage(
    cacheKeyBase: String,
    isLocal: Boolean,
    url: String,
    headers: Map<String, String>,
    contentDescription: String,
    isActive: Boolean,
    onToggleHud: () -> Unit,
    onZoomedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var intrinsicSize by remember(url) { mutableStateOf(Size.Unspecified) }
    var zoomAnimJob by remember(url) { mutableStateOf<Job?>(null) }

    LaunchedEffect(scale, isActive) {
        if (isActive) onZoomedChange(scale > ZOOMED_THRESHOLD)
    }

    fun clampOffset(s: Float, off: Offset): Offset {
        val vw = viewportSize.width.toFloat()
        val vh = viewportSize.height.toFloat()
        if (vw <= 0f || vh <= 0f) return Offset.Zero
        val fitted = fittedSize(intrinsicSize, vw, vh)
        val maxX = maxOf(0f, (fitted.width * s - vw) / 2f)
        val maxY = maxOf(0f, (fitted.height * s - vh) / 2f)
        return Offset(off.x.coerceIn(-maxX, maxX), off.y.coerceIn(-maxY, maxY))
    }

    fun animateZoomTo(targetScale: Float, targetOffset: Offset) {
        zoomAnimJob?.cancel()
        val startScale = scale
        val startOffset = offset
        zoomAnimJob = scope.launch {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = tween(durationMillis = ZOOM_ANIM_MS, easing = FastOutSlowInEasing),
            ) { t, _ ->
                scale = startScale + (targetScale - startScale) * t
                offset = Offset(
                    startOffset.x + (targetOffset.x - startOffset.x) * t,
                    startOffset.y + (targetOffset.y - startOffset.y) * t,
                )
            }
            scale = targetScale
            offset = targetOffset
        }
    }

    val maxDecodePx = remember(context) {
        val am = context.getSystemService(ActivityManager::class.java)
        if (am?.isLowRamDevice == true) 2560 else 4096
    }
    val request = remember(url, headers, cacheKeyBase, isLocal, maxDecodePx) {
        ImageRequest.Builder(context)
            .data(url)
            .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
            .size(maxDecodePx, maxDecodePx)
            .scale(Scale.FIT)
            .precision(Precision.INEXACT)
            .allowRgb565(false)
            .placeholderMemoryCacheKey(cacheKeyBase)
            .memoryCacheKey("$cacheKeyBase:full")
            .diskCacheKey("$cacheKeyBase:full")
            .diskCachePolicy(if (isLocal) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .crossfade(120)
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
                        if (scale > ZOOMED_THRESHOLD) {
                            animateZoomTo(MIN_SCALE, Offset.Zero)
                        } else {
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val delta = tap - center
                            val targetOffset = clampOffset(
                                DOUBLE_TAP_SCALE,
                                Offset(
                                    delta.x * (1f - DOUBLE_TAP_SCALE),
                                    delta.y * (1f - DOUBLE_TAP_SCALE),
                                ),
                            )
                            animateZoomTo(DOUBLE_TAP_SCALE, targetOffset)
                        }
                    },
                )
            }
            // Pinch & touch-slop-aware pan arbitration:
            //  - 1 finger at 1x: never consume, pager owns the swipe.
            //  - 1 finger while zoomed: wait until movement > touchSlop before consuming,
            //    so double-tap ALWAYS works cleanly even when zoomed in slightly!
            //  - 2+ fingers: cancel zoom animation and pinch smoothly.
            .pointerInput(url) {
                val slop = viewConfiguration.touchSlop
                var prevCentroid: Offset? = null
                var prevDistance = 0f
                var panAccum = Offset.Zero
                var panActive = false
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        when {
                            pressed.size >= 2 -> {
                                zoomAnimJob?.cancel()
                                panActive = false
                                panAccum = Offset.Zero
                                val centroid = pressed.fold(Offset.Zero) { acc, c -> acc + c.position } /
                                    pressed.size.toFloat()
                                val distance = (pressed[0].position - pressed[1].position).getDistance()
                                val pc = prevCentroid
                                if (pc != null && prevDistance > 0f && distance > 0f) {
                                    val nextScale = (scale * (distance / prevDistance)).coerceIn(MIN_SCALE, MAX_SCALE)
                                    scale = nextScale
                                    offset = if (nextScale > ZOOMED_THRESHOLD) {
                                        clampOffset(nextScale, offset + (centroid - pc))
                                    } else {
                                        Offset.Zero
                                    }
                                }
                                prevCentroid = centroid
                                prevDistance = distance
                                pressed.forEach { it.consume() }
                            }
                            pressed.size == 1 && scale > ZOOMED_THRESHOLD -> {
                                val change = pressed.single()
                                val delta = change.position - change.previousPosition
                                if (delta != Offset.Zero) {
                                    panAccum += delta
                                    if (!panActive && panAccum.getDistance() > slop) {
                                        zoomAnimJob?.cancel()
                                        panActive = true
                                    }
                                    if (panActive) {
                                        offset = clampOffset(scale, offset + delta)
                                        if (!change.isConsumed) change.consume()
                                    }
                                }
                                prevCentroid = null
                                prevDistance = 0f
                            }
                            else -> {
                                prevCentroid = null
                                prevDistance = 0f
                                panAccum = Offset.Zero
                                panActive = false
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
            filterQuality = FilterQuality.High,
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

/**
 * Single unified video overlay: Media3's built-in PlayerControlView is disabled
 * (`useController = false`) so there are NEVER two overlapping control bars.
 */
@OptIn(UnstableApi::class)
@Composable
private fun VideoGalleryPage(
    item: FileItem,
    pageIndex: Int,
    totalItems: Int,
    items: List<FileItem>,
    isLocal: Boolean,
    prefetchWindow: Int,
    slotStates: Map<String, CacheTier>,
    url: String,
    headers: Map<String, String>,
    isActive: Boolean,
    onClose: () -> Unit,
    onPreloadFolder: () -> Unit,
    onTogglePin: () -> Unit,
    onOpenExternally: () -> Unit,
    onShowInfo: () -> Unit,
    onControlsVisibleChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var controlsVisible by remember(url) { mutableStateOf(true) }
    var interactionTick by remember(url) { mutableStateOf(0) }
    var isPlaying by remember(url) { mutableStateOf(false) }
    var isBuffering by remember(url) { mutableStateOf(true) }
    var errorMessage by remember(url) { mutableStateOf<String?>(null) }
    var durationMs by remember(url) { mutableLongStateOf(0L) }
    var positionMs by remember(url) { mutableLongStateOf(0L) }
    var isSeeking by remember(url) { mutableStateOf(false) }
    var seekPreviewMs by remember(url) { mutableFloatStateOf(0f) }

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

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) controlsVisible = true
            }

            override fun onPlaybackStateChanged(state: Int) {
                isBuffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) {
                    durationMs = player.duration.coerceAtLeast(0L)
                }
                if (state == Player.STATE_ENDED) {
                    controlsVisible = true
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                controlsVisible = true
                errorMessage = error.localizedMessage ?: context.getString(R.string.mf_video_play_error)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(isActive) {
        player.playWhenReady = isActive
        if (!isActive) player.pause()
    }

    LaunchedEffect(player, isActive, isSeeking) {
        while (isActive) {
            if (!isSeeking) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                val d = player.duration
                if (d > 0L) durationMs = d
            }
            delay(250L)
        }
    }

    LaunchedEffect(controlsVisible, isActive) {
        if (isActive) onControlsVisibleChanged(controlsVisible)
    }

    LaunchedEffect(controlsVisible, interactionTick, isPlaying, isSeeking, errorMessage) {
        if (controlsVisible && isPlaying && !isSeeking && errorMessage == null) {
            delay(VIDEO_HUD_AUTO_HIDE_MS)
            controlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    isClickable = false
                    isFocusable = false
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )

        // Transparent tap layer directly on top of PlayerView so taps ALWAYS toggle controls.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(url) {
                    detectTapGestures(
                        onTap = {
                            if (controlsVisible) {
                                controlsVisible = false
                            } else {
                                controlsVisible = true
                                interactionTick++
                            }
                        },
                    )
                },
        )

        if (isBuffering && errorMessage == null) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(44.dp))
        }

        errorMessage?.let { msg ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(24.dp),
            ) {
                Text(msg, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onOpenExternally) {
                    Text(stringResource(R.string.mf_open_externally))
                }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(color = Color.Black.copy(alpha = 0.65f), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("gallery_close_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back), tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${pageIndex + 1} / $totalItems",
                            color = Color.White.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (!isLocal) {
                        StatusPill(
                            label = "±$prefetchWindow",
                            containerColor = StatusLoading.copy(alpha = 0.35f),
                            contentColor = Color.White,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible && errorMessage == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L))
                        interactionTick++
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.mf_back_10s), tint = Color.White)
                }
                IconButton(
                    onClick = {
                        if (player.playbackState == Player.STATE_ENDED) {
                            player.seekTo(0L)
                            player.play()
                        } else if (player.isPlaying) {
                            player.pause()
                        } else {
                            player.play()
                        }
                        interactionTick++
                    },
                    modifier = Modifier
                        .size(64.dp)
                        .background(Color.Black.copy(alpha = 0.65f), CircleShape),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (isPlaying) R.string.mf_pause else R.string.mf_play),
                        tint = Color.White,
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(
                    onClick = {
                        val cap = if (durationMs > 0L) durationMs else Long.MAX_VALUE
                        player.seekTo((player.currentPosition + 10_000L).coerceAtMost(cap))
                        interactionTick++
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                ) {
                    Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.mf_forward_10s), tint = Color.White)
                }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(color = Color.Black.copy(alpha = 0.72f), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (errorMessage == null) {
                        val shownPos = if (isSeeking) seekPreviewMs.toLong() else positionMs
                        val maxRange = durationMs.coerceAtLeast(1L).toFloat()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = FormatUtils.formatDuration(shownPos),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Slider(
                                value = shownPos.toFloat().coerceIn(0f, maxRange),
                                onValueChange = {
                                    isSeeking = true
                                    seekPreviewMs = it
                                    interactionTick++
                                },
                                onValueChangeFinished = {
                                    player.seekTo(seekPreviewMs.toLong())
                                    positionMs = seekPreviewMs.toLong()
                                    isSeeking = false
                                    interactionTick++
                                },
                                valueRange = 0f..maxRange,
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = FormatUtils.formatDuration(durationMs),
                                color = Color.White.copy(alpha = 0.85f),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }

                    if (!isLocal) {
                        PrefetchWindowStrip(
                            items = items,
                            activeIndex = pageIndex,
                            radius = prefetchWindow,
                            slotStates = slotStates,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        if (!isLocal) {
                            GalleryAction(Icons.Rounded.CloudDownload, stringResource(R.string.mf_save_folder), onPreloadFolder)
                            GalleryAction(Icons.Rounded.PushPin, stringResource(R.string.mf_pin_offline), onTogglePin)
                        }
                        GalleryAction(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.mf_open_externally), onOpenExternally)
                        GalleryAction(Icons.Rounded.Info, stringResource(R.string.mf_info), onShowInfo)
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
