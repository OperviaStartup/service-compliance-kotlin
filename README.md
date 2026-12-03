# Service Compliance Android

Aplicación nativa Android para el trabajo de campo de Service Compliance. El operario consulta las obligaciones asignadas, registra su ejecución y adjunta las evidencias exigidas. El dominio del producto se describe en el [Project Report](https://github.com/OperviaStartup/service-compliance-project-report); los contratos de API pertenecen al [Service Compliance API](https://github.com/OperviaStartup/serviceComplianceAPI).

## Stack

| Componente | Tecnología |
|:--|:--|
| Lenguaje | Kotlin 2.2.10 |
| Plataforma | Android; `minSdk` 30, `compileSdk` y `targetSdk` 37 |
| UI | Jetpack Compose y Material 3 |
| Navegación y estado | Navigation Compose, ViewModel, StateFlow y Lifecycle Compose |
| Red | Retrofit 2, OkHttp y Gson |
| Persistencia local | Preferences DataStore para caché y borradores; Room/SQLite para la cola pendiente |
| Generación de acceso a SQLite | Room 2.8.5 y KSP 2.3.12 |
| Sincronización persistente | WorkManager 2.12.0, red conectada y trabajo único por cuenta |
| Lectura QR | ZXing Android Embedded 4.3.0 mediante ScanContract |
| Construcción | Gradle Wrapper y Android Gradle Plugin 9.4.1 |

## Arquitectura

El código móvil organiza los bounded contexts dentro de `features`:

- `features/iam`: inicio de sesión, restauración de sesión y cierre de sesión.
- `features/operations`: obligaciones, ejecución, fotografía con cámara, impedimentos, historial del servidor, centro de sincronización, bandeja de avisos y atención de acciones correctivas.
- `core/network` y `core/session`: cliente HTTP, encabezado de autorización y almacenamiento cifrado de sesión.

La cola vive en `features/operations/data/offline`, con una interfaz en `domain/repository` y modelos sin anotaciones Room en `domain/model`. `AppContainer.offlineOperationStore` prepara el almacenamiento cuando se solicita por primera vez. Room usa una base privada independiente, `operator-offline-queue.db`; DataStore conserva sus datos existentes. La configuración sigue las guías de [Room](https://developer.android.com/jetpack/androidx/releases/room) y [KSP](https://kotlinlang.org/docs/ksp-quickstart.html).

Las pantallas de operaciones solo están disponibles para cuentas cuyo rol es `OPERATOR`. El rol y el acceso a los recursos también deben ser validados por el backend.

## Funcionalidad disponible y límites actuales

- Inicio presenta el trabajo de hoy y las actividades vigentes en curso. En Trabajo, los filtros separan pendientes vigentes, vencidas y completadas, con contadores independientes. Las vencidas llevan una etiqueta visible y conservan el acceso a su detalle. El plazo también se comprueba sobre las fechas guardadas al consultar una copia local; una actividad ya enviada no se reclasifica como vencida.
- El operario consulta sus obligaciones asignadas. Las obligaciones configuradas usan el inicio real, recuperación del avance, marcado de pasos con `expectedVersion` y envío por el contrato de ejecución. El servidor determina el resultado final; el operario no selecciona un estado para estas obligaciones. Las obligaciones antiguas sin `startsAt` conservan el envío anterior.
- Con conexión y sin operaciones locales pendientes, el botón de inicio y las casillas conservan el recorrido confirmado por la API. Si falta conexión y el detalle ya está descargado, el inicio y los pasos se guardan primero en la cola Room y después se muestran como avance local pendiente. Al regresar o reiniciar se reconstruye la misma proyección, sin crear otro inicio ni inventar un ID de ejecución del servidor.
- La versión y el avance confirmados permanecen en DataStore; los cambios locales se proyectan por separado desde la cola. Marcar y desmarcar genera operaciones ordenadas con versiones previstas y dependencias. Repetir el valor de un paso no agrega una operación. Las escrituras simultáneas del inicio o los pasos se serializan en una transacción Room. Solo las ejecuciones aceptadas por la API se guardan como registros confirmados; el avance local no completa la obligación ni alimenta Historial.
- Las nuevas claves de inicio usan `offline-UUID`, igual que el contrato batch, y se conservan en DataStore. Así, una respuesta online perdida puede recuperarse posteriormente con el mismo inicio en la cola. Las claves anteriores se conservan; si todavía no se pudo confirmar un inicio con una clave antigua, se exige recuperarlo online antes de crear trabajo local.
- El detalle se consulta por el ID seleccionado mediante `GET /api/v1/obligations/{id}` y muestra el inicio programado, los pasos y los requisitos fotográficos devueltos por la API. Conserva obligaciones antiguas con `startsAt: null` y colecciones vacías, sin inventar instrucciones ni cantidades. El detalle también descarga `evidenceRequirements` con tipos, cantidades y restricciones antes de iniciar. Si un servidor anterior omite ese campo, se conserva como desconocido y no se inventan requisitos.
- La caché de obligaciones y ejecuciones confirmadas se guarda localmente por cuenta para Inicio, Trabajo y el centro de sincronización. Historial consulta el servidor y puede recuperarse al iniciar sesión desde otro dispositivo.
- Al consultar el detalle con conexión se guarda una copia por cuenta y obligación: instrucciones, fechas, pasos, requisitos fotográficos y, cuando existe ejecución, su versión, avance, impedimentos y requisitos PHOTO/QR_CODE/LOCATION/SIGNATURE con cantidades y restricciones. Se conserva la fecha de la consulta. La copia sobrevive al cierre de la app; no descarga los bytes de fotografías ni firmas ya registradas.
- Si una consulta falla por pérdida de conexión, al reiniciar se puede abrir «Obligaciones guardadas» y continuar el inicio o los pasos descargados. Una actividad que solo está en el listado no se considera descargada: debe haberse consultado su detalle antes. Una obligación antigua sin `startsAt`, una ventana aún no iniciada o vencida, o una solicitud incierta de envío/impedimento impiden registrar trabajo local. Los requisitos configurables se descargan con el detalle o la ejecución; no se inventan al iniciar offline.
- Las respuestas 401/403/404 retiran el detalle local de la consulta. No borran la cola Room, los borradores ni las solicitudes inciertas. Los errores HTTP de servidor no se confunden con una pérdida de conexión. Un cambio de versión del servidor o una ejecución cerrada bloquea nuevos pasos, conservando los pendientes. Si no se puede leer la cola, tampoco se habilitan escrituras online que puedan saltarse ese trabajo.
- Historial usa `GET /api/v1/executions`, con búsqueda por título, Hoy/7 días y paginación por cursor. Separa el resultado operativo de la evaluación explícita: sin `complianceResult` muestra **Pendiente de revisión**, incluso con `COMPLETED`. **Conforme**, **Excepción aceptada** e **Incumplimiento** corresponden únicamente a los resultados canónicos del supervisor. Los filtros se aplican en el servidor con las mismas reglas.
- Las tareas con una ejecución confirmada `COMPLETED` aparecen en la pestaña **Completadas**, incluso si la API mantiene el estado original de la obligación.
- El inicio y las casillas existentes ya incorporan operaciones a Room. Los controles y avisos indican cuándo se trata de avance local; conservan componentes, estilos y distribución. Mientras haya operaciones pendientes, nuevos pasos siguen en la cola aunque vuelva la conexión, evitando mezclar escrituras online y offline. Las fotos, QR, ubicación y firma también pueden capturarse, revisarse y guardarse localmente. Los impedimentos se guardan en Room y permiten continuar los pasos; el envío final se guarda en Room después de la confirmación del usuario, cuando todos los requisitos están completos. `POST /api/v1/sync/batches` reproduce la cola automáticamente mediante WorkManager al recuperar conexión, y también desde «Sincronizar ahora».
- La cola admite START_EXECUTION, UPDATE_STEP, ATTACH_EVIDENCE, REPORT_EXCEPTION y SUBMIT_EXECUTION. Conserva UUID, versión, contenido, fecha de captura, dependencias explícitas y referencias a inicios/evidencias locales. La cuenta y obligación delimitan cada consulta y dependencia; la secuencia SQLite conserva el orden de inserción. Repetir un UUID con el mismo contenido devuelve el registro original y su fecha; otro contenido se rechaza sin reemplazarlo.
- Cada inserción y sus dependencias se guardan en una sola transacción con unicidad por cuenta/UUID y claves foráneas. Las dependencias deben estar guardadas previamente en la misma cuenta y actividad; las referencias a una ejecución apuntan a START_EXECUTION y las de evidencia a ATTACH_EVIDENCE. Los adjuntos conservan una referencia relativa al espacio privado de la cuenta, tipo, MIME, tamaño y checksum; no guardan imágenes como texto en SQLite. La captura verifica existencia, formato, tamaño, dimensiones y checksum antes de encolarse y al reabrirse; el consumidor deberá repetir esa comprobación antes de sincronizar.
- La cola no descarta capturas antiguas, cambia fechas ni confirma resultados operativos. El vencimiento y la aceptación siguen siendo decisiones del servidor al sincronizar. El esquema inicial se exporta a `app/schemas` para revisar futuras migraciones; no se utiliza recuperación destructiva. Las solicitudes inciertas y borradores de DataStore permanecen separados y no se convierten automáticamente en nuevas operaciones.
- Las ejecuciones configuradas permiten tomar una fotografía, revisarla y subir los bytes JPEG/PNG al requisito correspondiente. Después se consultan por la API privada. Una fotografía registrada no se reemplaza; en requisitos configurables se respeta el máximo devuelto por el servidor. El registro de URL y metadatos se conserva únicamente para el recorrido antiguo.
- El borrador fotográfico permanece en el espacio privado de la cuenta hasta confirmar la subida o descartarlo antes del envío. Las subidas inciertas conservan archivo, checksum, fecha, clave y versión para reintentar; una respuesta perdida se reconcilia con la evidencia del servidor. No se simula una foto adjuntada ni se reinventa la fecha de captura.
- Si el requisito PHOTO incluye `requireGeolocation`, se solicita ubicación en primer plano con permiso del usuario. Los requisitos QR_CODE y LOCATION tienen captura y revisión antes del registro JSON; SIGNATURE permite dibujar, revisar y subir un PNG privado de hasta 1 MiB. Cada opción solo aparece cuando el backend incluye ese requisito, con sus cantidades mínima/máxima y restricciones.
- El QR se obtiene con la cámara mediante `ScanContract` o leyendo una imagen elegida mediante el selector de archivos del sistema. En ambos casos se revisa y registra el código decodificado; la imagen seleccionada no se sube como evidencia PHOTO. Se valida longitud y `expectedPrefix`. LOCATION usa la ubicación del dispositivo y su fecha/precisión, con permiso en primer plano y `maxAccuracyMeters`. La firma conserva los trazos introducidos por el usuario y no puede subirse desde un panel vacío. Si el requisito de firma exige geolocalización, también se solicita antes de subir.
- Las capturas QR/LOCATION se guardan en DataStore por cuenta, ejecución y requisito. El envío pendiente conserva la clave, versión, fecha y contenido exactos; una respuesta perdida se reconcilia por tipo, contenido y fecha. La firma reutiliza los archivos privados, revisión y reintentos de la subida binaria. El recorrido offline usa borradores separados por cuenta y obligación y, tras la revisión, incorpora ATTACH_EVIDENCE a Room. Conserva UUID, fecha y contenido exactos, sin inventar un ID de ejecución. Las imágenes permanecen en el espacio privado por obligación; la cola conserva su referencia y checksum. Lo pendiente se distingue de las evidencias confirmadas y no puede reemplazarse. Una captura online cuya respuesta sea incierta exige recuperar esa misma solicitud antes de convertirla al recorrido offline.
- Las obligaciones configuradas registran impedimentos con el recurso independiente de excepciones. Se elige uno de los cuatro motivos del backend, se exige una descripción de hasta 2000 caracteres y se puede indicar un paso y vincular evidencias ya registradas en la misma ejecución. El reporte conserva el avance y no completa, envía ni evalúa la actividad; los requisitos siguen siendo obligatorios. El formulario no tiene un contrato para subir archivos nuevos directamente al impedimento. El recorrido antiguo sin `startsAt` conserva el resultado `BLOCKED` con notas.
- La solicitud de impedimento pendiente se guarda por cuenta y obligación con clave, `operationId`, versión y contenido inmutables. Un reintento reutiliza la misma solicitud; una respuesta perdida se reconcilia con las excepciones devueltas por el servidor. Mientras el registro siga incierto se impiden nuevos cambios, fotos y el envío final. Un rechazo definitivo permite corregir el formulario. Esto no implementa una cola offline ni garantiza un resultado favorable de supervisión.
- La consulta de Historial requiere la versión del backend que incluye BE-US-22. No usa registros locales como sustituto de una respuesta del servidor. Si falla una actualización, puede conservar las páginas previamente confirmadas de esa misma consulta durante la sesión, indicando que no están actualizadas; cambiar filtros elimina esos resultados. Un error de permisos retira los registros visibles. La evaluación se muestra en lectura; esta app de operario no permite registrar decisiones del supervisor.
- El centro de sincronización envía la cola propia, consulta sus contadores reales y distingue reintentos, conflictos y operaciones confirmadas. HTTP 200 por sí solo no confirma todos los elementos.
- La bandeja del operario (BE-US-23) consulta `GET /api/v1/notifications` con los tipos permitidos para su rol: asignación y reasignación de obligaciones, asignación y devolución de acciones correctivas, y sincronización que requiere atención. Permite ver todos, solo los no leídos o solo los correctivos, muestra el contador sin leer, pagina con el cursor y el corte `asOf` del servidor, y marca leídas con `PATCH /api/v1/notifications/{notificationId}`. Una notificación de obligación abre la actividad; una correctiva abre su detalle; una de sincronización abre el centro de sincronización. El backend sigue siendo la autoridad sobre el contenido y los permisos.
- Las acciones correctivas (BE-US-21) se consultan con `GET /api/v1/corrective-actions?cursor=&limit=20`, limitado al operario, empresa y centro autenticados. Incluye asignaciones anteriores a los avisos y permite cargar más páginas. El detalle autorizado muestra descripción, fecha límite, estado derivado (incluido `OVERDUE`), versión, eventos y atenciones anteriores.
- La atención correctiva usa `POST /api/v1/corrective-actions/{actionId}/attention-submissions` en multipart: un parte `command` con `expectedVersion`, detalle de 1 a 2000 caracteres y fechas de captura, más entre 1 y 5 archivos JPEG/PNG. El operario redacta el detalle, toma las fotografías con la cámara y revisa la vista previa. El borrador y el envío incierto se guardan por cuenta y acción en DataStore; las fotografías permanecen en archivos privados bajo `field-photos/user-<id>/corrective-<actionId>/`. Ante una respuesta perdida se reutilizan exactamente la misma clave de idempotencia y el mismo contenido, por lo que el backend puede repetir la solicitud sin duplicar la atención. Las respuestas `201` y `200` se aceptan como confirmación.
- Una acción en estado `RETURNED` permite corregir y reenviar la atención. Los conflictos `VERSION_CONFLICT`, `CORRECTIVE_ACTION_INVALID_STATE` e `IDEMPOTENCY_KEY_MISMATCH` conservan el intento local y muestran un mensaje específico; el operario puede reintentar, actualizar el detalle o conservar el envío incierto como borrador editable. Las atenciones anteriores y sus evidencias se pueden consultar con la misma sesión autenticada.
- Los errores `401` de la bandeja o del detalle correctivo retiran las filas visibles y solicitan renovar la sesión, pero no borran la cola Room, los borradores ni los envíos inciertos. Un cambio de cuenta conserva el trabajo pendiente de la cuenta anterior y aísla los borradores de la nueva. Las notificaciones de sincronización no traen un recurso de obligación o acción correctiva; por eso abren el centro de sincronización en lugar de inventar un destino.
- La app móvil no contiene registro ni aceptación de invitaciones. La creación de cuentas se administra mediante el flujo de invitaciones del backend; el registro público está deshabilitado en el contrato backend actual.

## Configuración y ejecución

### Requisitos

- Android Studio con Android SDK API 37.
- Emulador o dispositivo con Android 11 (API 30) o superior.
- JDK compatible con el Android Gradle Plugin del proyecto; Android Studio puede proporcionar el JDK.

### Backend local en el emulador

La variante `debug` utiliza `http://10.0.2.2:8080/`, que permite al emulador Android conectarse al puerto 8080 del equipo anfitrión. El manifiesto `debug` permite HTTP sin cifrar solo para desarrollo. En Android API 37, la app solicita permiso de acceso a la red local.

Para usar un dispositivo físico, configura la URL `debug` con la dirección IP LAN del equipo donde corre el backend y permite el acceso al puerto 8080 en la red local. El backend también debe escuchar en esa interfaz; una configuración limitada a `127.0.0.1` solo sirve desde el equipo y su emulador. `10.0.2.2` es específico del emulador.

### Comprobación local entre ambos repositorios

1. Usa la rama `feature/notifications-completion` de este repositorio y `develop` del backend y del reporte para revisar este avance. El backend necesita BE-US-21 y BE-US-23 (acciones correctivas y notificaciones), además de la ampliación de `ATTACH_EVIDENCE` con `photoRequirementId` y el detalle con `evidenceRequirements` descritos en su README.
2. Puedes compilar y abrir el frontend antes de iniciar la API. Para iniciar sesión y descargar actividades por primera vez, arranca el backend local y PostgreSQL siguiendo su README. Desde CMD en ese equipo, `curl.exe --fail http://localhost:8080/health` debe devolver `{"status":"UP"}`. Esta ruta comprueba disponibilidad HTTP; no prueba por sí sola el flujo completo.
3. Abre este repositorio en Android Studio, sincroniza Gradle, selecciona la variante `debug` y ejecuta `app` en el emulador. Acepta el permiso de red local cuando Android lo solicite. No copies `local.properties` de otro equipo: Android Studio genera la configuración del SDK local.
4. Inicia sesión con una cuenta OPERATOR de esa misma base de datos y consulta una obligación asignada, dentro de su ventana de ejecución. El clon no incluye usuarios, contraseñas, actividades, fotos ni sesiones de la demostración de otro equipo. La ruta de creación de cuentas se explica más abajo.
5. Con conexión, abre el detalle para descargar pasos y requisitos. Apaga Wi-Fi y datos del emulador, registra el avance y las evidencias, confirma el envío y cierra y vuelve a abrir la app. El trabajo debe conservarse como pendiente de sincronización. Una instalación nueva sin detalles descargados no puede iniciar este recorrido offline.
6. Restablece la conexión manteniendo el backend local y PostgreSQL disponibles. Espera al trabajo de sincronización o usa «Sincronizar ahora». El envío solo está confirmado cuando la API lo acepta; después debe aparecer en Historial como resultado operativo completado y pendiente de revisión, salvo que exista una evaluación explícita del supervisor. Se conserva la regla de vencimiento del servidor.
7. Abre el icono de avisos del encabezado con un operario que tenga asignaciones. Comprueba los filtros Todos/Sin leer/Correctivas, el contador, la paginación, el corte de la bandeja y el marcado como leída. Tocar un aviso de obligación debe abrir su detalle; uno de sincronización, el centro de sincronización.
8. Desde la administración (Flutter), asigna una acción correctiva al mismo operario. En «Acciones correctivas», abre el detalle, escribe el detalle, toma entre una y cinco fotografías y envía la atención. Verifica el historial y las atenciones anteriores. Si la administración devuelve la acción, el operario debe poder corregirla y reenviarla. Para probar respuestas perdidas, corta la conexión justo después de enviar, vuelve a conectar y usa «Reintentar envío»; no debe aparecer una atención duplicada.

La primera sincronización de Gradle y la descarga del SDK requieren acceso a sus repositorios. La prueba offline se hace después de instalar y preparar la app. No borres los datos de la aplicación ni la reinstales desinstalándola mientras haya operaciones pendientes.

### Construir e instalar

Abre el repositorio en Android Studio, sincroniza Gradle, selecciona un emulador o dispositivo y ejecuta la configuración `app`. Desde CMD o PowerShell:

```powershell
.\gradlew.bat assembleDebug
.\gradlew.bat installDebug
```

El APK debug se genera en `app/build/outputs/apk/debug/`. La variante release está configurada con `https://service-compliance-api.onrender.com/` en `app/build.gradle.kts`.

## Autenticación y creación de operarios

El login envía `identifier` y `password` a `POST /api/v1/auth/login`; el identificador admite correo o DNI de ocho dígitos. La app conserva los tokens de sesión cifrados, consulta `/api/v1/auth/me` y puede renovar la sesión al restaurarla si el access token expiró. El cierre de sesión limpia la sesión móvil.

Para crear una cuenta `OPERATOR`, el backend requiere una invitación administrativa. `POST /api/v1/auth/register` devuelve `403` en el backend actual; no debe usarse para registro público. La app no proporciona una pantalla para crear o aceptar invitaciones.

## Contratos consumidos

Las solicitudes protegidas usan `Authorization: Bearer <token>`.

| Método y ruta | Uso en la app |
|:--|:--|
| `POST /api/v1/auth/login` | Inicio de sesión; cuerpo `{ "identifier": "...", "password": "..." }`. |
| `POST /api/v1/auth/refresh` | Renovación con `{ "refreshToken": "..." }`. |
| `POST /api/v1/auth/logout` | Revocación de refresh token. |
| `GET /api/v1/auth/me` | Validación y lectura del perfil actual. |
| `GET /api/v1/obligations` | Consulta de obligaciones del usuario autenticado. |
| `GET /api/v1/obligations/{id}` | Detalle de la obligación seleccionada, pasos y requisitos fotográficos. |
| `GET /api/v1/obligations/{id}/execution` | Recuperar la ejecución actual; 404 significa que aún no existe. |
| `POST /api/v1/obligations/{id}/execution` | Iniciar una única ejecución con `Idempotency-Key`. |
| `PUT /api/v1/executions/{id}/steps/{stepId}` | Marcar o desmarcar un paso con `{ completed, expectedVersion }`. |
| `POST /api/v1/executions/{id}/exceptions` | Reporte separado con `Idempotency-Key` y `{ reason, description, stepId?, operationId, evidenceIds, expectedVersion }`; devuelve el avance con `exceptions`. |
| `POST /api/v1/executions/{id}/submit` | Enviar con `Idempotency-Key` y `{ expectedVersion, notes }`; no incluye un resultado elegido por el operario. |
| `POST /api/v1/executions/{id}/photo-requirements/{requirementId}/photo` | Fotografía inmutable: multipart `file`, `expectedVersion`, `capturedAt`. |
| `POST /api/v1/executions/{id}/evidence-requirements/{requirementId}/evidence` | PHOTO/SIGNATURE: multipart; QR_CODE/LOCATION: JSON. Incluye fecha, versión, `Idempotency-Key` y ubicación cuando corresponde. |
| `GET /api/v1/evidence/{id}/content` | Descargar bytes de la imagen con la misma sesión autenticada. No se siguen URLs de almacenamiento proporcionadas por el usuario. |
| `POST /api/v1/executions` | Registro `{ "obligationId": 1, "result": "COMPLETED", "notes": null }`. |
| `GET /api/v1/executions` | Historial personal: `fromDate`, `toDate` inclusivas Lima, `query`, `reviewStatus`, `cursor` y `limit`; respuesta `{ items, nextCursor, hasMore, asOf }`. |
| `GET /api/v1/executions/{id}` | Consulta de una ejecución. |
| `GET /api/v1/executions/{id}/evidence` | Consulta de evidencias asociadas. |
| `POST /api/v1/executions/{id}/evidence` | Registro de metadatos `{ "type": "PHOTO", "url": "https://...", "description": null }`. |
| `GET /api/v1/notifications` | Bandeja del operario con `type` repetible, `read`, `cursor` y `limit`; devuelve `items`, `unreadCount`, `nextCursor`, `hasMore` y `asOf`. |
| `PATCH /api/v1/notifications/{notificationId}` | Marcar leída o no leída con `{ "read": true }` o `{ "read": false }`. |
| `GET /api/v1/corrective-actions?cursor=&limit=20` | Página de correctivas propias, incluidas las anteriores a los avisos. |
| `GET /api/v1/corrective-actions/{actionId}` | Detalle autorizado de una acción correctiva asignada, con estado, versión y eventos. |
| `GET /api/v1/corrective-actions/{actionId}/attention-submissions` | Atenciones anteriores de la acción y metadatos de sus evidencias. |
| `POST /api/v1/corrective-actions/{actionId}/attention-submissions` | Multipart con `command` (`expectedVersion`, `details`, `capturedAt[]`) y `files` (1–5 JPEG/PNG), usando `Idempotency-Key`. |
| `GET /api/v1/corrective-actions/{actionId}/evidence/{evidenceId}/content` | Descarga privada de una evidencia de atención con la sesión del operario. |

Los resultados del contrato anterior son `COMPLETED`, `PARTIAL` y `BLOCKED`. En el flujo configurado, el servidor determina `COMPLETED` al aceptar el envío. Los tipos de evidencia del backend son `PHOTO`, `QR_CODE`, `LOCATION` y `SIGNATURE`; la app integra la captura de los cuatro tipos a partir de los requisitos devueltos por la ejecución.

La cámara se integra mediante [TakePicture](https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts.TakePicture) y un [FileProvider privado](https://developer.android.com/reference/androidx/core/content/FileProvider) con permisos temporales para el archivo seleccionado. Los archivos permanecen bajo `files/field-photos/user-<id>/execution-<id>/` para el recorrido online o `files/field-photos/user-<id>/obligation-<id>/` para capturas offline; se valida tamaño (5 MB), formato, dimensiones y pertenencia. La vista previa se reduce en memoria y lee la orientación con [AndroidX ExifInterface 1.4.2](https://developer.android.com/jetpack/androidx/releases/exifinterface); el archivo original enviado no se modifica. El [selector de contenido de Android](https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts.GetContent) permite leer únicamente la imagen elegida, sin acceso general a la galería ni permiso de almacenamiento externo. La lectura QR admite imágenes de hasta 5 MB y 25 millones de píxeles; se reduce la imagen antes de decodificarla fuera del hilo principal. Las imágenes vacías, dañadas o sin QR legible se rechazan y conservan cualquier captura anterior. El lector [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded#usage-with-scancontract) usa `ScanContract` y requiere cámara; por ello se solicita ese permiso tanto al abrir el lector como al tomar una fotografía. No se solicita durante login. La firma utiliza los mismos archivos privados y la API protegida, con validación adicional de PNG y 1 MiB.

El backend responde errores estructurados con `code`, `message` y `timestamp`. La app presenta mensajes diferenciados para credenciales inválidas, falta de permisos, conflictos y errores de servidor/conectividad.

La captura de firma mantiene el tamaño y los trazos dentro de un lienzo acotado; la imagen se prepara fuera del hilo principal. El sistema no interpreta ni certifica la identidad del firmante. La app no introduce URLs ni coordenadas de prueba en el flujo del usuario.

## Pruebas y análisis

`HistoryEntryTest` comprueba las etiquetas del historial y la separación entre resultado operativo y evaluación explícita. `ExecutionHistoryRepositoryTest` verifica el contrato HTTP, los filtros, el cursor y el rechazo de respuestas incoherentes. `HistoryViewModelTest` cubre búsqueda, cambio de filtros, paginación, respuestas antiguas, errores y permisos. `HistoryScreenInstrumentedTest` comprueba etiquetas, detalle, selección de filtro y carga de páginas en Compose. `ObligationDetailRepositoryTest` utiliza un servidor HTTP local de pruebas para verificar la ruta de detalle, su mapeo, la compatibilidad con obligaciones antiguas y los errores 401/403/404. Se retiraron los tests iniciales sin comportamiento de producto y una pantalla antigua de cuenta activa sin referencias. Las pruebas móviles usan el contrato HTTP simulado y pruebas instrumentadas; la integración completa con el backend local se comprueba además mediante Run. No hay cobertura automatizada completa de autenticación. Los comandos del wrapper son:

`ExecutionFlowRepositoryTest` verifica las rutas, versiones y claves del flujo mediante HTTP local de pruebas. `FieldExecutionViewModelTest` cubre inicio único, recuperación de pasos, conflictos, respuestas perdidas, persistencia del envío pendiente, requisitos incompletos y acceso revocado. La dependencia `kotlinx-coroutines-test` se usa únicamente en pruebas para controlar las operaciones suspendidas del ViewModel.

Las pruebas de `FieldExecutionViewModelTest` también cubren lectura offline, ausencia de escrituras y llamadas HTTP durante el arranque local, pérdida de conexión al recuperar el avance, reconexión e invalidación por permisos. La prueba instrumentada `LocalObligationDetailStoreTest` usa DataStore real en Android con archivos temporales: verifica reapertura desde disco, aislamiento por cuenta y obligación, requisitos de los cuatro tipos y conservación de solicitudes pendientes al retirar un detalle. No sustituye la comprobación visual con Run de Android Studio.

`OfflineOperationTest` verifica la conservación del contrato, UUID, versiones y fecha, la validación de referencias privadas y los límites de firma. `RoomOfflineOperationStoreTest` usa SQLite real en Android con una base exclusiva por prueba: comprueba reapertura, los cinco tipos, inserciones y reintentos simultáneos, aislamiento, dependencias inválidas y rechazo de sobrescritura. Estas pruebas no envían operaciones al backend ni modifican la cola o las actividades del usuario.

Las pruebas del ViewModel cubren inicio y pasos offline, desmarcado, reinicio, fallos de disco, respuestas perdidas, conservación de la cola al reconectar, versiones cambiadas, permisos y vencimiento. Las pruebas Room comprueban que el productor genere un solo inicio y versiones consecutivas incluso con llamadas simultáneas. `OfflineExecutionScreenInstrumentedTest` verifica el botón de inicio y las casillas existentes, y que las fotografías y los impedimentos locales sean accesibles mientras el envío final permanezca bloqueado si faltan requisitos. La prueba DataStore comprueba que la clave `offline-UUID` se conserve al recrear el almacenamiento. La comprobación visual completa se hace mediante Run de Android Studio.

Las pruebas de ejecución también cubren el cuerpo HTTP del impedimento, la conservación de pasos y fotos, el envío incompleto, los reintentos inmutables, la recuperación de respuestas perdidas, los conflictos y la ausencia de confirmaciones o historial prematuros. `ExceptionStoreInstrumentedTest` verifica en Android que la solicitud exacta persista al recrear el almacenamiento y que las claves estén aisladas por cuenta y obligación.

`PhotoRepositoryTest`, `LocalPhotoFilesTest` y `PhotoViewModelTest` comprueban multipart, contenido privado, aislamiento de archivos, revisión local, cancelación, reintentos inmutables, conflictos y revocación de acceso. `PhotoFilesInstrumentedTest` valida en Android el proveedor configurado, la lectura real de JPEG y la orientación EXIF. Esta prueba genera un archivo propio de test; no captura ni sube fotos en obligaciones del usuario. La comprobación de la cámara y de las pantallas se realiza mediante Run de Android Studio.

`StructuredEvidenceViewModelTest` cubre revisión local, prefijo QR, ubicación real mediante el proveedor, precisión, límites, respuestas perdidas, reintentos persistentes, conflictos y aislamiento. Las pruebas HTTP verifican JSON QR/LOCATION y multipart SIGNATURE, incluidos formato y tamaño. `RequiredEvidenceInstrumentedTest` dibuja mediante gestos sobre el panel desplazable, comprueba el PNG resultante, usa el decodificador QR real y verifica aislamiento del borrador en DataStore. El código QR generado es una imagen exclusiva de demostración; esta prueba no sustituye el escaneo físico con la cámara, que se valida con Run. `QrImageDecoderTest` verifica el lector real, rotación, inversión, transparencia, rechazo de otros códigos y límites de bytes. `QrImageReaderInstrumentedTest` lee PNG/JPEG mediante una URI privada real, rechaza archivos inválidos y comprueba que el botón de imagen solo aparezca para QR. Las pruebas del ViewModel verifican que importar una imagen conserve la revisión previa, el prefijo y la solicitud inmutable ante reintentos.

`FollowUpRepositoryTest` comprueba el contrato HTTP de la bandeja y de las acciones correctivas: filtros repetibles, cursor y corte `asOf`, marcado de lectura, mapeo de recursos de obligación/correctiva y de la referencia de sincronización, detalle con eventos, orden de atenciones y evidencias, límites del multipart, reutilización de `Idempotency-Key` y descarga privada de evidencias. `FollowUpViewModelTest` cubre carga inicial, filtros, paginación sin duplicados, corte cambiado, lectura, sesión revocada, listado paginado de correctivas independiente de los avisos, corte estable y rechazo de respuestas de otra cuenta. `CorrectiveActionViewModelTest` cubre borrador y fotografías por cuenta/acción, límites de 5 fotos y 2000 caracteres, captura y descarte, respuesta perdida con la misma clave y contenido, reconciliación de conflictos, intento conservado para revisión, conversión a borrador, evidencia remota, acción ajena y archivos locales ausentes. `FollowUpScreenInstrumentedTest` comprueba en Compose el contador, la tarjeta no leída, el marcado como leída y la lista de acciones devueltas. Estas pruebas no necesitan emulador ni backend real, salvo la instrumentada, que requiere un dispositivo o emulador.

| Objetivo | PowerShell |
|:--|:--|
| Pruebas unitarias | `.gradlew.bat test` |
| Pruebas instrumentadas | `.gradlew.bat connectedAndroidTest` |
| Lint Android | `.gradlew.bat lint` |

En Linux o macOS, usa `./gradlew` en lugar de `gradlew.bat`.

Las pruebas instrumentadas `OfflineEvidencePersistenceTest` usan Room, DataStore y archivos reales para foto tradicional, PHOTO, SIGNATURE, QR y LOCATION, sin solicitudes HTTP. Cubren reapertura, checksum, ausencia de ID de ejecución del servidor, limpieza interrumpida y archivos alterados. Los proveedores de cámara, lector QR y GPS se sustituyen por capturas controladas en esas pruebas; su comportamiento real se comprueba con Run de Android Studio. Las pruebas Room verifican límites concurrentes, prefijos, precisión, antigüedad, pertenencia y vencimiento. Estas pruebas de captura conservan los pendientes; el consumidor y sus pruebas de sincronización se describen más abajo.

El formulario de impedimentos admite una ejecución iniciada localmente o una ejecución descargada. Guarda motivo, descripción normalizada (1–2000 caracteres), paso opcional, evidencias confirmadas por ID y capturas pendientes por UUID. El productor verifica la pertenencia de pasos y evidencias, la ventana de ejecución y la versión prevista en una transacción Room. Conserva dependencias, UUID y contenido para reintentar sin duplicar ni sobrescribir; un reporte pendiente no sustituye requisitos, completa la actividad ni constituye una revisión del supervisor. El resumen distingue registros confirmados de reportes pendientes de sincronización. Las solicitudes online inciertas no se convierten en otro reporte offline.

`OfflineExceptionScreenInstrumentedTest` comprueba el formulario existente, la selección de una foto local y los avisos de pendiente. `OfflineEvidencePersistenceTest` también ejecuta el ViewModel con Room, DataStore y archivos reales, comprueba reapertura y continuidad de pasos después del reporte, y falla ante cualquier solicitud HTTP. Las pruebas Room cubren referencias ajenas, validación, concurrencia y recuperación del mismo reporte después del plazo, sin permitir nuevos registros vencidos. Las pruebas unitarias comprueban fallos de escritura, cierre tras guardar y pérdida de conexión previa al envío online.

El envío final offline cuenta los pasos y evidencias confirmados más las capturas pendientes de la misma actividad. Las fotos tradicionales son obligatorias; los requisitos PHOTO/QR_CODE/LOCATION/SIGNATURE usan `required`, `minimumCount` y `maximumCount` del backend. Si faltan metadatos tipados y no hay ejecución descargada, no se interpreta su ausencia como lista vacía. La pantalla solicita reconectar y actualizar el detalle; los pasos y capturas pendientes se conservan. Antes de encolar se comprueban de nuevo los bytes, tamaño, MIME y checksum de los archivos locales. Se guarda un único SUBMIT_EXECUTION con UUID, notas inmutables, versión prevista y dependencias de todo el trabajo anterior. Al confirmar se bloquean nuevas ediciones, fotos e impedimentos; reabrir conserva el envío pendiente. Este estado no completa la obligación en el servidor, no crea Historial ni simula una evaluación. Las solicitudes online inciertas mantienen su recorrido de recuperación y no generan otro envío offline.

`OfflineSubmissionRequirementsTest` verifica cobertura, mínimos, tipos y metadatos desconocidos. `OfflineSubmissionScreenInstrumentedTest` comprueba la confirmación explícita, las notas y el bloqueo posterior. Las pruebas Room cubren concurrencia, dependencias, plazo y recuperación sin reemplazo. `OfflineEvidencePersistenceTest` recorre el envío de los cuatro tipos y fotos tradicionales con SQLite, DataStore y archivos reales sin HTTP, comprueba reapertura y rechaza archivos alterados o ausentes. Los resultados y el rechazo al vencer siguen siendo autoritativos del servidor al sincronizar.


## Sincronización automática de la cola

`ServiceComplianceApplication` conserva un único `AppContainer`. MainActivity inicia el observador de la cola; WorkManager conserva trabajos únicos por usuario con restricción de red conectada y reintento exponencial. La política APPEND_OR_REPLACE conserva un siguiente turno si se agrega trabajo mientras termina una ejecución. Se usan las APIs estables de [WorkManager](https://developer.android.com/jetpack/androidx/releases/work) y [trabajo único](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/manage-work). La ejecución es diferible y también puede solicitarse desde el botón existente. No se incluyen tokens o contraseñas en los datos del Worker.

Antes de enviar se valida la sesión propietaria con el repositorio IAM existente. AppContainer serializa login, restauración, renovación y logout para evitar rotar dos veces el mismo refresh token; no cambia sus endpoints ni pantallas. El cliente de sincronización vuelve a comprobar usuario y rol antes de cada HTTP. Cambiar de cuenta o cerrar sesión detiene el consumidor, conservando la cola anterior. Una sesión renovable se recupera automáticamente; una sesión revocada exige iniciar sesión. El consumidor comparte exclusión entre WorkManager y la acción manual.

Room pasa del esquema 1 al 2 mediante MIGRATION_1_2. Agrega offline_sync_receipts sin borrar operaciones, dependencias, referencias a archivos ni DataStore. Las solicitudes originales permanecen inmutables y sus resultados se guardan por usuario/UUID. Desde el primer intento, las nuevas ediciones de esa actividad se bloquean hasta resolver la confirmación. Los lotes conservan referencias y versiones originales; admiten 50 operaciones, 10 archivos y 25 MiB como el backend. Las respuestas se validan contra el batchId, los UUID y los recursos esperados. Una respuesta perdida conserva la solicitud para repetirla sin duplicar efectos.

SYNCED confirma una operación; RETRYABLE conserva el mismo contenido para reintentar. REQUIRES_ATTENTION detiene sus dependientes sin borrar el trabajo. Archivos ausentes o alterados requieren revisión. El consumidor nunca cambia fechas o versiones para superar un rechazo por vencimiento. Una respuesta parcial tampoco elimina el grupo. Cuando todas sus operaciones están confirmadas se consulta la ejecución real, se actualizan atómicamente el detalle, la obligación y el registro confirmado en DataStore y después se marca el grupo como reconciliado en Room. Un cierre entre ambos pasos repite esa reconciliación sin reenviar el POST ya aceptado.

Las operaciones reconciliadas y archivos privados se conservan para recuperación y consulta; se excluyen de los pendientes y no se vuelven a enviar. Los UUID de las capturas se resuelven a sus IDs confirmados sin inventar IDs: el formulario conserva notas y selecciones al confirmar un inicio, y una fotografía seleccionada localmente puede consultarse después de sincronizar. No se implementa aquí una política de limpieza automática de archivos confirmados ni una edición de operaciones que requieren revisión. La evaluación del supervisor continúa separada del envío operativo.

Las pruebas JVM OfflineBatchPlannerTest y OfflineSyncRemoteTest usan límites reales y HTTP local de pruebas para multipart binario, identidad y validación de respuestas. OfflineSyncEngineInstrumentedTest usa Room, DataStore y archivos reales con un backend controlado para verificar respuestas perdidas, confirmación parcial, más de 50 operaciones, cambios de cuenta, renovación, exclusión y fallos de disco. OfflineSyncMigrationTest migra una base poblada del esquema 1; OfflineSyncWorkerTest comprueba restricciones y reintentos con las [herramientas oficiales de prueba](https://developer.android.com/develop/background-work/background-tasks/testing/persistent/integration-testing). Estas pruebas no confirman la conectividad con el backend desplegado. La comprobación visual contra el backend local se realiza con Run de Android Studio, conservando la cola de prueba y recuperando la conexión.

## Entrega y verificación física

La entrega usa `versionName = "0.3.0"` y `versionCode = 4`. La variante `release` apunta a `https://service-compliance-api.onrender.com/`. Para distribuir, genera el APK o el bundle y fírmalo con la clave de la organización.

Desde **Activar cuenta con invitación**, pega el enlace de invitación de Opervia o su código, consulta los términos del piloto y crea la contraseña. La cuenta se habilita con `POST /api/v1/invitations/accept`.

```powershell
.\gradlew.bat test
.\gradlew.bat lint
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease
.\gradlew.bat bundleRelease
.\gradlew.bat installDebug
```

El APK de depuración queda en `app/build/outputs/apk/debug/`. Los artefactos release se generan sin firmar hasta configurar el keystore de entrega; no se debe publicar un APK sin firmar.

### Verificación del backend

La variante `debug` apunta al backend local en `http://10.0.2.2:8080/`; `release` conserva la URL pública configurada. La prueba local requiere iniciar el backend actualizado con PostgreSQL y una cuenta OPERATOR del mismo centro que sus asignaciones. El nuevo listado de correctivas requiere la migración V29; no cambia los endpoints existentes ni genera avisos retroactivos.

Una respuesta `401` sin credenciales solo verifica la protección de la solicitud; no demuestra que una ruta exista ni que funcione para una cuenta autorizada. La entrega local se comprueba con autenticación, lectura de avisos, listado y detalle de correctivas, envío multipart, consulta privada de evidencia y reintento con la misma clave. La versión publicada y su configuración de almacenamiento deben comprobarse por separado con una cuenta autorizada, sin incluir credenciales en Git.

### Alcance de la comprobación local

Se verifican por separado la suite JVM y lint, los APK debug/release, las pruebas instrumentadas con DataStore y Room reales y el recorrido HTTP con PostgreSQL. La validación de correctivas incluye creación por supervisión, lectura del operario, envío multipart `201`, replay con la misma clave `200` y el mismo envío, descarga privada, devolución, nueva atención y cierre. El listado también incluye correctivas sin notificaciones anteriores.

Los borradores y los intentos inciertos de atención se conservan por cuenta y acción; la consulta inicial y el envío correctivo requieren conexión. El flujo offline con cola Room y sincronización por lotes corresponde a las ejecuciones de obligaciones. Un fallo de conexión no confirma una atención y un envío aceptado no se vuelve editable por fallar su lectura posterior.

La comprobación en emulador usa datos aislados. La firma de distribución, el backend publicado, el almacenamiento externo configurado y los permisos de un dispositivo físico se validan por separado; construir un APK release no acredita esas comprobaciones.

### Lista de verificación en dispositivo físico

Ejecutar con un operario real, backend local o publicado, y una acción correctiva asignada desde la administración Flutter.

- [ ] Inicio de sesión, restauración de sesión, cierre y cambio de cuenta; la cola de la cuenta anterior permanece.
- [ ] Permiso de cámara: conceder, denegar y volver a solicitar. La app explica el rechazo y no inventa una foto.
- [ ] Cámara: capturar una fotografía de atención correctiva, revisar la vista previa, quitar y volver a capturar; límite de cinco.
- [ ] Permiso de ubicación: conceder y denegar; el requisito LOCATION solo se registra con ubicación y precisión válidas.
- [ ] QR: escanear con cámara y leer una imagen del selector; revisar el valor, el prefijo y los rechazos.
- [ ] Firma: dibujar, revisar el PNG y confirmar que un panel vacío no se envía.
- [ ] Bandeja de avisos: filtros, contador sin leer, paginación, marcar leída y apertura de obligación, acción correctiva y sincronización.
- [ ] Acción correctiva: detalle, historial, envío con 1–5 fotos, devolución por el supervisor y reenvío.
- [ ] Respuesta perdida: activar modo avión justo después de enviar, reconectar y reintentar; comprobar que no se duplica la atención ni el lote.
- [ ] Flujo offline completo: descargar detalle, apagar red, registrar pasos/evidencias, reiniciar la app, reconectar y sincronizar.
- [ ] Sesión vencida o revocada: la bandeja y el detalle se bloquean, pero la cola Room, los borradores y los envíos inciertos se conservan.
- [ ] Notificación de sincronización: abre el centro de sincronización y muestra el estado real de la cola.
- [ ] Orientación, pantalla pequeña y teclado: el formulario de atención y la bandeja siguen siendo utilizables.
- [ ] Release: instalar el artefacto firmado, repetir login, cámara, QR, ubicación, firma y una sincronización; verificar la URL publicada.

Los puntos de cámara, QR, ubicación, permisos y flujo offline no se pudieron ejecutar físicamente en este entorno de desarrollo; quedan preparados para completarse con la lista anterior antes de la entrega.
