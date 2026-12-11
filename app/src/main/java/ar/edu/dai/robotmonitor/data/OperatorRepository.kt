package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class OperatorInfo(val origin: String, val name: String, val username: String)

sealed interface OperatorResult {
    data class Success(val info: OperatorInfo) : OperatorResult
    data class Failure(val message: String) : OperatorResult
}

/**
 * Consulta auxiliar del directorio ficticio. El origen se decide por mock_config.json
 * en cada consulta; no hay fallback automático que oculte un error real.
 */
class OperatorRepository(private val client: ApiClient) {

    suspend fun consultar(): OperatorResult {
        val source = try {
            client.operatorSource() // Lee el JSON en Dispatchers.IO.
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return OperatorResult.Failure("Configuración inválida: ${e.message}")
        }
        val origin = if (source == OperatorSource.PUBLIC) "HTTPS público" else "Mock local"
        val api = if (source == OperatorSource.PUBLIC) client.publicOperator else client.mockOperator
        return try {
            val dto = api.consultarOperador()
            OperatorResult.Success(OperatorInfo(origin, dto.name, dto.username))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val cause = when (e) {
                is UnknownHostException -> "sin red"
                is SocketTimeoutException -> "tiempo de espera agotado"
                is HttpException -> "HTTP ${e.code()}"
                else -> e.message ?: e.javaClass.simpleName
            }
            OperatorResult.Failure("$origin: no se pudo consultar el operador ($cause)")
        }
    }
}
