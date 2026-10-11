# Correo saliente con proveedor intercambiable (Brevo) — diseño

Fecha: 2026-10-11 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previstos: [[0035-correo-proveedor-intercambiable]], [[0036-envio-asincrono-acotado-sin-cola-duradera]] · Sin migración (los ajustes ya tienen tabla) · Plan: `docs/superpowers/plans/2026-10-11-correo-brevo.md` (por escribir)

Base de código: `main` en `230f496` (última migración: V16). Rama de trabajo: `feature/correo-brevo`, que contiene un **prototipo descartable** (commit «wip») usado solo como referencia; la implementación se rehace con TDD según esta spec. Es la **fase 0** del foro (ver la conversación de producto del foro): el foro la necesitará para sus notificaciones, pero esta spec **no incluye ninguna funcionalidad de foro**.

## 1. Problema y objetivo

Hoy el único `EmailSender` es `LoggingEmailSender` (`platform.internal`): escribe el correo en el log y no envía nada. La recuperación de contraseña y el correo de bienvenida de una institución nueva «funcionan» solo en el sentido de que no fallan. Sin correo real no hay notificaciones posibles.

**Objetivo.** Enviar los correos de la plataforma por **Brevo** (API transaccional v3), con el proveedor y sus credenciales configurables desde el portal superadmin (cifradas, en caliente, igual que R2, Bunny y la IA), y con la costura necesaria para cambiar a **Amazon SES u otro** añadiendo una pieza, sin tocar a los llamadores ni redesplegar.

**No objetivos** (al backlog):
- Cola duradera, reintentos o programación de envíos (decisión del producto: si un correo falla, no se envía).
- Webhook de Brevo para rebotes y quejas, y lista de direcciones suprimidas.
- Remitente o credenciales por institución (hay una sola configuración para toda la plataforma).
- Plantillas HTML, adjuntos, correos con imágenes embebidas, seguimiento de aperturas.
- Envío por lotes con la función de versiones de Brevo (se evaluará cuando el foro tenga resúmenes).
- Cualquier funcionalidad de foro, notificaciones dentro de la plataforma o preferencias de usuario.

## 2. Decisiones

| Tema | Decisión | Motivo |
|---|---|---|
| Contrato para los demás módulos | `EmailSender` (en `shared.mail`) **no cambia** | Recuperación de contraseña y alta de instituciones siguen igual |
| Proveedores | Interfaz `EmailProvider` + una clase por proveedor (`log`, `brevo`) | Añadir SES es una clase, sus claves y un valor permitido |
| Dónde se elige | Ajuste de plataforma `mail.provider`, no variable de entorno | Mismo patrón que los demás servicios; el cambio no exige despliegue |
| Valor por defecto | `log` (comportamiento actual) | Desplegar esta pieza no cambia nada hasta configurar Brevo |
| Brevo por API, no SMTP | `POST /smtp/email` y `GET /account` | Errores precisos y verificación de la clave sin enviar nada |
| Fallo de un correo | Se registra y no se envía; sin cola ni reintentos | Decisión del producto |
| Proveedor elegido pero incompleto | El envío **falla con mensaje claro**, nunca cae al log | Un administrador no debe creer que se envía cuando no es así |
| Envío fuera de la petición | `send` encola en memoria y vuelve de inmediato (§6) | Evita filtrar por tiempo qué cuentas existen y retener peticiones |
| Alcance de la configuración | Una para toda la plataforma | El dominio remitente se autentica una sola vez |
| Formato | Solo texto plano | Los correos actuales son texto |

## 3. Componentes (módulo `mail`)

La API pública del módulo es la ya existente `EmailSender` (en `shared.mail`). Todo lo demás es `mail.internal`.

