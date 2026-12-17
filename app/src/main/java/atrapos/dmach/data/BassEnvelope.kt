package atrapos.dmach.data

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object BassEnvelope {
    fun adAttackMs(position: Float): Double = 125.0.pow(position.coerceIn(0f, 1f).toDouble())
    fun adDecayMs(position: Float): Double = 10.0 * 250.0.pow(position.coerceIn(0f, 1f).toDouble())
    fun filterTimeMs(position: Float): Double = 5.0 * 500.0.pow(position.coerceIn(0f, 1f).toDouble())
    fun pitchTimeMs(position: Float): Double = 500.0.pow(position.coerceIn(0f, 1f).toDouble())
    fun adAttackPosition(ms: Double): Float = logPosition(ms, 1.0, 125.0)
    fun adDecayPosition(ms: Double): Float = logPosition(ms, 10.0, 2500.0)
    fun filterTimePosition(ms: Double): Float = logPosition(ms, 5.0, 2500.0)
    fun pitchTimePosition(ms: Double): Float = logPosition(ms, 1.0, 500.0)
    private fun logPosition(ms: Double, low: Double, high: Double): Float =
        (ln(ms.coerceIn(low, high) / low) / ln(high / low)).toFloat()

    // Historical mappings retained only for loading older presets.

    fun gateMs(tempo: Int, gate: Float): Double =
        15000.0 / max(1, tempo) * (.05 + .9 * gate.coerceIn(0f, 1f))

    fun previousGateMs(tempo: Int, gate: Float): Double =
        15000.0 / max(30, tempo) * (.05 + .9 * gate.coerceIn(0f, 1f))

    fun attackLimitMs(gateMs: Double): Double = max(1.0, min(500.0, .8 * gateMs))

    fun attackMs(position: Float, gateMs: Double): Double =
        attackLimitMs(gateMs).pow(position.coerceIn(0f, 1f).toDouble())

    fun decayMs(position: Float): Double = 10.0 * 300.0.pow(position.coerceIn(0f, 1f).toDouble())

    fun fromPreviousAttack(position: Float, gateMs: Double, previousGateMs: Double = gateMs): Float {
        val limit = attackLimitMs(gateMs)
        if (limit <= 1.0) return 0f
        val previousTime = min(1.0 + 499.0 * position * position, max(1.0, .8 * previousGateMs))
        val time = min(previousTime, limit)
        return (ln(time) / ln(limit)).toFloat().coerceIn(0f, 1f)
    }

    fun fromPreviousDecay(position: Float): Float =
        (ln((10.0 + 1490.0 * position * position) / 10.0) / ln(300.0)).toFloat().coerceIn(0f, 1f)
}

fun Channel.bassGate(): Float = settings.firstNotNullOfOrNull {
    when {
        it.hIndex == 7 -> it.x
        it.vIndex == 7 -> it.y
        else -> null
    }
} ?: .4f

fun Patch.bassGate(): Float = channels.firstOrNull { it.name == "bas" }?.bassGate() ?: .4f
