package com.simoria.ui.menu

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simoria.save.WorldStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 32-bit arcade attract-mode title: neon grid / starfield backdrop behind
 * AR / World Table / World / Load World entry points and the saved-world picker.
 *
 * Fully procedural (Canvas / paths), with animated layers reading their
 * clocks only inside draw lambdas so the composition never recomposes per frame.
 */
@Composable
fun MainMenuScreen(
    onStartAr: () -> Unit,
    onStartNonAr: () -> Unit,
    onStartWorld: () -> Unit,
    onLoadWorld: (WorldStore.SaveInfo) -> Unit,
    saves: List<WorldStore.SaveInfo>,
    loadedName: String?,
    onRefreshSaves: () -> Unit,
    modifier: Modifier = Modifier,
    audioMuted: Boolean = false,
    onToggleAudio: () -> Unit = {}
) {
    var showSaves by rememberSaveable { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        ArcadeBackdrop(Modifier.fillMaxSize())

        if (showSaves) {
            SavePickerPage(
                saves = saves,
                onBack = { showSaves = false },
                onRefresh = onRefreshSaves,
                onLoadSave = { info ->
                    showSaves = false
                    onLoadWorld(info)
                }
            )
        } else {
            MenuHome(
                saves = saves,
                loadedName = loadedName,
                onStartAr = onStartAr,
                onStartNonAr = onStartNonAr,
                onStartWorld = onStartWorld,
                onOpenSaves = {
                    onRefreshSaves()
                    showSaves = true
                },
                audioMuted = audioMuted,
                onToggleAudio = onToggleAudio
            )
        }
    }
}