| Clase | Responsabilidad | Depende de |
|---|---|---|
| `EmailProvider` | Contrato: `id()`, `send(config, mensaje)`, `verify(config)` | — |
| `LogEmailProvider` | Escribe `to` y `subject` en el log; el cuerpo solo si `app.mail.log-body` | `MailProperties` |
| `BrevoEmailProvider` | Cliente HTTP mínimo de Brevo: cabecera `api-key`, sin redirecciones, límites de tiempo y de tamaño de respuesta | `MailProperties`, `ObjectMapper` |
| `MailConfig` | Valores vigentes (`provider`, `fromAddress`, `fromName`, `replyTo`, `brevoApiKey`); `missing()`, `isConfigured()`, `withProposed(...)`; `toString()` sin la clave | — |
| `MailConfigProvider` | Lee los ajustes cifrados; con la BD de ajustes caída devuelve «sin configurar» | `PlatformSettings` |
| `MailException` | Fallo de un proveedor, con el HTTP recibido y `transientFailure()` | — |
| `RoutingEmailSender` | Implementa `EmailSender`: elige el proveedor en cada envío y lo entrega al despachador | `MailConfigProvider`, proveedores, `MailDispatcher` |
| `MailDispatcher` | Cola en memoria acotada con un número fijo de trabajadores (§6) | `MailProperties` |
| `MailTester` | «Probar conexión» y «Enviar correo de prueba», **síncronos** y sin pasar por el despachador | `RoutingEmailSender` |
| `PlatformMailController` | `/api/platform/settings/mail` (solo `PLATFORM_ADMIN`) | `PlatformSettings`, `MailConfigProvider`, `MailTester` |

`LoggingEmailSender` y su test desaparecen de `platform.internal`: su lógica pasa a `LogEmailProvider` con los mismos tests (cuerpo omitido con `log-body=false`, aviso al arrancar).

**Añadir otro proveedor (p. ej. SES)**: una clase `@Component` que implemente `EmailProvider`, sus claves en `SettingKeys.MAIL` y `SettingRegistry`, y el valor permitido en la validación de `mail.provider`. Nada más cambia.

## 4. Ajustes de plataforma (`SettingKeys.MAIL`)

| Clave | Secreto | Obligatoria con Brevo | Validación |
|---|---|---|---|
| `mail.provider` | no | no (vacío = `log`) | `log` o `brevo` |
| `mail.from_address` | no | sí | dirección simple (`local@dominio.tld`), sin nombre ni separadores |
| `mail.from_name` | no | no | ≤ 100 caracteres, sin caracteres de control (evita inyección de cabeceras) |
| `mail.reply_to` | no | no | igual que `from_address` |
| `mail.brevo.api_key` | **sí (AES-GCM)** | sí | sin espacios, 16–256 caracteres |

Propiedades de arranque (`app.mail`, no editables en el portal): `log-body` (prod: `false`), `brevo.api-base-url` (por defecto `https://api.brevo.com/v3`; **https obligatorio salvo `localhost`/`127.0.0.1`**, validado al arrancar porque la clave viaja en cada petición), `brevo.connect-timeout` 5 s, `brevo.request-timeout` 10 s y, para el despachador, `send.workers` (por defecto 8), `send.queue-capacity` (por defecto 2000) y `send.shutdown-wait` (por defecto 10 s).

## 5. API del portal (`/api/platform/settings/mail`, `PLATFORM_ADMIN`, `@ConditionalOnProperty admin-api-enabled`)

- `GET` → `{ fields[], provider, configured, missing[] }`. Los secretos nunca llevan valor: solo `set` y los 4 últimos caracteres.
- `PUT` → cuerpo con campos opcionales. Ausente = sin cambio; en blanco = borrar (no secretos) o conservar (secreto). Si el resultado dejara incompleto el proveedor elegido: `422` con `missing` (claves que faltan) y **no se guarda nada**.
- `POST /test` → cuerpo opcional `{ settings?, sendTo? }`. Los valores propuestos no vacíos se superponen a los guardados; **no se guarda nada**. Siempre verifica la clave contra Brevo (`GET /account`, sin enviar); si viene `sendTo` (validado como dirección), envía además un correo de prueba real. Devuelve `{ ok, step, message, elapsedMs }` con `step` ∈ `config` · `verify` · `send` · `done`. Cada prueba queda en `platform_audit` con `provider`, `ok`, `step`, `send` y `ms`, **nunca valores ni claves**.

