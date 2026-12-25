package atrapos.dmach

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import atrapos.dmach.util.StartupDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.Channel.Factory.UNLIMITED
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn

abstract class StateViewModel<Action, Result, ViewState>(
    processor: (Flow<Action>) -> Flow<Result>,
    reducer: (ViewState, Result) -> ViewState,
    onError: (Throwable) -> Result,
    startViewState: ViewState,
    vararg startActions: Action
) : ViewModel() {

    // UI callbacks cannot suspend. Preserve input order, including note releases,
    // instead of silently dropping actions when a bounded queue fills up.
    private val actionsChannel = Channel<Action>(UNLIMITED)

    private val actions: Flow<Action> = flow {
        emitAll(
            flowOf(*startActions).onEach { action ->
                if (StartupDiagnostics.enabled) {
                    StartupDiagnostics.event("action.start.emit ${action?.let { it::class.java.simpleName }}")
                }
            }
        )
        emitAll(actionsChannel.receiveAsFlow())
    }

    val viewState: StateFlow<ViewState> = actions
        .let(processor)
        .catch {
            if (StartupDiagnostics.enabled) StartupDiagnostics.event("processor.error ${it.javaClass.simpleName}")
            emit(onError(it))
        }
        .scan(startViewState) { previousState, result ->
            if (StartupDiagnostics.enabled) {
                val resultType = result?.let { it::class.java.simpleName }
                StartupDiagnostics.once("result $resultType")
            }
            reducer(previousState, result)
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, startViewState)

    fun onAction(action: Action) {
        if (StartupDiagnostics.enabled) {
            val actionType = action?.let { it::class.java.simpleName }
            StartupDiagnostics.once("action.ui.enqueue $actionType")
        }
        val sent = actionsChannel.trySend(action)
        if (StartupDiagnostics.enabled && action is StartupDiagnostics.Traced) {
            action.attempt?.log("enqueue accepted=${sent.isSuccess}")
        }
        // Late callbacks after ViewModel disposal need no further processing.
        check(sent.isSuccess || sent.isClosed)
    }

    override fun onCleared() {
        actionsChannel.cancel()
        super.onCleared()
    }
}
