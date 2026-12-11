package ar.edu.dai.robotmonitor.domain

/** Motivo por el cual no se permite iniciar una solicitud. */
sealed interface DenialReason {
    val message: String

    data class NotIdle(val status: RobotStatus) : DenialReason {
        override val message get() = "Estado ${status.name}: se requiere IDLE"
    }
    data class LowBattery(val battery: Int) : DenialReason {
        override val message get() = "Batería $battery%: se requiere al menos ${RobotRules.MIN_BATTERY}%"
    }
    data class StaleTelemetry(val ageSeconds: Long) : DenialReason {
        override val message get() =
            "Telemetría de ${ageSeconds}s: máximo ${RobotRules.MAX_TELEMETRY_AGE_MS / 1000}s. Actualizar"
    }
    data object InFlight : DenialReason {
        override val message get() = "Ya hay una solicitud en curso para este robot"
    }
    data object NotFound : DenialReason {
        override val message get() = "El robot ya no figura en la flota"
    }
}

sealed interface Eligibility {
    data object Allowed : Eligibility
    data class Denied(val reasons: List<DenialReason>) : Eligibility {
        val message: String get() = reasons.joinToString(" · ") { it.message }
    }
}

/**
 * Regla única de habilitación. La usa la UI (para el botón) y el ViewModel
 * (al procesar la acción), siempre con el reloj actual.
 */
object OperationPolicy {
    fun check(robot: Robot?, now: Long, inFlight: Boolean): Eligibility {
        if (robot == null) return Eligibility.Denied(listOf(DenialReason.NotFound))
        val reasons = buildList {
            if (inFlight) add(DenialReason.InFlight)
            if (robot.status != RobotStatus.IDLE) add(DenialReason.NotIdle(robot.status))
            if (robot.battery < RobotRules.MIN_BATTERY) add(DenialReason.LowBattery(robot.battery))
            val age = robot.telemetryAgeMs(now)
            if (age > RobotRules.MAX_TELEMETRY_AGE_MS) add(DenialReason.StaleTelemetry(age / 1000))
        }
        return if (reasons.isEmpty()) Eligibility.Allowed else Eligibility.Denied(reasons)
    }
}

/** Resultado de una solicitud operativa. Ninguno se reenvía automáticamente. */
sealed interface OperationState {
    val robotId: String

    data class InProgress(override val robotId: String) : OperationState
    /** El gateway aceptó la solicitud: no demuestra ejecución física. */
    data class Accepted(override val robotId: String, val detail: String) : OperationState
    data class Rejected(override val robotId: String, val detail: String) : OperationState
    /** Falla de comunicación: no se sabe si la solicitud llegó ni si fue aceptada. */
    data class Unknown(override val robotId: String, val cause: String) : OperationState
    /** No se envió: la validación al procesar la acción la bloqueó. */
    data class Blocked(override val robotId: String, val reason: String) : OperationState
}
