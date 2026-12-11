# Guía de prueba manual y resumen para la defensa

## Preparación

```powershell
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s RobotMock                      # en otra terminal: numera cada GET/POST al mock
.\cambiar-mock.ps1 escenarios\normal.json    # cambia el escenario sin recompilar
```

Después de cambiar el escenario, pulsar **Actualizar** (el mock lee la configuración en cada consulta).

---

## A. Guía de prueba por funcionalidad

### 1. Carga inicial y consulta manual
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 1.1 | `adb shell pm clear ar.edu.dai.robotmonitor`, escenario `normal`, abrir la app | Tarjeta "Carga inicial" con barra de progreso y luego 3 robots | `RobotViewModel.init { refrescar() }`: la carga se dispara una sola vez al crear el ViewModel, no en Compose. Sin sincronización previa en Room + consulta en curso ⇒ `FleetStatus.InitialLoading` |
| 1.2 | Rotar varias veces | Los datos siguen; logcat no muestra nuevos `GET /robots` | El ViewModel sobrevive a la rotación, así que `init` no se repite; la UI no tiene `LaunchedEffect` de carga |
| 1.3 | Tocar **Actualizar** varias veces seguidas | Botón deshabilitado mientras carga; un GET por consulta | `refrescar()` ignora la acción si `refreshJob` sigue activo |

### 2. Persistencia y estados de la flota
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 2.1 | Con datos cargados: escenario `http_error` → Actualizar | Los robots **siguen**; aviso "Error: mostrando datos guardados — Error HTTP 503. Última actualización exitosa: HH:MM:SS" | Ante un fallo, `RobotRepository.refrescar()` no toca Room y devuelve `Failure` ⇒ `FleetStatus.ErrorWithData` |
| 2.2 | Escenario `timeout` → Actualizar | Igual que 2.1, con "Tiempo de espera agotado" | Misma lógica; el mensaje sale de `describir(e)` |
| 2.3 | Escenario `empty` → Actualizar | "Flota vacía confirmada — el servidor informó que no hay robots" | Un 200 con `[]` reemplaza la flota por una vacía y guarda la fecha en `fleet_sync` ⇒ `EmptyConfirmed` |
| 2.4 | Después de 2.3: escenario `http_error` → Actualizar | Error + "La última flota confirmada estaba vacía" | Hay sincronización previa (aunque vacía) ⇒ error **con** datos, no "sin datos" |
| 2.5 | `pm clear`, escenario `http_error`, abrir | "Error sin datos — no hay información guardada" | Sin fila en `fleet_sync` y la consulta falló ⇒ `ErrorNoData` |
| 2.6 | Escenario `normal` → Actualizar; escenario `http_error`; Home; `adb shell am kill ar.edu.dai.robotmonitor`; reabrir | Proceso nuevo, robots visibles desde Room + aviso de error | Room persiste en disco; la UI observa Room (`observarFlota()`), no la respuesta HTTP |

### 3. Filtro de robots críticos
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 3.1 | Escenario `normal`, búsqueda vacía, chip **Críticos** | Solo R02 (15%) y R03 (ERROR); marca "CRÍTICO" | `Robot.isCritical = status == ERROR \|\| battery < 20`; `applyFilter()` |
| 3.2 | Rotar | Sigue en Críticos | El filtro vive en `SavedStateHandle` |
| 3.3 | Con Críticos activo: escenario `low_battery` → Actualizar | Aparece R01 (10%) sin tocar el filtro | `uiState` combina el flow de Room con el del filtro: cualquier cambio de cualquiera de los dos recalcula la lista |
| 3.4 | Escenario `recovered` → Actualizar | R03 sale (IDLE, 80%) | Misma reactividad |
| 3.5 | Escenario `threshold` → Actualizar | R02 con 20% **no** es crítico (límite estricto `< 20`) | Regla en `Robot.isCritical` |
| 3.6 | Críticos activo, Home, `am kill`, reabrir | El filtro sigue en Críticos | `SavedStateHandle` también se restaura tras la muerte del proceso |
| 3.7 | Escribir "nex" o "R03" en el buscador | Filtra por nombre o ID, combinado con el chip | `Robot.matches(query)` dentro de `applyFilter()` |

