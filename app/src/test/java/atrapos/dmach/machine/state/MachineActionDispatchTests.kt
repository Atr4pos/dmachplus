package atrapos.dmach.machine.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class MachineActionDispatchTests {
    @Test
    fun startupAndQueuedInputReachBothBranchesInOrder(): Unit = runBlocking {
        val queue = Channel<String>(Channel.UNLIMITED)
        queue.send("press")
        queue.send("release")
        queue.close()

        var collections = 0
        val input = flow {
            collections++
            emit("load")
            emit("playback")
            emit("settings")
            emitAll(queue.receiveAsFlow())
        }
        val waiting = CompletableDeferred<Unit>()
        val allowLateBranch = CompletableDeferred<Unit>()
        withTimeout(5_000) {
            val result = async {
                dispatchActions(input) { actions ->
                    listOf(
                        actions.map { "first" to it },
                        actions.onStart {
                            waiting.complete(Unit)
                            allowLateBranch.await()
                        }.map { "late" to it }
                    )
                }.toList()
            }
            waiting.await()
            assertEquals(0, collections)
            allowLateBranch.complete(Unit)
            val actual = result.await().groupBy({ it.first }, { it.second })
            val expected = listOf("load", "playback", "settings", "press", "release")
            assertEquals(mapOf("first" to expected, "late" to expected), actual)
            assertEquals(1, collections)
        }
    }
}
