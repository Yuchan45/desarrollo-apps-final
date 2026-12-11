package ar.edu.dai.robotmonitor.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ar.edu.dai.robotmonitor.RobotApp
import ar.edu.dai.robotmonitor.data.FleetSnapshot
import ar.edu.dai.robotmonitor.data.OperationOutcome
import ar.edu.dai.robotmonitor.data.OperatorRepository
import ar.edu.dai.robotmonitor.data.OperatorResult
import ar.edu.dai.robotmonitor.data.RefreshResult
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.domain.Eligibility
import ar.edu.dai.robotmonitor.domain.FleetFilter
import ar.edu.dai.robotmonitor.domain.OperationPolicy
import ar.edu.dai.robotmonitor.domain.OperationState
import ar.edu.dai.robotmonitor.domain.applyFilter
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Resultado de la última consulta de flota (no se persiste: Room guarda los datos, no el error). */
private sealed interface FetchState {
    data object Idle : FetchState
    data object Loading : FetchState
    data class Failed(val message: String) : FetchState
}

class RobotViewModel(
    private val robots: RobotRepository,
    private val operators: OperatorRepository,
    private val savedState: SavedStateHandle,
    private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {

    // --- Entradas de la UI conservadas ante rotación y muerte del proceso ---
    private val filter: StateFlow<FleetFilter> = savedState.getStateFlow(KEY_FILTER, FleetFilter.ALL)
    /** Expuesto aparte para que el TextField se actualice sin pasar por el combine (evita saltos de cursor). */
    val search: StateFlow<String> = savedState.getStateFlow(KEY_SEARCH, "")

    // --- Estado en memoria (vive mientras viva el ViewModel) ---
    private val fetchState = MutableStateFlow<FetchState>(FetchState.Idle)
    private val operations = MutableStateFlow<Map<String, OperationState>>(emptyMap())
    private val operator = MutableStateFlow<OperatorUiState>(OperatorUiState.Idle)

    /** Robots con una solicitud entre la validación y la respuesta. Solo se accede desde Main. */
    private val enVuelo = mutableSetOf<String>()
    private var refreshJob: Job? = null

    /** null = Room todavía no emitió (lectura inicial de la base). */
    private val snapshot: Flow<FleetSnapshot?> = robots.observarFlota()
        .map<FleetSnapshot, FleetSnapshot?> { it }
        .onStart { emit(null) }

    /** Reloj de 1 s para que antigüedad y habilitación cambien sin recargar. Se detiene sin observadores. */
    private val ticker: Flow<Long> = flow {
        while (true) {
            emit(clock())
            delay(1_000)
        }
    }

    private data class Inputs(
        val filter: FleetFilter,
        val search: String,
        val operations: Map<String, OperationState>,
        val operator: OperatorUiState
    )

    private val inputs = combine(filter, search, operations, operator, ::Inputs)

    val uiState: StateFlow<RobotUiState> =
        combine(snapshot, fetchState, inputs, ticker) { snap, fetch, inp, now ->
            buildState(snap, fetch, inp, now)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RobotUiState())

    init {
        // Carga inicial controlada: una vez por ViewModel, no por recomposición ni por rotación.
        refrescar()
    }

    // --- Acciones ---

    fun refrescar() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            fetchState.value = FetchState.Loading
            fetchState.value = when (val result = robots.refrescar()) {
                RefreshResult.Success -> FetchState.Idle
                is RefreshResult.Failure -> FetchState.Failed(result.message)
            }
        }
    }

    fun cambiarFiltro(nuevo: FleetFilter) {
        savedState[KEY_FILTER] = nuevo
    }

    fun cambiarBusqueda(texto: String) {
        savedState[KEY_SEARCH] = texto
    }

    /**
     * Valida de nuevo al procesar la acción (no confía en el botón), con el robot actual
     * de Room y el reloj actual. Un único intento: nunca se reenvía automáticamente.
     */
    fun solicitarOperacion(id: String) {
        // Chequeo y marca síncronos en Main: un segundo toque se descarta aunque la UI
        // todavía no haya mostrado "en curso".
        if (!enVuelo.add(id)) return
        viewModelScope.launch {
            try {
                val robot = robots.robotActual(id)
                val eligibility = OperationPolicy.check(robot, clock(), inFlight = false)
                if (eligibility is Eligibility.Denied) {
                    setOperation(OperationState.Blocked(id, eligibility.message))
                    return@launch
                }
                setOperation(OperationState.InProgress(id))
                val result = when (val outcome = robots.solicitarOperacion(id)) {
                    is OperationOutcome.Accepted -> OperationState.Accepted(id, outcome.detail)
                    is OperationOutcome.Rejected -> OperationState.Rejected(id, outcome.detail)
                    is OperationOutcome.Unknown -> OperationState.Unknown(id, outcome.cause)
                }
                setOperation(result)
            } finally {
                enVuelo.remove(id)
            }
        }
    }

    fun consultarOperador() {
        if (operator.value is OperatorUiState.Loading) return
        operator.value = OperatorUiState.Loading
        viewModelScope.launch {
            operator.value = when (val result = operators.consultar()) {
                is OperatorResult.Success -> OperatorUiState.Success(result.info)
                is OperatorResult.Failure -> OperatorUiState.Error(result.message)
            }
        }
    }

    private fun setOperation(state: OperationState) {
        operations.update { it + (state.robotId to state) }
    }

    // --- Derivación del estado ---

    private fun buildState(snap: FleetSnapshot?, fetch: FetchState, inp: Inputs, now: Long): RobotUiState {
        val synced = snap?.hasSynced == true
        val stored = snap?.robots.orEmpty()
        val status = when {
            fetch is FetchState.Failed && synced -> FleetStatus.ErrorWithData(fetch.message)
            fetch is FetchState.Failed -> FleetStatus.ErrorNoData(fetch.message)
            !synced -> FleetStatus.InitialLoading
            stored.isEmpty() -> FleetStatus.EmptyConfirmed
            else -> FleetStatus.Content
        }
        val visible = stored.applyFilter(inp.filter, inp.search).map { robot ->
            val op = inp.operations[robot.id]
            RobotItemUi(
                robot = robot,
                ageSeconds = robot.telemetryAgeMs(now) / 1000,
                eligibility = OperationPolicy.check(robot, now, inFlight = op is OperationState.InProgress),
                operation = op
            )
        }
        return RobotUiState(
            fleetStatus = status,
            isRefreshing = fetch is FetchState.Loading,
            lastSuccessAt = snap?.lastSuccessAt,
            totalCount = stored.size,
            filter = inp.filter,
            visibleRobots = visible,
            operator = inp.operator
        )
    }

    companion object {
        private const val KEY_FILTER = "filter"
        private const val KEY_SEARCH = "search"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as RobotApp
                RobotViewModel(
                    app.container.robotRepository,
                    app.container.operatorRepository,
                    createSavedStateHandle()
                )
            }
        }
    }
}
