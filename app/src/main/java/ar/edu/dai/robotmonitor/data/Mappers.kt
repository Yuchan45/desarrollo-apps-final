package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.domain.Robot
import ar.edu.dai.robotmonitor.domain.RobotStatus
import ar.edu.dai.robotmonitor.local.RobotEntity
import ar.edu.dai.robotmonitor.remote.RobotDto
import java.io.IOException

/** Respuesta con forma inválida: se trata como error de comunicación y no reemplaza Room. */
class InvalidPayloadException(message: String) : IOException(message)

/**
 * Gson puede dejar en null campos declarados no-null si faltan en el JSON;
 * se valida explícitamente antes de persistir.
 */
@Suppress("SENSELESS_COMPARISON")
fun RobotDto.toEntity(): RobotEntity {
    if (id == null || id.isBlank()) throw InvalidPayloadException("Robot sin ID")
    if (name == null || sector == null || status == null) throw InvalidPayloadException("Robot $id incompleto")
    if (battery !in 0..100) throw InvalidPayloadException("Batería inválida en $id")
    return RobotEntity(id, name, sector, battery, status, updatedAt)
}

fun RobotEntity.toDomain() = Robot(
    id = id, name = name, sector = sector, battery = battery,
    status = RobotStatus.from(status), updatedAt = updatedAt
)
