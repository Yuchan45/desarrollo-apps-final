# Plan de implementación — Robot Operations Monitor (Final DAI)

## Estado por etapas

| # | Etapa | Consigna | Estado | Progreso |
|---|---|---|---|---|
| 0 | Preparación del entorno | — | ✅ Hecho | 100% |
| 1 | Modelo de dominio y reglas puras | 3, 4 | ✅ Hecho | 100% |
| 2 | Persistencia Room (reemplazo atómico + metadatos de sincronización) | 2 | ✅ Hecho | 100% |
| 3 | Repositorios (flota, operaciones, operador) | 1, 2 | ✅ Hecho | 100% |
| 4 | ViewModel + UiState con StateFlow | 1, 2, 3, 4 | ✅ Hecho | 100% |
| 5 | UI Compose desacoplada | 1, 2, 3, 4 | ✅ Hecho | 100% |
| 6 | Pruebas manuales en el celular | todas | ✅ Hecho | 100% |
| 7 | Cierre: limpieza, README de solución y preparación de la defensa | — | ⬜ Pendiente | 0% |

Referencias: ⬜ Pendiente · 🟡 En curso · ✅ Hecho · ⚠️ Bloqueado

---

## Etapas

### Etapa 0 — Preparación del entorno ✅
- [x] `./gradlew assembleDebug` compila con JDK 17 (Gradle 8.7, AGP 8.5.2).
- [x] `local.properties` presente; SDK 34 instalado.
- [x] Celular Samsung detectado por `adb devices`.
- [x] Agregar `.gitignore` (`.gradle/`, `build/`, `local.properties`, `.idea/`, `*.iml`).

### Etapa 1 — Modelo de dominio y reglas puras ✅
Paquete `domain/`. Todo como funciones puras con el reloj inyectado (`now: Long`), para que la regla sea la misma en el botón y en el ViewModel.
- `Robot` (modelo de dominio, independiente de DTO y Entity) y `RobotStatus` (IDLE, WORKING, ERROR).
- `Robot.isCritical`: `status == ERROR || battery < 20` (estrictamente menor).
- `FleetFilter { ALL, CRITICAL }`.
- `OperationEligibility.check(robot, now, inFlight): Eligibility` → `Allowed` o `Denied(motivos)`, con motivos:
  - no está IDLE (indicar estado actual),
  - batería < 20%,
  - telemetría con más de 30 s (`now - updatedAt > 30_000`),
  - solicitud en curso para ese robot.
- `OperationState { InProgress, Accepted(detail), Rejected(detail), Unknown(causa) }`.
- Textos: "Aceptada" nunca debe decir "completada" (la aceptación no demuestra ejecución física).

### Etapa 2 — Persistencia Room ✅
Archivo `local/RobotDatabase.kt` (modificar lo necesario).
- Agregar `FleetSyncEntity(id = 0, lastSuccessAt: Long)` para distinguir **nunca sincronizado** de **flota vacía confirmada** (una tabla vacía sola no alcanza).
- DAO: `@Transaction suspend fun reemplazarFlota(robots, syncAt)` = `eliminarTodos()` + `insertarTodos()` + upsert de `FleetSyncEntity`, en una sola transacción (atomicidad).
- DAO: `fun observarSync(): Flow<FleetSyncEntity?>`.
- Subir `version = 2` con `fallbackToDestructiveMigration()` (la base nunca se usó en producción).
- Mappers `RobotDto → RobotEntity → Robot`.
- Room sobrevive naturalmente a la muerte del proceso; un error HTTP **no** toca la tabla.

### Etapa 3 — Repositorios ✅
Paquete `data/`.
- `RobotRepository`
  - `observarFlota(): Flow<FleetSnapshot>` (robots + `lastSuccessAt?`) desde Room (fuente única de verdad).
  - `suspend fun refrescar(): Result<Unit>` → GET `/robots`; si OK → `reemplazarFlota` (lista vacía válida ⇒ flota vacía); si falla → devuelve error sin borrar nada.
  - `suspend fun solicitarOperacion(id): OperationOutcome` → `Accepted`/`Rejected` según `accepted`; `IOException`/timeout/HTTP 5xx → `Unknown` (no se sabe si llegó).
  - `suspend fun robotActual(id): Robot?` para revalidar con datos frescos de Room.
- `OperatorRepository`: lee `operatorSource` en `Dispatchers.IO`, elige `publicOperator` o `mockOperator`, devuelve `OperatorInfo(origen, nombre, usuario)`. Sin fallback automático.
- `AppContainer` (en una clase `RobotApp : Application`, registrada en el Manifest) con `MockSettings`, `ApiClient`, `RobotDatabase` y los repos como singletons. **No se modifica `mock/`.**

