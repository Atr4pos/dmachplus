package atrapos.dmach.patch

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import atrapos.dmach.R
import atrapos.dmach.patch.state.FileErrorAction
import atrapos.dmach.patch.ui.Patch
import java.io.File
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun PatchScreen(
    navigateUp: () -> Unit,
    viewModel: PatchViewModel = hiltViewModel()
) {
    val currentNavigateUp by rememberUpdatedState(navigateUp)
    val state by viewModel.viewState.collectAsStateWithLifecycle()
    var attempt by remember { mutableIntStateOf(0) }
    val rows = if (state.bankReady) {
        key(viewModel, state.bankFilter, attempt) {
            val entries = remember {
                viewModel.patches(state.bankFilter)
                    .map { Result.success(it.toPersistentList()) }
                    .catch { error ->
                        if (error is CancellationException || error !is Exception) throw error
                        emit(Result.failure(error))
                    }
            }
            entries.collectAsStateWithLifecycle(initialValue = null).value
        }
    } else {
        null
    }
    val scope = rememberCoroutineScope()
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    var preparingExport by remember { mutableStateOf<Job?>(null) }
    val context = LocalContext.current
    val shareLabel = stringResource(R.string.share)
    val shareLauncher = rememberLauncherForActivityResult(StartActivityForResult()) { }
    val importLauncher = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        uri?.let { viewModel.importPatch(it) }
    }
    val exportLauncher = rememberLauncherForActivityResult(CreateDocument("text/plain")) { uri ->
        val snapshot = pendingExport
        pendingExport = null
        uri?.let { viewModel.exportPatch(it, snapshot) }
    }

    fun launchPicker(launch: () -> Unit) {
        try {
            launch()
        } catch (error: RuntimeException) {
            viewModel.onAction(FileErrorAction(error))
        }
    }

    fun prepareDocument(title: String, bank: String, onReady: suspend (File) -> Unit) = scope.launch {
        try {
            onReady(viewModel.prepareDocument(title, bank))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            viewModel.onAction(FileErrorAction(error))
        }
    }

    LaunchedEffect(state.finish) {
        if (state.finish) {
            currentNavigateUp()
        }
    }
    Patch(
        state = state,
        patches = rows?.getOrNull() ?: kotlinx.collections.immutable.persistentListOf(),
        loading = rows == null,
        listFailed = rows?.isFailure == true,
        retryList = { attempt++ },
        onAction = viewModel::onAction,
        onImport = { launchPicker { importLauncher.launch(arrayOf("text/plain")) } },
        onShare = { title, bank ->
            prepareDocument(title, bank) { snapshot ->
                val uri = viewModel.shareUri(snapshot)
                val target = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    clipData = ClipData.newRawUri(title, uri)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, title)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(target, shareLabel).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                shareLauncher.launch(chooser)
            }
        },
        onExport = { title, bank ->
            if (preparingExport?.isActive != true && pendingExport == null) {
                preparingExport = prepareDocument(title, bank) { snapshot ->
                    pendingExport = snapshot.absolutePath
                    try {
                        exportLauncher.launch(snapshot.name)
                    } catch (error: RuntimeException) {
                        pendingExport = null
                        throw error
                    }
                }
            }
        }
    )
}