### 4. Validación de solicitudes
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 4.1 | Escenario `normal` → Actualizar; mirar R02 y R03 | Botón deshabilitado: "Batería 15%: se requiere al menos 20%" / "Estado ERROR: se requiere IDLE" | `OperationPolicy.check()` devuelve `Denied(motivos)` |
| 4.2 | Escenario `working` → Actualizar | R01: "Estado WORKING: se requiere IDLE" | Misma regla |
| 4.3 | Escenario `stale` → Actualizar | Todos bloqueados: "Telemetría de 60s: máximo 30s" | Antigüedad = `now - updatedAt > 30 000 ms` |
| 4.4 | Escenario `normal` → Actualizar y esperar ~30 s sin tocar | El contador de antigüedad sube y el botón de R01 se deshabilita solo | Reloj de 1 s (`ticker`) dentro del `combine` del ViewModel |
| 4.5 | Escenario `threshold` → Actualizar | R02 (20%) **sí** puede solicitar | Regla `battery >= 20` |

### 5. Solicitudes y su resultado
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 5.1 | Escenario `normal` → Actualizar → R01 **Solicitar** | "Solicitud en curso…" (~1,8 s), luego "Aceptada… La aceptación no confirma la ejecución física" | `OperationState.InProgress` → `Accepted` |
| 5.2 | Tocar Solicitar 3 veces rápido | logcat: **un solo** `POST /robots/R01/operations` | Conjunto `enVuelo` marcado de forma síncrona antes de la primera suspensión |
| 5.3 | Escenario `operation_rejected` → Solicitar | "Rechazada explícitamente: …" | `reply.accepted == false` ⇒ `Rejected` |
| 5.4 | Escenario `operation_timeout` → Solicitar | "Resultado desconocido (Tiempo de espera agotado)… no se reenvía automáticamente" | Excepción en el POST ⇒ `Unknown`, nunca "rechazada" |
| 5.5 | Solicitar y rotar mientras está en curso | Un solo POST; el resultado aparece tras rotar | La coroutine corre en `viewModelScope`, que sobrevive a la rotación |
| 5.6 | Después de 5.4: escenario `normal` → Actualizar varias veces | Ningún POST nuevo en logcat | No hay reintentos: un único intento por toque |
| 5.7 | Solicitar → Home → volver a los 5 s | Resultado final visible | El estado de la operación vive en el ViewModel, que sigue vivo en segundo plano |

### 6. Consulta de operador
| Paso | Qué hacer | Qué se ve | Cómo se logra |
|---|---|---|---|
| 6.1 | Con Internet, escenario `normal` → **Consultar operador** | "HTTPS público: Leanne Graham (Bret)" | `OperatorRepository` lee `operatorSource` y usa `publicOperator` |
| 6.2 | Modo avión → Consultar operador | "HTTPS público: no se pudo consultar el operador (sin red)" en ≤ 8 s | Sin fallback automático; el timeout total lo fija `ApiClient` |
| 6.3 | Escenario `operator_mock` → Consultar operador (funciona en modo avión) | "Mock local: Operador de laboratorio (demo)" | Mismo contrato `OperatorApi`, cliente `mockOperator` |

---

## B. Funcionalidades de la consigna y cómo se resolvieron

### 1. Arquitectura MVVM + Repository
**Qué pide:** que la UI solo observe estado y envíe acciones, sin tocar Retrofit ni Room.

**Cómo se hizo:**
```
RobotScreen (Compose) ──acciones──▶ RobotViewModel ──▶ RobotRepository ──▶ RobotApi (Retrofit + mock)
        ▲                                │                    └──────────▶ RobotDao (Room)
        └──── StateFlow<RobotUiState> ◀──┘             OperatorRepository ──▶ OperatorApi
```
- `RobotScreen` recibe un `RobotUiState` y callbacks; `RobotRoute` lo recolecta con `collectAsStateWithLifecycle()`.
- `MainActivity` solo obtiene el ViewModel (`by viewModels { Factory }`) y arma la UI.
- `AppContainer` crea una sola instancia de cada dependencia.

