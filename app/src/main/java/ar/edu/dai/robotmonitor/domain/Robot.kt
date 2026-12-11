package ar.edu.dai.robotmonitor.domain

/** Estado informado por la telemetría. UNKNOWN cubre valores no reconocidos sin romper la lista. */
enum class RobotStatus {
    IDLE, WORKING, ERROR, UNKNOWN;

    companion object {
        fun from(raw: String): RobotStatus = entries.firstOrNull { it.name == raw } ?: UNKNOWN
    }
}

/** Modelo de dominio, independiente del DTO de Retrofit y de la entidad de Room. */
data class Robot(
    val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: RobotStatus,
    val updatedAt: Long // Epoch ms de la muestra de telemetría.
) {
    /** Condición crítica: estado ERROR o batería estrictamente inferior al 20%. */
    val isCritical: Boolean
        get() = status == RobotStatus.ERROR || battery < RobotRules.MIN_BATTERY

    /** Antigüedad de la telemetría respecto de [now]; nunca negativa (tolera desfasaje de reloj). */
    fun telemetryAgeMs(now: Long): Long = (now - updatedAt).coerceAtLeast(0L)

    fun matches(query: String): Boolean {
        val q = query.trim()
        return q.isEmpty() || name.contains(q, ignoreCase = true) || id.contains(q, ignoreCase = true)
    }
}

enum class FleetFilter { ALL, CRITICAL }

fun List<Robot>.applyFilter(filter: FleetFilter, query: String): List<Robot> =
    filter { it.matches(query) && (filter == FleetFilter.ALL || it.isCritical) }

object RobotRules {
    const val MIN_BATTERY = 20
    const val MAX_TELEMETRY_AGE_MS = 30_000L
}
