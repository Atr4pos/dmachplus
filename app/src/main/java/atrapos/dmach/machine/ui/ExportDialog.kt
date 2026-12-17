package atrapos.dmach.machine.ui

import android.content.ClipData
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import atrapos.dmach.BuildConfig
import atrapos.dmach.R
import atrapos.dmach.core.CoreDialog
import atrapos.dmach.core.LightButton
import atrapos.dmach.core.LightMediumText
import atrapos.dmach.data.FocusEffect
import atrapos.dmach.machine.ExportSession
import atrapos.dmach.playback.ExportQuality
import atrapos.dmach.playback.RenderSnapshot
import atrapos.dmach.playback.RenderedWave
import atrapos.dmach.theme.AppTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val WAV_MIME_TYPE = "audio/wav"
private const val ZIP_MIME_TYPE = "application/zip"
private enum class ExportDestination { SAVE, SHARE }

private suspend fun isReadableExport(file: File): Boolean = withContext(Dispatchers.IO) {
    try {
        file.isFile && file.canRead() && file.length() > 44L
    } catch (_: Exception) {
        false
    }
}

@Composable
private fun RenderingSpinner() {
    val color = MaterialTheme.colorScheme.onSurface
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) {
            withFrameMillis { now -> angle = ((now - start) % 1000L) * 0.36f }
        }
    }
    Canvas(Modifier.size(28.dp).progressSemantics()) {
        val stroke = 4.dp.toPx()
        inset(stroke / 2) {
            drawArc(color, angle, 270f, useCenter = false, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun ExportDialog(
    session: ExportSession,
    onRequest: () -> Unit,
    enabled: Boolean,
    bypassedEffects: Int,
    unsupportedRate: Boolean,
    renderedWave: RenderedWave?,
    waveQuality: ExportQuality,
    waveRepetitions: Int,
    waveTails: Boolean,
    renderGeneration: Int,
    failed: Boolean,
    onRender: (ExportQuality, Int, Boolean, RenderSnapshot) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val shareLabel = stringResource(R.string.share)
    val currentOnRender by rememberUpdatedState(onRender)
    var quality by rememberSaveable { mutableStateOf(ExportQuality.NORMAL) }
    var repetitions by rememberSaveable { mutableIntStateOf(0) }
    var tails by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf<ExportDestination?>(null) }
    var requestedGeneration by rememberSaveable { mutableStateOf<Int?>(null) }
    var deliveryFilePath by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf<ExportDestination?>(null) }
    val save = session.save
    fun operationStatus(): Int? = when {
        session.save != ExportSession.Save.IDLE -> R.string.export_saving
        !enabled -> R.string.export_rendering
        pending != null && requestedGeneration != renderGeneration -> R.string.export_checking
        pending != null -> R.string.export_rendering
        choosing == ExportDestination.SAVE -> R.string.export_choose_save
        choosing != null -> R.string.export_choose_share
        else -> null
    }
    val status = operationStatus()
    val busy = status != null
    val canDismiss = !busy || status == R.string.export_choose_share

    val shareLauncher = rememberLauncherForActivityResult(StartActivityForResult()) { choosing = null }
    val mime = if (quality == ExportQuality.STEMS) ZIP_MIME_TYPE else WAV_MIME_TYPE
    val saveLauncher = rememberLauncherForActivityResult(CreateDocument(mime)) { uri ->
        choosing = null
        val source = deliveryFilePath?.let(::File)
        if (uri != null) session.saveTo(context.applicationContext.contentResolver, uri, renderedWave, source)
    }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(save) {
        when (save) {
            ExportSession.Save.SAVED -> currentOnDismiss()
            ExportSession.Save.FAILED -> Toast.makeText(context, R.string.export_save_failed, Toast.LENGTH_SHORT).show()
            else -> return@LaunchedEffect
        }
        session.acknowledgeSave()
    }

    fun deliver(destination: ExportDestination, wave: RenderedWave) {
        val file = wave.file
        val displayName = file.nameWithoutExtension.replace(Regex("_\\d+$"), "") + "." + file.extension
        deliveryFilePath = file.absolutePath
        choosing = destination
        try {
            if (destination == ExportDestination.SAVE) {
                saveLauncher.launch(displayName)
            } else {
                val uri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID, file, displayName)
                val target = Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    clipData = ClipData.newRawUri(displayName, uri)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, displayName)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(target, shareLabel).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                shareLauncher.launch(chooser)
            }
            if (wave.tailLimitReached) {
                Toast.makeText(context, R.string.export_tail_limit, Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {
            choosing = null
            val message = if (destination == ExportDestination.SAVE) {
                R.string.export_save_failed
            } else {
                R.string.export_share_failed
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    // Keep the destination across recreation during either readability check.
    // A null generation checks the cache. A recorded generation waits for a new render.
    LaunchedEffect(pending, renderGeneration, enabled) {
        val destination = pending ?: return@LaunchedEffect
        if (!enabled || requestedGeneration == renderGeneration) return@LaunchedEffect
        val checkingCache = requestedGeneration == null
        val matches = waveQuality == quality && waveRepetitions == repetitions && waveTails == tails
        val expected = session.request
        val cached = renderedWave?.takeIf { !failed && matches && it.source == expected && isReadableExport(it.file) }
        if (expected == null || !session.isCurrent(expected)) {
            pending = null
            Toast.makeText(context, R.string.export_render_failed, Toast.LENGTH_SHORT).show()
        } else if (cached != null) {
            pending = null
            deliver(destination, cached)
        } else if (checkingCache) {
            requestedGeneration = renderGeneration
            currentOnRender(quality, repetitions, tails, expected)
        } else {
            pending = null
            if (!failed) {
                Toast.makeText(context, R.string.export_render_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun request(destination: ExportDestination) {
        if (operationStatus() != null) return
        onRequest()
        requestedGeneration = null
        pending = destination
    }

    CoreDialog(
        onDismiss = { if (canDismiss) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = canDismiss, dismissOnClickOutside = canDismiss)
    ) {
        Column(
            modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
                .verticalScroll(rememberScrollState())
                .padding(AppTheme.dimens.paddingLarge),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                LightMediumText(text = stringResource(R.string.export_wave_file))
                if (bypassedEffects != 0) {
                    val excluded = remember(bypassedEffects) {
                        FocusEffect.entries.filter { bypassedEffects and it.bypassBit != 0 }
                            .joinToString(" · ") { it.panel }
                    }
                    Text(
                        stringResource(R.string.export_bypassed, excluded),
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ExportQuality.entries.forEach { choice ->
                        if (choice == ExportQuality.STEMS && !BuildConfig.STEM_EXPORT) return@forEach
                        val label = when (choice) {
                            ExportQuality.NORMAL -> R.string.export_normal
                            ExportQuality.MAX -> R.string.export_max_quality
                            ExportQuality.STEMS -> R.string.export_stems
                        }
                        ExportOption(
                            label = stringResource(label),
                            checked = quality == choice,
                            exclusive = true,
                            enabled = !busy,
                            onCheckedChange = { quality = choice },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = Color.Black)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.export_length),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    listOf(2, 4, 8).forEach { count ->
                        ExportOption(
                            label = stringResource(R.string.export_pattern_repetitions, count),
                            checked = repetitions == count,
                            enabled = !busy,
                            onCheckedChange = { repetitions = if (it) count else 0 },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    ExportOption(
                        label = stringResource(R.string.export_tails),
                        checked = tails,
                        enabled = !busy,
                        onCheckedChange = { tails = it },
                        modifier = Modifier.weight(1.45f)
                    )
                }
                if (tails) {
                    Text(stringResource(R.string.export_tail_duration), style = MaterialTheme.typography.bodySmall)
                }
                val format = when (quality) {
                    ExportQuality.NORMAL -> R.string.export_normal_format
                    ExportQuality.MAX -> R.string.export_max_format
                    ExportQuality.STEMS -> R.string.export_stems_format
                }
                Text(
                    stringResource(format),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (failed && pending == null) {
                Text(
                    stringResource(if (unsupportedRate) R.string.export_requires_48 else R.string.export_render_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (!enabled && pending != null) {
                // Equal side widths hold the spinner at the midpoint even when the status wraps.
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.export_rendering),
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    RenderingSpinner()
                    ElevatedButton(
                        onClick = {
                            pending = null
                            session.cancelRender()
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text(stringResource(R.string.cancel), textAlign = TextAlign.Center)
                    }
                }
            } else if (status != null) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (choosing == null) {
                        if (status == R.string.export_rendering) {
                            RenderingSpinner()
                        } else {
                            CircularProgressIndicator(Modifier.size(28.dp), color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Text(
                        stringResource(status),
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LightButton(stringResource(R.string.save), { request(ExportDestination.SAVE) }, Modifier.weight(1f))
                    LightButton(stringResource(R.string.share), {
                        request(ExportDestination.SHARE)
                    }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ExportOption(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    exclusive: Boolean = false
) {
    val option = modifier.heightIn(min = 48.dp)
    Row(
        if (exclusive) {
            option.selectable(checked, enabled = enabled, role = Role.RadioButton) { onCheckedChange(true) }
        } else {
            option.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (exclusive) {
            RadioButton(selected = checked, onClick = null, enabled = enabled)
        } else {
            Checkbox(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.secondary,
                    uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    checkmarkColor = MaterialTheme.colorScheme.onSecondary
                )
            )
        }
        Text(
            label,
            Modifier.padding(start = 4.dp),
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
