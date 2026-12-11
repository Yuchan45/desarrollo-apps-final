package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.domain.Robot
import ar.edu.dai.robotmonitor.local.RobotDao
import ar.edu.dai.robotmonitor.remote.RobotApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import retrofit2.HttpException
import java.io.IOException
import java.net.SocketTimeoutException

/** Lo que hay guardado localmente. [lastSuccessAt] null = nunca hubo una consulta exitosa. */
data class FleetSnapshot(val robots: List<Robot>, val lastSuccessAt: Long?) {
    val hasSynced: Boolean get() = lastSuccessAt != null
}

sealed interface RefreshResult {
    data object Success : RefreshResult
    data class Failure(val message: String) : RefreshResult
}

sealed interface OperationOutcome {
    data class Accepted(val detail: String) : OperationOutcome
    data class Rejected(val detail: String) : OperationOutcome
    /** No hubo respuesta interpretable: la solicitud pudo o no haber llegado. */
    data class Unknown(val cause: String) : OperationOutcome
}

/**
 * Room es la única fuente de verdad de la flota: la red solo escribe en Room
 * y la UI solo observa Room (vía ViewModel).
 */
class RobotRepository(
    private val api: RobotApi,
    private val dao: RobotDao,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /**
     * Cada reemplazo escribe fleet_sync, así que su invalidación dispara una relectura
     * consistente (robots + sync en la misma transacción).
     */
    fun observarFlota(): Flow<FleetSnapshot> = dao.observarSync()
        .map { dao.leerSnapshot() }
        .map { row -> FleetSnapshot(row.robots.map { it.toDomain() }, row.sync?.lastSuccessAt) }
        .distinctUntilChanged()

    suspend fun robotActual(id: String): Robot? = dao.obtener(id)?.toDomain()

    /**
     * GET de la representación completa. Éxito ⇒ reemplazo atómico (lista vacía = flota vacía).
     * Falla ⇒ no se toca Room: se conserva la última información válida.
     */
    suspend fun refrescar(): RefreshResult = try {
        val dtos = api.obtenerRobots()
        val entities = dtos.map { it.toEntity() }
        if (entities.map { it.id }.toSet().size != entities.size) {
            throw InvalidPayloadException("IDs duplicados en la respuesta")
        }
        dao.reemplazarFlota(entities, syncAt = clock())
        RefreshResult.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RefreshResult.Failure(describir(e))
    }

    /** Un único intento; nunca se reintenta automáticamente. */
    suspend fun solicitarOperacion(id: String): OperationOutcome = try {
        val reply = api.solicitarOperacion(id)
        val rawDetail: String? = reply.detail // Gson puede dejarlo en null si falta en el JSON.
        val detail = rawDetail.orEmpty()
        if (reply.accepted) OperationOutcome.Accepted(detail) else OperationOutcome.Rejected(detail)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Timeout, corte o error HTTP: no hay rechazo explícito, el resultado es desconocido.
        OperationOutcome.Unknown(describir(e))
    }

    private fun describir(e: Exception): String = when (e) {
        is HttpException -> "Error HTTP ${e.code()}"
        is SocketTimeoutException -> "Tiempo de espera agotado"
        is InvalidPayloadException -> "Respuesta inválida: ${e.message}"
        is IOException -> e.message?.takeIf { it.isNotBlank() } ?: "Falla de comunicación"
        else -> "Error inesperado: ${e.javaClass.simpleName}"
    }
}
