package ar.edu.dai.robotmonitor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ar.edu.dai.robotmonitor.domain.Eligibility
import ar.edu.dai.robotmonitor.domain.FleetFilter
import ar.edu.dai.robotmonitor.domain.OperationState
import ar.edu.dai.robotmonitor.domain.RobotRules
import ar.edu.dai.robotmonitor.domain.RobotStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val ErrorColor = Color(0xFFB3261E)
private val OkColor = Color(0xFF1B6E3A)
private val WarnColor = Color(0xFF8A5A00)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())

private fun formatTime(epochMs: Long): String = timeFormat.format(Instant.ofEpochMilli(epochMs))

/** Punto de conexión con el ViewModel: recolecta respetando el ciclo de vida. */
@Composable
fun RobotRoute(viewModel: RobotViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val search by viewModel.search.collectAsStateWithLifecycle()
    RobotScreen(
        state = state,
        search = search,
        onRefresh = viewModel::refrescar,
        onFilterChange = viewModel::cambiarFiltro,
        onSearchChange = viewModel::cambiarBusqueda,
        onRequestOperation = viewModel::solicitarOperacion,
        onQueryOperator = viewModel::consultarOperador
    )
}

/** Sin estado propio ni acceso a datos: dibuja [state] y comunica acciones. */
@Composable
fun RobotScreen(
    state: RobotUiState,
    search: String,
    onRefresh: () -> Unit,
    onFilterChange: (FleetFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onRequestOperation: (String) -> Unit,
    onQueryOperator: () -> Unit
) {
    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Robot Operations Monitor", style = MaterialTheme.typography.headlineSmall)
                Text("DAI · MVVM + Repository + Room", style = MaterialTheme.typography.labelMedium)
            }
            item { OperatorCard(state.operator, onQueryOperator) }
            item {
                OutlinedTextField(
                    value = search, onValueChange = onSearchChange,
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item { FilterRow(state.filter, onFilterChange) }
            item {
                Button(onClick = onRefresh, enabled = !state.isRefreshing,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.isRefreshing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            }
            item { FleetStatusBanner(state) }
            if (state.totalCount > 0) {
                item {
                    Text("Robots: ${state.visibleRobots.size} de ${state.totalCount}",
                        style = MaterialTheme.typography.titleMedium)
                }
                if (state.visibleRobots.isEmpty()) {
                    item {
                        Text(
                            if (state.filter == FleetFilter.CRITICAL) "Ningún robot en condición crítica."
                            else "Ningún robot coincide con la búsqueda.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                items(state.visibleRobots, key = { it.robot.id }) { item ->
                    RobotCard(item, onRequest = { onRequestOperation(item.robot.id) })
                }
            }
        }
    }
}

@Composable
private fun OperatorCard(state: OperatorUiState, onQuery: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Operador", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(onClick = onQuery, enabled = state !is OperatorUiState.Loading) {
                Text("Consultar operador")
            }
            when (state) {
                OperatorUiState.Idle -> Text("Sin consulta", style = MaterialTheme.typography.bodySmall)
                OperatorUiState.Loading -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Consultando operador...", style = MaterialTheme.typography.bodySmall)
                }
                is OperatorUiState.Success -> Text(
                    "${state.info.origin}: ${state.info.name} (${state.info.username})",
                    style = MaterialTheme.typography.bodySmall
                )
                is OperatorUiState.Error -> Text(state.message, color = ErrorColor,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterRow(filter: FleetFilter, onFilterChange: (FleetFilter) -> Unit) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = filter == FleetFilter.ALL,
                onClick = { onFilterChange(FleetFilter.ALL) }, label = { Text("Todos") })
            FilterChip(selected = filter == FleetFilter.CRITICAL,
                onClick = { onFilterChange(FleetFilter.CRITICAL) }, label = { Text("Críticos") })
        }
        Text("Crítico: estado ERROR o batería menor a ${RobotRules.MIN_BATTERY}%",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FleetStatusBanner(state: RobotUiState) {
    val lastSync = state.lastSuccessAt?.let { "Última actualización exitosa: ${formatTime(it)}" }
    when (val status = state.fleetStatus) {
        FleetStatus.InitialLoading -> InfoCard(
            title = "Carga inicial",
            body = "Obteniendo la flota por primera vez...",
            color = MaterialTheme.colorScheme.primary
        )
        FleetStatus.EmptyConfirmed -> InfoCard(
            title = "Flota vacía confirmada",
            body = "El servidor informó que no hay robots. ${lastSync.orEmpty()}",
            color = OkColor
        )
        FleetStatus.Content -> lastSync?.let {
            Text(it, style = MaterialTheme.typography.bodySmall)
        }
        is FleetStatus.ErrorNoData -> InfoCard(
            title = "Error sin datos",
            body = "${status.message}. No hay información guardada. Pulsar Actualizar para reintentar.",
            color = ErrorColor
        )
        is FleetStatus.ErrorWithData -> InfoCard(
            title = "Error: mostrando datos guardados",
            body = buildString {
                append(status.message).append(". ")
                append(lastSync ?: "")
                if (state.totalCount == 0) append(". La última flota confirmada estaba vacía.")
            },
            color = WarnColor
        )
    }
}

@Composable
private fun InfoCard(title: String, body: String, color: Color) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.10f))
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = color, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RobotCard(item: RobotItemUi, onRequest: () -> Unit) {
    val robot = item.robot
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                if (robot.isCritical) {
                    AssistChip(onClick = {}, label = { Text("CRÍTICO") },
                        colors = AssistChipDefaults.assistChipColors(labelColor = ErrorColor))
                }
            }
            Text("Sector: ${robot.sector}")
            Text(
                "Estado: ${robot.status.name}",
                color = if (robot.status == RobotStatus.ERROR) ErrorColor else Color.Unspecified
            )
            Text(
                "Batería: ${robot.battery}%",
                color = if (robot.battery < RobotRules.MIN_BATTERY) ErrorColor else Color.Unspecified
            )
            LinearProgressIndicator(
                progress = { (robot.battery / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = if (robot.battery < RobotRules.MIN_BATTERY) ErrorColor else MaterialTheme.colorScheme.primary
            )
            Text("Antigüedad de telemetría: ${item.ageSeconds}s", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onRequest, enabled = item.canRequest, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
            val eligibility = item.eligibility
            if (eligibility is Eligibility.Denied && item.operation !is OperationState.InProgress) {
                Text("No disponible: ${eligibility.message}", color = WarnColor,
                    style = MaterialTheme.typography.bodySmall)
            }
            item.operation?.let { OperationResult(it) }
        }
    }
}

@Composable
private fun OperationResult(state: OperationState) {
    val (text, color) = when (state) {
        is OperationState.InProgress ->
            "Solicitud en curso..." to MaterialTheme.colorScheme.primary
        is OperationState.Accepted ->
            "Aceptada: ${state.detail}. La aceptación no confirma la ejecución física." to OkColor
        is OperationState.Rejected ->
            "Rechazada explícitamente: ${state.detail}" to ErrorColor
        is OperationState.Unknown ->
            "Resultado desconocido (${state.cause}). La solicitud pudo haber llegado; " +
                "no se reenvía automáticamente." to WarnColor
        is OperationState.Blocked ->
            "No enviada: ${state.reason}" to WarnColor
    }
    if (state is OperationState.InProgress) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(text, color = color, style = MaterialTheme.typography.bodySmall)
}
