package ar.edu.dai.robotmonitor.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "robots")
data class RobotEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long
)

/**
 * Fila única que registra la última consulta HTTP exitosa. Permite distinguir
 * "nunca se sincronizó" (sin fila) de "flota vacía confirmada" (fila + tabla robots vacía).
 */
@Entity(tableName = "fleet_sync")
data class FleetSyncEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val lastSuccessAt: Long
) {
    companion object { const val SINGLETON_ID = 0 }
}

data class FleetSnapshotRow(val robots: List<RobotEntity>, val sync: FleetSyncEntity?)

@Dao
abstract class RobotDao {
    @Query("SELECT * FROM robots ORDER BY id")
    abstract fun observarTodos(): Flow<List<RobotEntity>>

    @Query("SELECT * FROM robots WHERE id = :id")
    abstract suspend fun obtener(id: String): RobotEntity?

    @Query("SELECT * FROM fleet_sync WHERE id = ${FleetSyncEntity.SINGLETON_ID}")
    abstract fun observarSync(): Flow<FleetSyncEntity?>

    @Query("SELECT * FROM robots ORDER BY id")
    protected abstract suspend fun obtenerTodos(): List<RobotEntity>

    @Query("SELECT * FROM fleet_sync WHERE id = ${FleetSyncEntity.SINGLETON_ID}")
    protected abstract suspend fun obtenerSync(): FleetSyncEntity?

    /** Lee robots y sincronización en la misma transacción: nunca mezcla dos reemplazos distintos. */
    @Transaction
    open suspend fun leerSnapshot(): FleetSnapshotRow = FleetSnapshotRow(obtenerTodos(), obtenerSync())

    @Query("DELETE FROM robots")
    protected abstract suspend fun eliminarTodos()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertarTodos(robots: List<RobotEntity>)

    @Upsert
    protected abstract suspend fun guardarSync(sync: FleetSyncEntity)

    /**
     * Reemplaza la flota completa y registra la sincronización en una única transacción:
     * los observadores nunca ven un estado intermedio (tabla vacía a mitad del reemplazo)
     * y, si algo falla (p. ej. IDs duplicados), se revierte todo y se conservan los datos previos.
     */
    @Transaction
    open suspend fun reemplazarFlota(robots: List<RobotEntity>, syncAt: Long) {
        eliminarTodos()
        if (robots.isNotEmpty()) insertarTodos(robots)
        guardarSync(FleetSyncEntity(lastSuccessAt = syncAt))
    }
}

@Database(entities = [RobotEntity::class, FleetSyncEntity::class], version = 2, exportSchema = false)
abstract class RobotDatabase : RoomDatabase() {
    abstract fun robotDao(): RobotDao

    companion object {
        @Volatile private var instance: RobotDatabase? = null
        fun get(context: Context): RobotDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext,
                RobotDatabase::class.java, "robots.db")
                // La versión 1 nunca se integró ni guardó datos: no hay nada que migrar.
                .fallbackToDestructiveMigration()
                .build().also { instance = it }
        }
    }
}