### Etapa 4 — ViewModel + UiState ✅
Paquete `ui/`. `RobotViewModel(repo, operatorRepo, savedStateHandle)` creado con `viewModelFactory { initializer { … } }` y `by viewModels()`.
- **Carga inicial controlada:** `init { refrescar() }` (una sola vez por ViewModel, no se repite al rotar ni al recomponer). Ignorar `refrescar()` si ya hay un Job activo.
- **Filtro y búsqueda:** `SavedStateHandle.getStateFlow("filter", ALL)` y `("search", "")` → sobreviven rotación (y muerte del proceso).
- **Reloj:** `ticker` de 1 s (`flow { while(true) { emit(now); delay(1000) } }`) para que la antigüedad y la habilitación se actualicen solas.
- **Estado de carga:** `MutableStateFlow<FetchState>` (`Idle`, `Loading`, `Failed(mensaje)`).
- **Operaciones:** `MutableStateFlow<Map<String, OperationState>>` solo en memoria (no se persiste, no se reenvía).
- **`uiState: StateFlow<RobotUiState>`** = `combine(flota, filtro, búsqueda, fetchState, operaciones, reloj)` → `stateIn(viewModelScope, WhileSubscribed(5000), …)`. Calcula:
  - `FleetStatus`: `InitialLoading` (sin sync y cargando) · `EmptyConfirmed` (sync existe y lista vacía) · `ErrorNoData` (sin sync y falló) · `ErrorWithData(últimaSync)` (falló pero hay datos guardados) · `Content`.
  - lista visible = búsqueda ∧ filtro (crítico).
  - por robot: `eligibility` + `operationState`.
- **`solicitarOperacion(id)`** (validación fuera del botón):
  1. Si el mapa ya tiene `InProgress` para `id` → ignorar (anti-duplicado; se ejecuta en Main, chequeo + marca son atómicos con `update`).
  2. Obtener el robot actual de Room y `OperationEligibility.check(robot, System.currentTimeMillis(), inFlight)`; si `Denied` → guardar mensaje con el motivo y no enviar.
  3. Marcar `InProgress`, lanzar en `viewModelScope` (sobrevive rotación y segundo plano), guardar `Accepted/Rejected/Unknown`.
  - Nunca reintentar automáticamente.
- **Operador:** `OperatorUiState` (`Idle`, `Loading`, `Success`, `Error`) + `consultarOperador()` con guarda anti-duplicado.

### Etapa 5 — UI Compose ✅
- `MainActivity`: solo `val vm: RobotViewModel by viewModels { RobotViewModel.Factory }` + `setContent { RobotScreen(vm) }`.
- `RobotScreen(state, onRefresh, onFilterChange, onSearchChange, onOperation, onOperator)` **sin** Retrofit/Room/scope de red; recolecta con `collectAsStateWithLifecycle()`. Sin `LaunchedEffect` de carga.
- Componentes: tarjeta operador, buscador, `SegmentedButton`/`FilterChip` "Todos / Críticos", botón Actualizar + banner de estado (cargando, vacía confirmada, error sin datos, error con datos + hora de última sincronización), lista con estado, batería, antigüedad, marca de crítico, botón "Solicitar operación" habilitado según `eligibility`, motivo de bloqueo y resultado de la última solicitud (en curso / aceptada — no implica ejecución / rechazada / resultado desconocido).

### Etapa 6 — Pruebas manuales en el celular ✅
Ver sección siguiente. Registrar resultado de cada caso (OK/Falla).

### Etapa 7 — Cierre
- `.gitignore`, build limpio y `assembleRelease` (minificado: verificar reglas ProGuard para Gson/Retrofit/Room).
- Sección "Solución" en README: arquitectura, diagrama de capas, decisiones (metadatos de sync, `Unknown` sin reintento, `SavedStateHandle`), limitaciones declaradas.
- Opcional: tests unitarios JVM de `isCritical` y `OperationEligibility` (requiere agregar `testImplementation("junit:junit:4.13.2")`; consultar si se permite).

---

## Pruebas manuales en el celular

### Preparación
```powershell
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p ar.edu.dai.robotmonitor -c android.intent.category.LAUNCHER 1
# Ver consultas al mock (GET/POST numerados) en otra terminal:
adb logcat -s RobotMock
# Cambiar de escenario sin recompilar (requiere build Debug):
.\cambiar-mock.ps1 escenarios\normal.json
```
Activar la rotación automática en el celular. Tras cambiar el escenario, pulsar **Actualizar** (el mock lee la config en cada consulta).

### Casos