**Ejemplo:** el operador toca "Actualizar" → `vm.refrescar()` → el repositorio consulta y escribe en Room → Room emite → el ViewModel recalcula `uiState` → la pantalla se redibuja. La UI nunca ve la respuesta HTTP.

### 2. Persistencia local y manejo de fallos
**Qué pide:** Room como fuente observable; un reemplazo atómico; un error no borra datos; cuatro estados distinguibles; datos que sobreviven a la muerte del proceso.

**Cómo se hizo:**
- `reemplazarFlota()` con `@Transaction`: borra, inserta y guarda la fecha en `fleet_sync` en una única transacción.
- Si la consulta falla, Room no se toca.
- La tabla `fleet_sync` distingue "nunca sincronizó" de "flota vacía confirmada".
- `FleetStatus`: `InitialLoading`, `EmptyConfirmed`, `ErrorNoData`, `ErrorWithData`, `Content`.

**Ejemplo:** el supervisor ve R01, R02 y R03. Se cae el gateway (503) → los tres siguen en pantalla con el aviso "mostrando datos guardados de las 19:38". Si el celular mata la app y al reabrirla el gateway sigue caído, los tres robots siguen ahí. En cambio, si el servidor responde `[]`, la flota realmente quedó vacía y se muestra "Flota vacía confirmada".

### 3. Filtro reactivo de críticos
**Qué pide:** alternar Todos / Críticos (ERROR o batería < 20%), con actualización ante cambios de filtro o de datos, y conservación al rotar.

**Cómo se hizo:**
- `Robot.isCritical`.
- El filtro va en `SavedStateHandle`.
- `combine(flota de Room, filtro, búsqueda, …)` recalcula la lista ante cualquier cambio.

**Ejemplo:** con "Críticos" activo se ven R02 (15%) y R03 (ERROR). Llega telemetría donde R01 bajó al 10% → R01 aparece solo, sin tocar nada. R02 al 20% exacto no es crítico.

### 4. Validación de solicitudes y feedback
**Qué pide:** cuatro condiciones simultáneas; validación también fuera del botón; sin duplicados; motivo visible; cuatro resultados distinguibles; sin reenvíos automáticos; resultado disponible al volver de segundo plano.

**Cómo se hizo:**
- `OperationPolicy.check(robot, now, inFlight)` es la regla única. La usa el botón (habilitado + motivo) y también `solicitarOperacion()`, que antes de enviar vuelve a leer el robot de Room y valida con la hora actual.
- Duplicados: el conjunto `enVuelo` se marca de forma síncrona en el hilo principal.
- `OperationState`: `InProgress`, `Accepted`, `Rejected`, `Unknown`, `Blocked`.
- Un único intento por toque y nunca un reintento. El resultado vive en el ViewModel.

**Ejemplos:**
- R01 está IDLE con 65% y telemetría de 5 s → se puede solicitar. A los 31 s sin actualizar, el botón se deshabilita solo: "Telemetría de 31s: máximo 30s".
- El operador toca tres veces seguidas → sale un solo POST.
- El gateway no responde (timeout) → "Resultado desconocido": la orden pudo haber llegado, así que no se reenvía, porque reenviar podría duplicar una operación física.
- "Aceptada" aclara que eso no confirma que el robot la haya ejecutado.

---

## Limitaciones declaradas
- Las solicitudes operativas no se persisten a través de la muerte del proceso (la consigna no lo exige). Si se persistieran, una solicitud "en curso" debería restaurarse como "desconocida", nunca reenviarse.
- La validación existe solo del lado del cliente. En un sistema real, el servidor debe revalidar y usar claves de idempotencia para descartar duplicados.
- El GET público del operador requiere red; sin conexión se usa `operatorSource: MOCK`.
