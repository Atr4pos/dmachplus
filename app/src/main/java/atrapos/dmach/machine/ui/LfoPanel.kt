package atrapos.dmach.machine.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atrapos.dmach.data.LfoDestinations
import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.Performance
import atrapos.dmach.data.SharedLfo
import atrapos.dmach.theme.AppTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun LfoPanel(
    performance: Performance,
    channel: Int,
    steps: Int,
    tempo: Int,
    menuHeight: Dp,
    onChange: (Int, (SharedLfo) -> SharedLfo) -> Unit,
    modifier: Modifier = Modifier
) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    var editingDestination by remember(channel, index) { mutableStateOf<Int?>(null) }
    var showRoutes by remember(channel, index) { mutableStateOf(false) }
    val lfo = performance.lfos[index]
    val routes = lfo.routes
    val membership = remember(routes) { RouteMembership(routes) }
    val layout = remember(membership, channel) { DestinationLayout(routes, channel) }
    val division = (lfo.rate * SharedLfo.divisions.lastIndex).roundToInt()
    val freeHz = lfo.freeHz(index)
    val cycleBeats = if (division == 0) steps.toFloat() else SharedLfo.beats[division]
    val syncHz = tempo / (60f * cycleBeats)
    val frozen = lfo.sync && lfo.wave != 3 && syncHz > 0f && syncHz % 200f == 0f
    val sineZeroOnPlay = lfo.sync && lfo.wave == 4 && syncHz % 200f == 100f
    val categories = remember(channel) { targetsByCategory(channel) }
    val labels = remember(categories, channel) {
        buildMap {
            val prefixes = listOf(ChannelName.entries[channel].toString(), "Dly", "Rev", "Sat", "Modal")
            categories.forEachIndexed { category, targets ->
                targets.forEach { (parameter, label) -> put(parameter, "${prefixes[category]} $label") }
            }
        }
    }
    fun destinationLabel(route: ModulationRoute) =
        labels[route.parameter] ?: "${ChannelName.entries[channel]} Parameter ${route.parameter}"
    val spacing = AppTheme.dimens.paddingSmall
    val switchColumnWidth = 52.dp
    val switchLabelWidth = 28.dp
    Column(
        modifier.fillMaxSize().background(
            MaterialTheme.colorScheme.surfaceContainer,
            MaterialTheme.shapes.small
        ).padding(spacing),
        verticalArrangement = Arrangement.spacedBy(spacing)
    ) {
        Row(
            Modifier.fillMaxWidth().height(menuHeight),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(spacing)
            ) {
                repeat(SharedLfo.COUNT) { i ->
                    TextButton(
                        "LFO ${i + 1}",
                        index == i,
                        { index = i },
                        Modifier.width(76.dp).height(menuHeight),
                        textStyle = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center
                    )
                }
            }
            if (layout.extra.isNotEmpty()) {
                TextButton(
                    "+${layout.extra.size} more",
                    false,
                    { showRoutes = true },
                    Modifier.width(80.dp).height(menuHeight),
                    textStyle = MaterialTheme.typography.labelMedium
                )
            }
            Box(Modifier.width(switchColumnWidth), contentAlignment = Alignment.Center) {
                LfoSyncButton(
                    sync = lfo.sync,
                    enabled = lfo.enabled,
                    tempo = tempo,
                    diameter = minOf(menuHeight, 48.dp)
                ) {
                    onChange(index) { current -> current.copy(sync = it) }
                }
            }
        }
        val waveIndex = SharedLfo.waveIds.indexOf(lfo.wave)
        val lastWaveIndex = SharedLfo.waves.lastIndex
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                EffectSlider(
                    "Wave",
                    waveIndex.toFloat() / lastWaveIndex,
                    SharedLfo.waves[waveIndex],
                    { value ->
                        val wave = SharedLfo.waveIds[(value * lastWaveIndex).roundToInt()]
                        onChange(index) { it.copy(wave = wave) }
                    },
                    steps = lastWaveIndex - 1,
                    activeTickColor = MaterialTheme.colorScheme.onSecondary,
                    inactiveTickColor = MaterialTheme.colorScheme.onSurface,
                    accessibilityLabel = "LFO ${index + 1} Wave"
                )
            }
            Text(
                if (lfo.enabled) "On" else "Off",
                Modifier.width(switchLabelWidth),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.End,
                maxLines = 1
            )
            Box(Modifier.width(switchColumnWidth), contentAlignment = Alignment.Center) {
                Switch(
                    checked = lfo.enabled,
                    onCheckedChange = { enabled -> onChange(index) { it.copy(enabled = enabled) } },
                    modifier = Modifier.semantics { contentDescription = "LFO ${index + 1} on/off" }
                )
            }
        }
        val availableDivisions = remember(steps) { SharedLfo.divisionIndices(steps) }
        // Retain a legacy fixed period longer than four short patterns until the user changes it.
        var dragDivisions by remember(index, steps, lfo.sync) { mutableStateOf<List<Int>?>(null) }
        val divisionIndices = dragDivisions ?: if (division in availableDivisions) {
            availableDivisions
        } else {
            listOf(division) + availableDivisions
        }
        // The modulation clock publishes 200 values per second. Random draws
        // continue at whole cycles, even where a periodic waveform stands still.
        val rateLabel = when {
            frozen -> "Rate · frozen"
            sineZeroOnPlay -> "Rate · zero from Play"
            lfo.sync && lfo.wave == 3 && syncHz > 200f -> "Rate · skips"
            lfo.sync && lfo.wave != 3 && syncHz >= 100f -> "Rate · aliasing"
            else -> "Rate"
        }
        val rateText = if (lfo.sync) {
            SharedLfo.divisions[division]
        } else {
            "${(freeHz * 100).roundToInt() / 100f} Hz"
        }
        val generator = index
        androidx.compose.runtime.key(generator, lfo.sync) {
            EffectSlider(
                rateLabel,
                if (lfo.sync) {
                    divisionIndices.indexOf(division).coerceAtLeast(0).toFloat() / divisionIndices.lastIndex
                } else {
                    lfo.rate
                },
                rateText,
                { value ->
                    val rate = if (lfo.sync) {
                        dragDivisions = divisionIndices
                        divisionIndices[(value * divisionIndices.lastIndex).roundToInt()].toFloat() /
                            SharedLfo.divisions.lastIndex
                    } else {
                        value
                    }
                    onChange(generator) { if (it.sync == lfo.sync) it.copy(rate = rate) else it }
                },
                steps = if (lfo.sync) divisionIndices.size - 2 else 0,
                accessibilityLabel = "LFO ${generator + 1} $rateLabel",
                onValueChangeFinished = { dragDivisions = null }
            )
        }
        val destinationColumns = 3
        val destinationTextStyle = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 12.sp,
            lineHeight = 12.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )
        val viewConfiguration = LocalViewConfiguration.current
        CompositionLocalProvider(
            LocalViewConfiguration provides remember(viewConfiguration) {
                object : ViewConfiguration by viewConfiguration {
                    override val longPressTimeoutMillis: Long = 650L
                }
            }
        ) {
            repeat(layout.slots.size / destinationColumns) { row ->
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(spacing)
                ) {
                    repeat(destinationColumns) { column ->
                        val slot = row * destinationColumns + column
                        val destination = routes.getOrNull(layout.slots[slot])
                        val destinationName = destination?.let { destinationLabel(it) }
                        TextButton(
                            if (destination != null && destinationName != null) {
                                "$destinationName ${depthLabel(destination.depth)}"
                            } else {
                                "Destination ${slot + 1}"
                            },
                            destination?.enabled == true,
                            {
                                if (destination == null) {
                                    editingDestination = slot
                                } else {
                                    onChange(index) { current ->
                                        current.editDestination(channel, slot, destination.parameter) { route ->
                                            route?.copy(enabled = !route.enabled)
                                        }
                                    }
                                }
                            },
                            Modifier.weight(1f).fillMaxHeight(),
                            onLongClick = { editingDestination = slot },
                            maxLines = 2,
                            textAlign = TextAlign.Center,
                            textStyle = destinationTextStyle
                        )
                    }
                }
            }
        }
    }
    fun routeSummary(route: ModulationRoute): String {
        val status = if (route.enabled) "On" else "Off"
        return "${destinationLabel(route)} · $status · ${depthLabel(route.depth)}"
    }
    if (showRoutes && layout.extra.isNotEmpty()) {
        Dialog(onDismissRequest = { showRoutes = false }) {
            Column(
                Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
                    .padding(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing)
            ) {
                Text(
                    "LFO ${index + 1} · ${ChannelName.entries[channel]} destinations",
                    color = MaterialTheme.colorScheme.onSurface
                )
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    val count = layout.slots.size
                    repeat(count + layout.extra.size) { slot ->
                        val id = if (slot < count) layout.slots[slot] else layout.extra[slot - count]
                        val label = if (slot < count) "Slot ${slot + 1}" else "Extra ${slot - count + 1}"
                        TextButton(
                            "$label · ${routeSummary(routes[id])}",
                            routes[id].enabled,
                            {
                                showRoutes = false
                                editingDestination = slot
                            },
                            Modifier.fillMaxWidth().heightIn(min = 40.dp),
                            maxLines = 3
                        )
                    }
                }
                TextButton("Done", true, { showRoutes = false }, Modifier.fillMaxWidth().height(36.dp))
            }
        }
    }
    editingDestination?.let { slot ->
        val route = routes.getOrNull(layout.routeIndex(slot))
        var pendingDepth by remember(channel, index, slot, route?.parameter) { mutableFloatStateOf(route?.depth ?: 0f) }
        var pendingTap by remember(channel, index, slot, route?.parameter) { mutableStateOf<DepthTap?>(null) }
        fun setDepth(value: Float) {
            pendingTap = null
            pendingDepth = value
            onChange(index) { current ->
                current.editDestination(channel, slot, route?.parameter) { it?.copy(depth = value) }
            }
        }
        fun commitTap() {
            pendingTap?.let { setDepth(it.value) }
        }
        fun closeDestination() {
            commitTap()
            editingDestination = null
        }
        val timeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
        val tapSlop = android.view.ViewConfiguration.get(LocalContext.current).scaledDoubleTapSlop.toFloat()
        val waiting = pendingTap
        LaunchedEffect(channel, index, slot, route?.parameter, waiting) {
            if (waiting != null) {
                delay(timeout)
                if (waiting === pendingTap) commitTap()
            }
        }
        val destinationChannel = route?.channel ?: channel
        val owners = remember(membership, channel, slot) {
            val layouts = mutableMapOf<Int, DestinationLayout>()
            buildMap {
                routes.forEachIndexed { i, other ->
                    if (other == route) return@forEachIndexed
                    if (other.channel != destinationChannel && LfoDestinations.isVoiceParameter(other.parameter)) {
                        return@forEachIndexed
                    }
                    val owner = layouts.getOrPut(other.channel) { DestinationLayout(routes, other.channel) }
                    val cell = owner.slots.indexOf(i)
                    val location = if (cell >= 0) "Slot ${cell + 1}" else "Extra ${owner.extra.indexOf(i) + 1}"
                    put(other.parameter, "${ChannelName.entries[other.channel]} $location")
                }
            }
        }
        val windowSize = LocalWindowInfo.current.containerSize
        val density = LocalDensity.current
        val windowWidth = with(density) { windowSize.width.toDp() }
        val dialogWidth = minOf(640.dp, windowWidth * .8f)
        val dialogVerticalMargin = 16.dp
        val dialogMaxHeight = (with(density) { windowSize.height.toDp() } - dialogVerticalMargin * 2)
            .coerceAtLeast(0.dp)
        Dialog(
            onDismissRequest = ::closeDestination,
            properties = DialogProperties(dismissOnClickOutside = true, usePlatformDefaultWidth = false)
        ) {
            var category by remember(channel, index, slot) {
                mutableIntStateOf(
                    categories.indexOfFirst { targets ->
                        targets.any { it.first == route?.parameter }
                    }.coerceAtLeast(0)
                )
            }
            val selectedCategory = category
            val categoryTargets = categories[selectedCategory]
            val menuColumns = 5
            val polyVoice = destinationChannel == 7 && selectedCategory == 0
            val menuRows = if (polyVoice) 5 else 4
            val destinationsPerPage = menuColumns * menuRows
            val destinationHeight = 32.dp
            val pages = remember(categoryTargets, destinationsPerPage) { categoryTargets.chunked(destinationsPerPage) }
            val pager = androidx.compose.runtime.key(channel, index, slot, selectedCategory) {
                rememberPagerState(
                    initialPage = categoryTargets.indexOfFirst { it.first == route?.parameter }
                        .coerceAtLeast(0) / destinationsPerPage,
                    pageCount = { pages.size }
                )
            }
            Column(
                Modifier.width(dialogWidth)
                    .height(dialogMaxHeight)
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small)
                    .padding(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    listOf("Voice", "Delay", "Rev", "Sat", "Modal").forEachIndexed { i, label ->
                        TextButton(label, selectedCategory == i, { category = i }, Modifier.weight(1f).height(32.dp))
                    }
                }
                val full = routes.size >= 64
                if (full && route == null) {
                    Text(
                        "64/64 routes across all voices. Remove a destination on this LFO to free a slot.",
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    LfoDepthSlider(
                        pendingDepth,
                        onTap = { tap ->
                            val first = pendingTap
                            if (first != null && first.pairsWith(tap, timeout, tapSlop)) {
                                setDepth(0f)
                            } else {
                                commitTap()
                                pendingTap = tap
                            }
                        },
                        onChange = ::setDepth
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    TextButton(
                        "REMOVE",
                        false,
                        {
                            pendingTap = null
                            onChange(index) { it.editDestination(channel, slot, route?.parameter) { null } }
                            editingDestination = null
                        },
                        Modifier.weight(1f).height(26.dp),
                        enabled = route != null
                    )
                    TextButton(
                        "DONE",
                        true,
                        ::closeDestination,
                        Modifier.weight(1f).height(26.dp)
                    )
                }
                Box(Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            selectedCategory == 0 -> ""
                            selectedCategory == categories.lastIndex -> "Send per voice · other controls shared"
                            else -> "Shared effect · all voices"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (pages.size > 1) {
                        Text(
                            pages.indices.joinToString("  ") { if (it == pager.currentPage) "●" else "○" },
                            Modifier.align(Alignment.Center),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                HorizontalPager(
                    state = pager,
                    key = { page -> "$channel-$index-$slot-$selectedCategory-$page" },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalAlignment = Alignment.Top
                ) { page ->
                    val pageTargets = pages[page]
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(spacing)
                    ) {
                        repeat((pageTargets.size + menuColumns - 1) / menuColumns) { row ->
                            val rowStart = row * menuColumns
                            val rowSize = minOf(menuColumns, pageTargets.size - rowStart)
                            val firstColumn = if (polyVoice) (menuColumns - rowSize) / 2 else 0
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                                repeat(menuColumns) { column ->
                                    val target = if (column in firstColumn until firstColumn + rowSize) {
                                        pageTargets[rowStart + column - firstColumn]
                                    } else {
                                        null
                                    }
                                    if (target == null) {
                                        Spacer(Modifier.weight(1f).height(destinationHeight))
                                    } else {
                                        val owner = owners[target.first]
                                        TextButton(
                                            if (owner == null) target.second else "${target.second}\n$owner",
                                            route?.parameter == target.first,
                                            {
                                                commitTap()
                                                val depth = pendingDepth
                                                val parameter = target.first
                                                val gridSlot = slot.takeIf { it < layout.slots.size }
                                                onChange(index) { current ->
                                                    current.editDestination(channel, slot, route?.parameter) {
                                                        it?.copy(parameter = parameter, enabled = true)
                                                            ?: ModulationRoute(channel, parameter, depth, gridSlot)
                                                    }
                                                }
                                            },
                                            Modifier.weight(1f).heightIn(min = destinationHeight),
                                            enabled = owner == null &&
                                                (
                                                    route != null ||
                                                        (
                                                            layout.slots.any { it < 0 } &&
                                                                !full
                                                            )
                                                    ),
                                            textAlign = TextAlign.Center,
                                            textStyle = MaterialTheme.typography.labelMedium,
                                            maxLines = Int.MAX_VALUE
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (layout.extra.isNotEmpty()) {
                    Column(Modifier.heightIn(max = 96.dp).verticalScroll(rememberScrollState())) {
                        layout.extra.forEachIndexed { extra, routeIndex ->
                            TextButton(
                                "Edit ${routeSummary(routes[routeIndex])}",
                                slot == extra + layout.slots.size,
                                {
                                    commitTap()
                                    editingDestination = extra + layout.slots.size
                                },
                                Modifier.fillMaxWidth().height(32.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LfoSyncButton(sync: Boolean, enabled: Boolean, tempo: Int, diameter: Dp, onChange: (Boolean) -> Unit) {
    val running = sync && enabled
    val cycleMillis = if (running) 60_000.0 / tempo.coerceAtLeast(1) else 0.0
    val pulse = remember(cycleMillis) { Animatable(0f) }
    LaunchedEffect(cycleMillis) {
        if (cycleMillis > 0) {
            // Skip whole beats to keep visual pulses below three per second.
            val periodMillis = (cycleMillis * kotlin.math.ceil(334.0 / cycleMillis)).toLong()
            while (true) {
                val started = SystemClock.uptimeMillis()
                pulse.animateTo(1f, tween(90))
                pulse.animateTo(0f, tween(150))
                delay((periodMillis - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0L))
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(diameter)
            .border(2.dp, if (sync) colors.secondary else colors.onSurface, CircleShape)
            .clip(CircleShape)
            .drawBehind {
                val face = if (running) {
                    lerp(colors.secondary, Color(0xffffbf54), pulse.value)
                } else {
                    colors.surfaceContainerHigh
                }
                drawRect(face)
            }
            .toggleable(sync, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = "SYNC" },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "SYNC",
            softWrap = false,
            color = if (running) colors.onSecondary else colors.onSurface,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

private fun depthLabel(value: Float): String {
    val percent = value * 100
    if (value == 0f || abs(percent) >= 1f) return "${percent.roundToInt()}%"
    val sign = if (value < 0f) "-" else "+"
    if (abs(percent) < .1f) return "$sign<0.1%"
    return "$sign${(abs(percent) * 10).roundToInt() / 10f}%"
}

internal data class DepthTap(
    val value: Float,
    val position: Offset,
    val time: Long
) {
    fun pairsWith(next: DepthTap, timeout: Long, slop: Float): Boolean =
        next.time - time in 0L..timeout && (position - next.position).getDistance() <= slop
}

@Composable
private fun LfoDepthSlider(value: Float, onTap: (DepthTap) -> Unit, onChange: (Float) -> Unit) {
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnChange by rememberUpdatedState(onChange)
    val accent = MaterialTheme.colorScheme.secondary
    val handle = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.surfaceContainer
    val spacing = AppTheme.dimens.paddingSmall
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small),
        horizontalArrangement = Arrangement.spacedBy(spacing / 2),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Canvas(
            Modifier.weight(1f).height(48.dp).semantics {
                contentDescription = "Depth. Double tap to reset to zero."
                stateDescription = depthLabel(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value, -1f..1f)
                customActions = listOf(
                    CustomAccessibilityAction("Reset depth to zero") {
                        currentOnChange(0f)
                        true
                    }
                )
                setProgress {
                    if (!it.isFinite()) return@setProgress false
                    val next = it.coerceIn(-1f, 1f)
                    if (next == value) return@setProgress false
                    currentOnChange(next)
                    true
                }
            }.pointerInput(Unit) {
                val inset = 8.dp.toPx()
                fun depth(x: Float) = ((x - inset) / (size.width - 2 * inset).coerceAtLeast(1f) * 2 - 1)
                    .coerceIn(-1f, 1f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                    var finger = down
                    var lastDepth = Float.NaN
                    while (finger.pressed) {
                        val event = if (lastDepth.isFinite()) {
                            awaitPointerEvent()
                        } else {
                            val remaining = deadline - SystemClock.uptimeMillis()
                            if (remaining > 0) withTimeoutOrNull(remaining) { awaitPointerEvent() } else null
                        }
                        if (event != null) {
                            finger = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (finger.isConsumed) break
                            finger.consume()
                        }
                        val position = finger.position
                        val next = depth(position.x)
                        // Only a short, stationary tap participates in double-tap reset.
                        val moved = abs(position.x - down.position.x) >= viewConfiguration.touchSlop
                        if (lastDepth.isNaN() && event != null && !moved) {
                            if (!finger.pressed) currentOnTap(DepthTap(next, position, finger.uptimeMillis))
                        } else if (next != lastDepth) {
                            currentOnChange(next)
                            lastDepth = next
                        }
                    }
                }
            }
        ) {
            val inset = 8.dp.toPx()
            val end = (size.width - inset).coerceAtLeast(inset)
            val y = size.height / 2
            val x = inset + (end - inset) * (value.coerceIn(-1f, 1f) + 1) / 2
            drawRoundRect(
                accent,
                Offset(inset, y - 14.dp.toPx()),
                Size(end - inset, 28.dp.toPx()),
                CornerRadius(6.dp.toPx())
            )
            // Dots between zero and the handle turn white in either direction.
            repeat(19) { dot ->
                val tick = dot + 1
                val position = tick / 10f - 1f
                val crossed = (position < 0f && position >= value) || (position > 0f && position <= value)
                val color = if (crossed) Color.White else Color.Black
                drawCircle(color, 1.6.dp.toPx(), Offset(inset + (end - inset) * tick / 20f, y))
            }
            val thumbTop = Offset(x - 5.dp.toPx(), y - 22.dp.toPx())
            val thumbSize = Size(10.dp.toPx(), 44.dp.toPx())
            drawRoundRect(handle, thumbTop, thumbSize, CornerRadius(3.dp.toPx()))
            drawRoundRect(outline, thumbTop, thumbSize, CornerRadius(3.dp.toPx()), style = Stroke(1.dp.toPx()))
            drawLine(accent, Offset(x, y - 14.dp.toPx()), Offset(x, y + 14.dp.toPx()), 2.dp.toPx())
        }
        Text(
            depthLabel(value),
            modifier = Modifier.widthIn(min = 52.dp),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

private fun targetsByCategory(channel: Int) = listOf(
    LfoDestinations.voiceTargets[channel] + listOf(
        SharedLfo.DELAY_SEND to "Delay Send",
        SharedLfo.REVERB_SEND to "Reverb Send",
        SharedLfo.SAT_SEND to "Sat Send"
    ),
    listOf("Time", "Feedback", "Frequency", "Resonance", "Flutter", "Return")
        .mapIndexed { i, label -> SharedLfo.EFFECT_FIRST + i to label },
    listOf("Damping", "Bandwidth", "Decay", "Diffusion", "Modulation", "Return")
        .mapIndexed { i, label -> SharedLfo.EFFECT_FIRST + 6 + i to label },
    listOf(
        SharedLfo.SAT_DRIVE to "Drive",
        SharedLfo.SAT_MIX to "Mix",
        SharedLfo.SAT_OUTPUT_TRIM to "Output trim"
    ),
    listOf(
        SharedLfo.MODAL_SEND to "Send",
        SharedLfo.MODAL_ECHO to "Echo",
        SharedLfo.MODAL_TUNE to "Tune",
        SharedLfo.MODAL_BODY to "Body",
        SharedLfo.MODAL_DECAY to "Decay",
        SharedLfo.MODAL_RETURN to "Return"
    )
)

// Depth and enabled edits keep the same routing and can reuse the slot layout.
internal class RouteMembership(
    private val routes: List<ModulationRoute>
) {
    override fun equals(other: Any?): Boolean {
        if (other !is RouteMembership || routes.size != other.routes.size) return false
        return routes.indices.all { i ->
            val a = routes[i]
            val b = other.routes[i]
            a.channel == b.channel && a.parameter == b.parameter && a.slot == b.slot
        }
    }

    override fun hashCode(): Int = routes.size
}

internal class DestinationLayout(
    routes: List<ModulationRoute>,
    channel: Int
) {
    val slots = IntArray(9) { -1 }
    val extra = mutableListOf<Int>()

    init {
        // Keep indices into the original list. A grid position is only a display choice.
        val owned = routes.indices.filter {
            routes[it].channel == channel && LfoDestinations.supports(channel, routes[it].parameter)
        }
        owned.forEach { i ->
            val slot = routes[i].slot
            if (slot != null && slot in slots.indices) slots[slot] = i
        }
        owned.forEach { i ->
            if (i !in slots) {
                val free = slots.indexOf(-1)
                if (free >= 0) slots[free] = i else extra.add(i)
            }
        }
    }

    fun routeIndex(slot: Int): Int = slots.getOrNull(slot) ?: extra.getOrNull(slot - slots.size) ?: -1
}

internal fun SharedLfo.editDestination(
    channel: Int,
    slot: Int,
    displayedParameter: Int?,
    edit: (ModulationRoute?) -> ModulationRoute?
): SharedLfo {
    // Removing a destination can move an overflow route into its slot before the next render.
    val index = if (displayedParameter == null) {
        if (DestinationLayout(routes, channel).routeIndex(slot) >= 0) return this
        -1
    } else {
        routes.indexOfFirst { it.channel == channel && it.parameter == displayedParameter }
            .takeIf { it >= 0 } ?: return this
    }
    val existing = routes.getOrNull(index)
    val replacement = edit(existing)
    if (existing == replacement) return this
    if (replacement != null && existing?.parameter != replacement.parameter) {
        val taken = routes.any {
            it.parameter == replacement.parameter &&
                (it.channel == channel || !LfoDestinations.isVoiceParameter(it.parameter))
        }
        if (taken) return this
    }
    if (existing == null && routes.size >= 64) return this
    val updated = routes.toMutableList()
    when {
        replacement == null -> updated.removeAt(index)
        existing == null -> updated.add(replacement)
        else -> updated[index] = replacement
    }
    return copy(routes = updated)
}
