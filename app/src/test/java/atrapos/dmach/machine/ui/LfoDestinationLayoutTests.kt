package atrapos.dmach.machine.ui

import androidx.compose.ui.geometry.Offset
import atrapos.dmach.data.LfoDestinations
import atrapos.dmach.data.ModulationRoute
import atrapos.dmach.data.SharedLfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LfoDestinationLayoutTests {
    @Test
    fun fullPickerKeepsRouteOwnershipDuringBassAndPolyDepthEdits() {
        for (channel in 6..7) {
            val routes = buildList {
                for (voice in listOf(channel) + (0..7).filter { it != channel }) {
                    for ((parameter, _) in LfoDestinations.voiceTargets[voice]) {
                        add(ModulationRoute(voice, parameter))
                    }
                }
            }.take(64)
            assertThat(routes).hasSize(64)
            val layout = DestinationLayout(routes, channel)
            val membership = RouteMembership(routes)
            var lfo = SharedLfo(routes = routes)
            for (slot in 0 until layout.slots.size + layout.extra.size) {
                val parameter = routes[layout.routeIndex(slot)].parameter
                lfo = lfo.editDestination(channel, slot, parameter) { it?.copy(depth = .75f) }
                assertThat(RouteMembership(lfo.routes)).isEqualTo(membership)
                assertThat(lfo.routes[layout.routeIndex(slot)].depth).isEqualTo(.75f)
            }
        }
    }

    @Test
    fun depthAndEnableEditsReuseLayoutAndReadCurrentValues() {
        val route = ModulationRoute(channel = 0, parameter = 0)
        val saved = listOf(route)
        val edited = listOf(route.copy(depth = -.75f, enabled = false))
        val layout = DestinationLayout(saved, 0)

        assertThat(RouteMembership(edited)).isEqualTo(RouteMembership(saved))
        assertThat(edited[layout.slots[0]]).isEqualTo(edited.single())
        assertThat(edited.single().slot).isNull()
    }

    @Test
    fun sequentialEditsRetainHiddenStoredSlotAndLatestDepth() {
        val lfo = SharedLfo(routes = listOf(ModulationRoute(0, 0, .4f, slot = 10)))
        val moved = lfo.editDestination(0, 0, 0) { it?.copy(parameter = 1) }
        val adjusted = moved.editDestination(0, 0, 1) { it?.copy(depth = -.75f) }
        val disabled = adjusted.editDestination(0, 0, 1) { it?.copy(enabled = false) }
        assertThat(disabled.routes).containsExactly(ModulationRoute(0, 1, -.75f, slot = 10, enabled = false))
        assertThat(disabled.editDestination(0, 0, 1) { null }.routes).isEmpty()
    }

    @Test
    fun stalePickerCannotAssignTheSameTargetTwice() {
        val lfo = SharedLfo(routes = listOf(ModulationRoute(0, 0, .4f, slot = 0)))
        val result = lfo.editDestination(0, 1, null) { ModulationRoute(0, 0, slot = 1) }
        assertThat(result).isSameInstanceAs(lfo)
    }

    @Test
    fun queuedEditsFollowTheirDisplayedParameterAcrossLayoutChanges() {
        val lfo = SharedLfo(routes = listOf(ModulationRoute(0, 0), ModulationRoute(0, 1)))
        val remaining = lfo.editDestination(0, 0, 0) { null }
        assertThat(remaining.editDestination(0, 0, 0) { null }).isSameInstanceAs(remaining)
        assertThat(remaining.editDestination(0, 0, 0) { it?.copy(enabled = false) }).isSameInstanceAs(remaining)
        assertThat(remaining.editDestination(0, 0, null) { ModulationRoute(0, 2) }).isSameInstanceAs(remaining)
        val shifted = remaining.editDestination(0, 1, 1) { it?.copy(enabled = false) }
        assertThat(shifted.routes.single().enabled).isFalse()
    }

    @Test
    fun onlyNearbyQuickDepthTapsFormAResetPair() {
        val first = DepthTap(-.9f, Offset(10f, 20f), 100L)
        val second = DepthTap(-.88f, Offset(12f, 21f), 200L)
        assertThat(first.pairsWith(second, 300L, 24f)).isTrue()
        assertThat(first.pairsWith(second.copy(position = Offset(280f, 20f)), 300L, 24f)).isFalse()
        assertThat(first.pairsWith(second.copy(time = 401L), 300L, 24f)).isFalse()
    }

    @Test
    fun movingReplacingOrReorderingRoutesInvalidatesLayout() {
        val first = ModulationRoute(channel = 0, parameter = 0, slot = 2)
        val second = ModulationRoute(channel = 1, parameter = 1, slot = 1)
        val saved = RouteMembership(listOf(first, second))

        assertThat(RouteMembership(listOf(first.copy(slot = 3), second))).isNotEqualTo(saved)
        assertThat(RouteMembership(listOf(first.copy(parameter = 2), second))).isNotEqualTo(saved)
        assertThat(RouteMembership(listOf(first.copy(channel = 3), second))).isNotEqualTo(saved)
        assertThat(RouteMembership(listOf(second, first))).isNotEqualTo(saved)
        assertThat(RouteMembership(listOf(first))).isNotEqualTo(saved)
    }
}
