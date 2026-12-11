package ar.edu.dai.robotmonitor

import android.app.Application
import ar.edu.dai.robotmonitor.data.OperatorRepository
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.remote.ApiClient

/** Contenedor de dependencias manual: una sola instancia por proceso. */
class AppContainer(app: Application) {
    private val apiClient = ApiClient(MockSettings(app))
    private val database = RobotDatabase.get(app)

    val robotRepository = RobotRepository(apiClient.api, database.robotDao())
    val operatorRepository = OperatorRepository(apiClient)
}

class RobotApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }
}