Mensajes de error de Brevo traducidos al administrador: 401 («clave rechazada **o IP del servidor no autorizada**»: Brevo devuelve 401 con una clave correcta si hay *Authorized IPs* activas), 400 (mensaje rechazado, con el motivo de Brevo recortado a 200 caracteres), 402/403 (la cuenta no permite el envío), 429 (límite de tasa) y sin respuesta (no se pudo conectar o se agotó el tiempo).

## 6. Envío y fallos

**Entrega no bloqueante.** `RoutingEmailSender.send` valida que el proveedor elegido esté completo (si no, lanza `MailException` en el acto: el llamador lo captura como hoy) y entrega el mensaje al `MailDispatcher`, **volviendo de inmediato**.

Motivo: `PasswordResetService` envía tras el commit y solo si la cuenta existe y está activa. Con un proveedor real, un envío síncrono haría la respuesta de «olvidé mi contraseña» más lenta para correos existentes que para inexistentes (enumeración de cuentas por tiempo), y el alta de una institución quedaría retenida hasta 10 s esperando a Brevo.

**`MailDispatcher`.** Cola en memoria de capacidad acotada (`send.queue-capacity`) atendida por un número fijo de trabajadores (`send.workers`) sobre hilos virtuales:

- **Paralelismo acotado, no ilimitado.** Un lote grande (p. ej. 1000 correos de un resumen del foro) se envía en paralelo con `workers` envíos a la vez. Con 8 trabajadores y unos 200 ms por llamada son del orden de 40 correos por segundo, es decir, unos 25 s para 1000 (estimación a medir, no garantía). La cota protege a Brevo de un 429 y al servidor de abrir cientos de conexiones.
- **Nada se descarta mientras haya sitio.** Los correos que superan a los trabajadores esperan en la cola. Solo si la cola está llena (más de `queue-capacity` pendientes) el correo **se descarta con un aviso en el log**, coherente con «si falla, no se envía». Un lote de 1000 cabe sin pérdida.
- **Sin garantías de durabilidad.** Si el proceso se apaga, los correos pendientes se pierden salvo los que terminen dentro de `send.shutdown-wait`. Con varias instancias, cada una tiene su propia cola.
- **Un fallo no afecta a los demás.** Cada envío captura su excepción; un 4xx/5xx/429/tiempo agotado se registra una vez con el tipo de fallo y el destinatario enmascarado (`a***@dominio`), sin reintento.

**Situaciones de fallo:**

| Situación | Qué ocurre |
|---|---|
| Brevo no responde, 5xx o 429 | Aviso en el log, sin reintento |
| 4xx (clave, remitente, IP) | Aviso en el log; el administrador lo ve al probar desde el portal |
| Proveedor elegido incompleto | `MailException` inmediata al enviar («falta mail.from_address, …»); nunca cae al log |
| BD de ajustes caída | Se trata como «sin configurar»: proveedor `log` |
| Cola llena | Descarte con aviso |
| Guardado que dejaría incompleto el proveedor | `422`, no se guarda |

`MailTester` y `RoutingEmailSender.provider(config)` usan el proveedor **directamente y en la misma hebra**, para devolver al administrador el resultado real.

## 7. Seguridad

- La clave se guarda cifrada (`SettingsCipher`), no se devuelve en ninguna respuesta, no se escribe en logs ni en auditoría, y `MailConfig.toString()` la oculta.
- `from_name` y las direcciones se validan contra caracteres de control y saltos de línea (inyección de cabeceras).
- El cuerpo del correo (con enlaces de restablecimiento) solo se registra en modo `log` y con `app.mail.log-body=true`; en producción está en `false`.
- La URL de la API de Brevo exige https (salvo bucle local) y las redirecciones están desactivadas.
- El destinatario se enmascara en los logs de fallo.
- Los endpoints son solo del superadministrador, con la protección `admin-api-enabled` que ya usan los demás.

## 8. Interfaz del portal (`/console/settings/mail`)