@Composable
private fun MenuHome(
    saves: List<WorldStore.SaveInfo>,
    loadedName: String?,
    onStartAr: () -> Unit,
    onStartNonAr: () -> Unit,
    onStartWorld: () -> Unit,
    onOpenSaves: () -> Unit,
    audioMuted: Boolean,
    onToggleAudio: () -> Unit
) {
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 26.dp)
                .padding(top = 6.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // --- Title lockup: emblem + wordmark + subtitle ---
            Column(
                modifier = revealModifier(started, delayMillis = 40, slideDp = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TitleEmblem()
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "SIMORIA",
                    style = titleTextStyle,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                SubtitleRule()
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "TABLETOP ECOSYSTEM",
                    style = arcadeSubtitleStyle,
                    textAlign = TextAlign.Center
                )
            }

            if (loadedName != null) {
                Spacer(Modifier.height(14.dp))
                LoadedWorldChip(
                    name = loadedName,
                    modifier = revealModifier(started, delayMillis = 120, slideDp = 16.dp)
                )
            }

            Spacer(Modifier.height(30.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                MenuButtonCard(
                    title = "AR MODE",
                    subtitle = "Place on a real surface",
                    icon = MenuIcon.ArReticle,
                    style = MenuButtonStyle.Primary,
                    onClick = onStartAr,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(revealModifier(started, delayMillis = 160, slideDp = 26.dp))
                )
                MenuButtonCard(
                    title = "WORLD TABLE",
                    subtitle = "Free tabletop sandbox",
                    icon = MenuIcon.FloatingIsland,
                    style = MenuButtonStyle.Secondary,
                    onClick = onStartNonAr,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(revealModifier(started, delayMillis = 240, slideDp = 26.dp))
                )
                MenuButtonCard(
                    title = "WORLD",
                    subtitle = "Open sky · giant terrain",
                    icon = MenuIcon.OpenWorld,
                    style = MenuButtonStyle.Secondary,
                    onClick = onStartWorld,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(revealModifier(started, delayMillis = 280, slideDp = 26.dp))
                )
                MenuButtonCard(
                    title = "LOAD WORLD",
                    subtitle = if (saves.isEmpty()) {
                        "No saved worlds yet"
                    } else {
                        val n = saves.size
                        if (n == 1) "1 saved world · Continue a diorama"
                        else "$n saved worlds · Continue a diorama"
                    },
                    icon = MenuIcon.ArchiveLayers,
                    style = MenuButtonStyle.Tertiary,
                    muted = saves.isEmpty(),
                    badge = if (saves.isEmpty()) "EMPTY" else saves.size.toString(),
                    onClick = onOpenSaves,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(revealModifier(started, delayMillis = 340, slideDp = 26.dp))
                )
            }

            Spacer(Modifier.height(22.dp))
            Text(
                text = "CAMERA ONLY IN AR MODE  ·  1-4 PLAYERS",
                color = ArcadeCyan.copy(alpha = 0.75f),
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.6.sp,
                textAlign = TextAlign.Center,
                modifier = revealModifier(started, delayMillis = 420, slideDp = 10.dp)
            )
        }

        // --- Corner chrome: version + audio toggle ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = appVersionLabel(),
                color = Alabaster.copy(alpha = 0.55f),
                fontSize = 9.sp,
                letterSpacing = 1.2.sp
            )
            Spacer(Modifier.weight(1f))
            AudioToggle(
                muted = audioMuted,
                onToggle = onToggleAudio
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Branding helpers
// ---------------------------------------------------------------------------

private val titleTextStyle = TextStyle(
    color = Color(0xFFF4F7FF),
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Black,
    fontSize = 40.sp,
    letterSpacing = 8.sp,
    shadow = Shadow(
        color = Color(0xFFFF3CAC),
        offset = Offset(0f, 3f),
        blurRadius = 0f
    )
)

private val arcadeSubtitleStyle = TextStyle(
    color = ArcadeCyan,
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    fontSize = 11.sp,
    letterSpacing = 4.sp
)

@Composable
private fun TitleEmblem(modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val diamondStroke = remember(density) { Stroke(width = with(density) { 1.4.dp.toPx() }, join = StrokeJoin.Round) }
    val innerStroke = remember(density) { Stroke(width = with(density) { 1.0.dp.toPx() }, join = StrokeJoin.Round) }
    val outerDiamond = remember {
        Path().apply {
            moveTo(24f, 3f); lineTo(45f, 24f); lineTo(24f, 45f); lineTo(3f, 24f); close()
        }
    }
    val innerDiamond = remember {
        Path().apply {
            moveTo(24f, 13f); lineTo(35f, 24f); lineTo(24f, 35f); lineTo(13f, 24f); close()
        }
    }
    val leafyInner = remember {
        Path().apply {
            moveTo(18f, 27f); lineTo(24f, 17f); lineTo(30f, 27f); close()
        }
    }
    val goldSoft = remember { Gold.copy(alpha = 0.55f) }
    val goldBright = remember { Gold.copy(alpha = 0.95f) }
    val lineBrush = remember {
        Brush.horizontalGradient(
            0f to Gold.copy(alpha = 0f),
            0.5f to Gold.copy(alpha = 0.8f),
            1f to Gold.copy(alpha = 0f)
        )
    }

    Box(
        modifier = modifier
            .width(190.dp)
            .height(50.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val unit = size.height / 48f
            withTransformScale(unit, cx, cy) {
                drawPath(outerDiamond, color = goldBright, style = diamondStroke)
                drawPath(innerDiamond, color = goldSoft, style = innerStroke)
                drawPath(leafyInner, color = goldBright)
                drawCircle(color = Ivory, radius = 1.4f, center = Offset(24f, 7.5f), alpha = 0.9f)
            }
            // Delicate gold rules flanking the emblem
            val lineY = cy
            val gap = 27.dp.toPx()
            val lineLen = 46.dp.toPx()
            drawRect(
                brush = lineBrush,
                topLeft = Offset(cx - gap - lineLen, lineY - 0.7.dp.toPx()),
                size = Size(lineLen, 1.4.dp.toPx())
            )
            drawRect(
                brush = lineBrush,
                topLeft = Offset(cx + gap, lineY - 0.7.dp.toPx()),
                size = Size(lineLen, 1.4.dp.toPx())
            )
            drawCircle(color = goldSoft, radius = 1.6.dp.toPx(), center = Offset(cx - gap + 2.dp.toPx(), lineY))
            drawCircle(color = goldSoft, radius = 1.6.dp.toPx(), center = Offset(cx + gap - 2.dp.toPx(), lineY))
        }
    }
}

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.withTransformScale(
    scale: Float,
    centerX: Float,
    centerY: Float,
    block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit
) {
    withTransform({
        translate(centerX - 24f * scale, centerY - 24f * scale)
        scale(scale, scale, pivot = Offset.Zero)
    }) {
        block()
    }
}

@Composable
private fun SubtitleRule() {
    val brush = remember {
        Brush.horizontalGradient(
            0f to ArcadeCyan.copy(alpha = 0f),
            0.5f to ArcadeCyan.copy(alpha = 1f),
            1f to ArcadeMagenta.copy(alpha = 0f)
        )
    }
    Canvas(
        modifier = Modifier
            .width(160.dp)
            .height(6.dp)
    ) {
        val cy = size.height * 0.5f
        drawRect(
            brush = brush,
            topLeft = Offset(0f, cy - 1.5f),
            size = Size(size.width, 3f)
        )
        drawRect(color = ArcadeCyan, topLeft = Offset(0f, cy - 3f), size = Size(3f, 6f))
        drawRect(color = ArcadeMagenta, topLeft = Offset(size.width - 3f, cy - 3f), size = Size(3f, 6f))
    }
}

@Composable
private fun LoadedWorldChip(
    name: String,
    modifier: Modifier = Modifier
) {
    val shape = remember { RoundedCornerShape(0.dp) }
    val fill = remember { Color(0xCC120A28) }
    val rim = remember { ArcadeCyan }
    val dot = remember { ArcadeMagenta }
    Row(
        modifier = modifier
            .clip(shape)
            .background(fill)
            .border(2.dp, rim, shape)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(dot)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "LOADED · $name",
            color = ArcadeCyan,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            letterSpacing = 1.4.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

// ---------------------------------------------------------------------------
// Entrance animation helper
// ---------------------------------------------------------------------------

@Composable
private fun revealModifier(
    started: Boolean,
    delayMillis: Int,
    slideDp: Dp,
    durationMillis: Int = 560
): Modifier {
    val slidePx = with(LocalDensity.current) { slideDp.toPx() }
    val reveal = animateFloatAsState(
        targetValue = if (started) 1f else 0f,
        animationSpec = tween(
            durationMillis = durationMillis,
            delayMillis = delayMillis,
            easing = FastOutSlowInEasing
        ),
        label = "menuReveal"
    )
    return Modifier.graphicsLayer {
        alpha = reveal.value
        translationY = (1f - reveal.value) * slidePx
    }
}

// ---------------------------------------------------------------------------
// Corner chrome
// ---------------------------------------------------------------------------

@Composable
private fun appVersionLabel(): String {
    val context = LocalContext.current
    return remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "1.0.0"
    }
}

@Composable
private fun AudioToggle(
    muted: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(pressed) {
        if (pressed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val scale = animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f),
        label = "audioScale"
    )
    val density = LocalDensity.current
    val rimStroke = remember(density) { Stroke(width = with(density) { 1.dp.toPx() }) }
    val speaker = remember {
        Path().apply {
            moveTo(22f, 40f); lineTo(36f, 40f); lineTo(54f, 26f); lineTo(54f, 74f)
            lineTo(36f, 60f); lineTo(22f, 60f); close()
        }
    }
    val wave1 = remember {
        Path().apply { moveTo(62f, 36f); quadraticTo(72f, 50f, 62f, 64f) }
    }
    val wave2 = remember {
        Path().apply { moveTo(70f, 26f); quadraticTo(86f, 50f, 70f, 74f) }
    }
    val slash = remember { Path().apply { moveTo(24f, 24f); lineTo(78f, 78f) } }
    val tint = remember { Color(0xFFF5EEDC).copy(alpha = 0.9f) }
    val waveTint = remember { Color(0xFFF5EEDC).copy(alpha = 0.62f) }
    val slashColor = remember { Color(0xFFF2A28C) }
    val circleFill = remember { Color(0x2E1B2A2C) }
    val circleRim = remember { Color(0x66FFF4DA) }
    val stroke = remember { Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round) }

    Box(
        modifier = modifier
            .size(36.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(RoundedCornerShape(50))
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onToggle
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension * 0.5f
            drawCircle(color = circleFill, radius = r, center = Offset(r, r))
            drawCircle(color = circleRim, radius = r - rimStroke.width * 0.5f, center = Offset(r, r), style = rimStroke)

            val s = size.minDimension / 100f
            withTransform({
                translate((size.width - 100f * s) * 0.5f, (size.height - 100f * s) * 0.5f)
                scale(s, s, pivot = Offset.Zero)
            }) {
                drawPath(speaker, color = tint)
                if (muted) {
                    drawPath(slash, color = slashColor, style = stroke)
                } else {
                    drawPath(wave1, color = tint, style = stroke)
                    drawPath(wave2, color = waveTint, style = stroke)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Saved-world picker page (same sunlit backdrop, frosted cards)
// ---------------------------------------------------------------------------

@Composable
private fun SavePickerPage(
    saves: List<WorldStore.SaveInfo>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadSave: (WorldStore.SaveInfo) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallPillButton(label = "BACK", onClick = onBack, accent = Sage)
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "LOAD WORLD",
                    color = Ivory,
                    fontFamily = FontFamily.Serif,
                    fontSize = 16.sp,
                    letterSpacing = 3.4.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (saves.isEmpty()) "NO DIORAMAS" else "${saves.size} SAVED",
                    color = Alabaster.copy(alpha = 0.55f),
                    fontSize = 8.5.sp,
                    letterSpacing = 2.sp
                )
            }
            Spacer(Modifier.weight(1f))
            SmallPillButton(label = "REFRESH", onClick = onRefresh, accent = Gold)
        }
        Spacer(Modifier.height(16.dp))

        if (saves.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    EmptyArchiveGlyph()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "NO SAVED WORLDS YET",
                        color = Ivory.copy(alpha = 0.86f),
                        fontSize = 12.sp,
                        letterSpacing = 2.4.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Enter a world and tap SAVE in the HUD to store it here.",
                        color = Alabaster.copy(alpha = 0.55f),
                        fontSize = 9.5.sp,
                        letterSpacing = 0.8.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(11.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(saves, key = { it.id }) { save ->
                    SaveSlotCard(save = save, onClick = { onLoadSave(save) })
                }
            }
        }
    }
}

@Composable
private fun SmallPillButton(
    label: String,
    onClick: () -> Unit,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(pressed) {
        if (pressed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    val scale = animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f),
        label = "pillScale"
    )
    val shape = remember { RoundedCornerShape(50) }
    val fill = remember { Color(0xB324343B) }
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(fill)
            .border(1.dp, accent.copy(alpha = 0.65f), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 9.5.sp,
            letterSpacing = 1.8.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun EmptyArchiveGlyph(modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val stroke = remember(density) { Stroke(width = with(density) { 1.2.dp.toPx() }, join = StrokeJoin.Round) }
    val top = remember { Path().apply { moveTo(50f, 6f); lineTo(82f, 23f); lineTo(50f, 40f); lineTo(18f, 23f); close() } }
    val mid = remember { Path().apply { moveTo(50f, 28f); lineTo(82f, 45f); lineTo(50f, 62f); lineTo(18f, 45f); close() } }
    val bottom = remember { Path().apply { moveTo(50f, 50f); lineTo(82f, 67f); lineTo(50f, 84f); lineTo(18f, 67f); close() } }
    Canvas(modifier.size(72.dp)) {
        val s = size.minDimension / 100f
        withTransform({
            translate((size.width - 100f * s) * 0.5f, (size.height - 100f * s) * 0.5f)
            scale(s, s, pivot = Offset.Zero)
        }) {
            drawPath(top, color = Gold.copy(alpha = 0.75f))
            drawPath(mid, color = Sage.copy(alpha = 0.4f), style = stroke)
            drawPath(bottom, color = Sage.copy(alpha = 0.28f), style = stroke)
        }
    }
}

@Composable
private fun SaveSlotCard(
    save: WorldStore.SaveInfo,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 650f),
        label = "slotScale"
    )
    val dateFmt = remember { SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()) }
    val whenLabel = remember(save.savedAt) { dateFmt.format(Date(save.savedAt)) }
    val kb = save.fileSizeBytes / 1024f
    val sizeLabel = if (kb >= 1024f) {
        String.format(Locale.US, "%.1f MB", kb / 1024f)
    } else {
        String.format(Locale.US, "%.0f KB", kb)
    }
    val shape = remember { RoundedCornerShape(22.dp) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(Color(0xCC22323A))
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    0f to Color(0xB3F2D48A),
                    0.5f to Color(0x446F9A92),
                    1f to Color(0x33FFFFFF)
                ),
                shape = shape
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = save.name,
                color = Ivory,
                fontSize = 13.sp,
                letterSpacing = 0.6.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "LOAD ›",
                color = Gold,
                fontSize = 9.sp,
                letterSpacing = 1.8.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = "$whenLabel   ·   $sizeLabel   ·   Tick ${save.ticks}",
            color = Alabaster.copy(alpha = 0.55f),
            fontSize = 8.5.sp,
            letterSpacing = 0.6.sp
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = "L${save.level}  ·  XP ${save.xp}  ·  V ${save.villagers}  " +
                "A ${save.animals}  T ${save.trees}  ·  Water ${save.waterBlocks}",
            color = Sage.copy(alpha = 0.88f),
            fontSize = 9.sp,
            letterSpacing = 0.8.sp
        )
    }
}
