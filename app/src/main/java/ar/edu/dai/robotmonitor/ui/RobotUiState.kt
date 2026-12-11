package ar.edu.dai.robotmonitor.ui

import ar.edu.dai.robotmonitor.data.OperatorInfo
import ar.edu.dai.robotmonitor.domain.Eligibility
import ar.edu.dai.robotmonitor.domain.FleetFilter
import ar.edu.dai.robotmonitor.domain.OperationState
import ar.edu.dai.robotmonitor.domain.Robot

/** Situación de la flota, derivada de Room (¿hubo sync?) y del resultado de la última consulta. */
sealed interface FleetStatus {
    /** Nunca hubo una consulta exitosa y hay una en curso (o todavía se lee Room). */
    data object InitialLoading : FleetStatus
    /** La última consulta exitosa devolvió una lista vacía y la última consulta no falló. */
    data object EmptyConfirmed : FleetStatus
    /** Hay robots guardados y la última consulta no falló. */
    data object Content : FleetStatus
    /** La consulta falló y nunca hubo una exitosa: no hay nada que mostrar. */
    data class ErrorNoData(val message: String) : FleetStatus
    /** La consulta falló pero se muestran los datos guardados (posiblemente una flota vacía confirmada). */
    data class ErrorWithData(val message: String) : FleetStatus
}

sealed interface OperatorUiState {
    data object Idle : OperatorUiState
    data object Loading : OperatorUiState
    data class Success(val info: OperatorInfo) : OperatorUiState
    data class Error(val message: String) : OperatorUiState
}

data class RobotItemUi(
    val robot: Robot,
    val ageSeconds: Long,
    val eligibility: Eligibility,
    val operation: OperationState?
) {
    val canRequest: Boolean get() = eligibility is Eligibility.Allowed
}

data class RobotUiState(
    val fleetStatus: FleetStatus = FleetStatus.InitialLoading,
    val isRefreshing: Boolean = false,
    val lastSuccessAt: Long? = null,
    val totalCount: Int = 0,
    val filter: FleetFilter = FleetFilter.ALL,
    val visibleRobots: List<RobotItemUi> = emptyList(),
    val operator: OperatorUiState = OperatorUiState.Idle
)