Nueva entrada «Correo» en el menú de plataforma, con el patrón de la pantalla de Bunny (`page.tsx` en servidor, formulario cargado en diferido, `useApiForm`):

- Aviso permanente mientras el proveedor sea `log`; aviso con lo que falta si el proveedor elegido está incompleto.
- Tarjeta de estado («Enviando por Brevo» / «Solo registro»).
- Selector de proveedor (`RadioGroup`), remitente (dirección, nombre, responder a) y clave en un campo de contraseña sin autocompletar (solo visible con Brevo).
- «Probar conexión» y «Enviar correo de prueba» (con su campo de destino).
- Guía de configuración en Brevo: autenticar el dominio con los registros DNS (código de Brevo, DKIM, DMARC) en Cloudflare, crear el remitente, generar la clave y añadir la IP del servidor si hay *Authorized IPs*.
- Un 422 con `missing` marca los campos que faltan. Textos en `es` y `en`; accesibilidad verificada con la prueba automática.

## 9. Pruebas

- **Proveedores (unitarias, con `FakeBrevo`, servidor local):** cuerpo y cabeceras de Brevo, remitente/destinatario/asunto/texto/respuesta, omisión de nombre y `replyTo`, 401/400/429/5xx, sin red y tiempo agotado, `verify` sin enviar, mensajes sin la clave; `LogEmailProvider` con y sin cuerpo.
- **Enrutado:** cambio de proveedor en caliente, proveedor incompleto (falla, no cae al log), proveedor desconocido.
- **`MailDispatcher`:** `send` vuelve antes de terminar el envío; un lote mayor que `workers` pasa por la cola y **se entrega completo**; con la cola llena se descarta con aviso y sin propagar la excepción; un fallo no afecta a los demás; al apagar espera a los envíos en curso hasta `shutdown-wait`; el paralelismo observado nunca supera `workers`.
- **Controlador (integración):** solo superadministrador, secretos cifrados y sin eco, validaciones (proveedor, direcciones, nombre con salto de línea), `422` con `missing`, probar no guarda ni envía sin `sendTo`, auditoría sin claves.
- **Contrato con la plataforma:** `ModularityTest`; recuperación de contraseña y alta de institución siguen en verde. `RecordingEmailSender` (síncrono, `@Primary` en tests) se mantiene para ellos.
- **Frontend (Vitest):** la clave no se pinta, solo se envía si se escribe, errores por campo con `missing`, resultado de la prueba, correo de prueba, accesibilidad.
- **Antes de dar por terminado:** typecheck, lint, suites completas y revisión de código con la skill correspondiente.

## 10. Despliegue y entrega

- Sin migración. Desplegar no cambia nada hasta configurar Brevo en el portal.
- `docs/deploy.md`: nueva sección con los pasos en Brevo (autenticar el dominio, crear remitente y clave, IP autorizada), en el portal, y la comprobación.
- Humo: `infra/smoke-mail.sh` (GET de la configuración tras redirigir el acceso, y prueba de conexión si se aporta credencial).
- Memoria del proyecto: ADR [[0035-correo-proveedor-intercambiable]] y [[0036-envio-asincrono-acotado-sin-cola-duradera]], `estado-actual`, `aprendizajes` y el índice.

## 11. Riesgos y puntos abiertos

- **Límites de Brevo.** Los límites de tasa y de envíos diarios dependen del plan; hay que medirlos y, si 8 trabajadores provocan 429, bajar `send.workers`. El envío por lotes de Brevo se evaluará con el foro.
- **Correos perdidos al apagar o reiniciar.** Aceptado por decisión del producto; si el foro necesita garantías (resúmenes importantes), se añadirá una cola duradera como pieza aparte, detrás del mismo `EmailSender`.
- **Entregabilidad.** Depende de autenticar el dominio (SPF/DKIM/DMARC) y de la reputación del remitente; la guía lo cubre, pero no se puede verificar desde la plataforma.
- **Varias instancias.** Cada instancia tiene su cola y sus trabajadores; con `app` ×2 el paralelismo máximo hacia Brevo es el doble.