| # | Escenario / acción | Resultado esperado | Consigna | Estado |
|---|---|---|---|---|
| T1 | Instalación limpia (`adb shell pm clear ar.edu.dai.robotmonitor`), `normal.json`, abrir | Indicador de carga inicial → 3 robots. logcat: **un** `GET /robots #1` | 1, 2 | ✅ |
| T2 | Rotar varias veces / esperar en pantalla | No aparecen nuevos GET en logcat; datos se mantienen | 1 | ✅ |
| T3 | `normal.json`, filtro **Críticos** (búsqueda vacía) | Solo R02 (15%) y R03 (ERROR) | 3 | ✅ |
| T4 | Con filtro Críticos activo, rotar | Sigue en Críticos | 3 | ✅ |
| T5 | Con Críticos activo: `low_battery.json` → Actualizar | Aparece R01 (10%) sin tocar el filtro | 3 | ✅ |
| T6 | `recovered.json` → Actualizar | R03 sale de críticos (IDLE 80%); R01 y R02 siguen | 3 | ✅ |
| T7 | `threshold.json` → Actualizar, filtro Todos | R02 con 20%: no es crítico y **sí** puede solicitar | 3, 4 | ✅ |
| T8 | `normal.json`: revisar R02 y R03 | Botón deshabilitado con motivo (batería < 20% / estado ERROR) | 4 | ✅ |
| T9 | `working.json` → Actualizar | R01 bloqueado: "estado WORKING, se requiere IDLE" | 4 | ✅ |
| T10 | `stale.json` → Actualizar | Todos bloqueados por telemetría > 30 s | 4 | ✅ |
| T11 | `normal.json` → Actualizar y esperar ~30 s sin actualizar | El botón de R01 se deshabilita solo por antigüedad | 4 | ✅ |
| T12 | `normal.json`, R01 → Solicitar | "En curso" (botón deshabilitado ~1,8 s) → "Aceptada (no confirma ejecución física)" | 4 | ✅ |
| T13 | Tocar Solicitar de R01 varias veces rápido | logcat: un solo `POST /robots/R01/operations` | 4 | ✅ |
| T14 | `operation_rejected.json`, R01 → Solicitar | "Rechazada explícitamente" + detalle del gateway | 4 | ✅ |
| T15 | `operation_timeout.json`, R01 → Solicitar | "Resultado desconocido (falla de comunicación)" | 4 | ✅ |
| T16 | Solicitar y rotar durante "En curso" | Un solo POST; el resultado aparece tras rotar | 4 | ✅ |
| T17 | Tras T15: `normal.json` → Actualizar | No se reenvía el POST (logcat), el resultado desconocido sigue visible | 4 | ✅ |
| T18 | Solicitar, pulsar Home, volver a los 5 s | Resultado final visible | 4 | ✅ |
| T19 | Con datos: `http_error.json` → Actualizar | Robots siguen visibles + banner "error, mostrando datos guardados de HH:MM:SS" | 2 | ✅ |
| T20 | Con datos: `timeout.json` → Actualizar | Igual que T19 | 2 | ✅ |
| T21 | `empty.json` → Actualizar | "Flota vacía confirmada" (lista vacía, sin error) | 2 | ✅ |
| T22 | `pm clear` → `cambiar-mock.ps1 escenarios\http_error.json` → abrir | "Error sin datos" (distinto de flota vacía y de carga) | 2 | ✅ |
| T23 | `normal.json` → Actualizar → `http_error.json` → Home → `adb shell am kill ar.edu.dai.robotmonitor` → abrir | Robots de Room visibles + banner de error de la nueva consulta | 2 | ✅ |
| T24 | Igual que T23 con `empty.json` previo | Tras reabrir con error: vacía confirmada + error (no "error sin datos") | 2 | ✅ |
| T25 | Filtro Críticos → Home → `am kill` → abrir | Filtro conservado (SavedStateHandle) | 3 | ✅ |
| T26 | Opciones de desarrollador → "No conservar actividades": Solicitar → Home → volver | Si el proceso sigue vivo, resultado visible; sin reenvío | 4 | ✅ |
| T27 | `normal.json` (PUBLIC, con Internet) → Consultar operador | "HTTPS público: Leanne Graham (Bret)" | 1 | ✅ |
| T28 | Modo avión → Consultar operador | Mensaje de error (≤ 8 s), sin fallback al mock | 1 | ✅ |
| T29 | `operator_mock.json` → Consultar operador (modo avión) | "Mock local: Operador de laboratorio (demo)" | 1 | ✅ |
| T30 | Búsqueda "nex" / "R03" con filtro Todos | Filtra por nombre o ID; combina con el filtro Críticos | 3 | ✅ |
| T31 | `custom.json` (editar valores, p. ej. batería 19 / ageSeconds 31) | Reglas aplicadas sobre datos arbitrarios | 3, 4 | ✅ |
