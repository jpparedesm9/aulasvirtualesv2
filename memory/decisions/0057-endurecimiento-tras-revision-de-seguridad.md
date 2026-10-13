---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, seguridad, backend, respaldos, auth, correo, video, matricula]
---

# ADR-0057 — Endurecimiento tras la revisión de seguridad del backend

## Contexto
Dos scans de seguridad del backend (2026-10-11 y 2026-10-13) dejaron 11 hallazgos altos y medios. Tres se corrigieron sin decisión de producto (dominios, `HostNormalizer`, firma TUS; ver [[estado-actual]]). Los otros ocho tenían un arreglo técnico claro pero cambiaban comportamiento visible, así que el panel de verificación rechazó parchearlos sin una decisión del dueño. Este ADR recoge esas decisiones.

Raíz común de varios: **la restauración de respaldos es una frontera de confianza** ([[0024-respaldo-nativo-institucion]]). `BackupEngine.restoreTable` solo fuerza `tenant_id`; el resto de columnas las elige quien sube el paquete, y cualquier administrador de una institución auto-registrada puede restaurar.

## Decisión
- **Hashes de credenciales con coste acotado (F1, F5).** `PasswordHasher.matches` solo calcula si el hash guardado es `{bcrypt}` con coste 4–12 o Argon2 con parámetros no superiores a los que escribe esta aplicación (m=16384, t=2, p=1); lo demás no coincide nunca. La restauración rechaza entera (`BACKUP_INVALID`) un paquete con un hash fuera de esos límites en `app_user.password_hash` o `enrol_method.key_hash` (`BackupTable.withCredentialHashColumns`). Se rechaza en vez de anular porque un `key_hash` nulo abriría el curso.
- **La auto-matrícula prueba como mucho 5 claves por petición** (`MAX_KEY_CHECKS_PER_REQUEST`), en el orden de la interfaz. Con más de 5 métodos SELF con clave hay que enviar `methodId`.
- **Baja voluntaria: solo se cierra la suspensión (F4).** `selfUnenrol` no borra una matrícula suspendida ni una vencida cuyo método no sea `UNENROL` (403 si no queda ninguna que borrar); `selfEnrol` responde `ENROLMENT_CLOSED` si el usuario tiene una matrícula suspendida en el curso por cualquier método. **Se acepta** que un usuario activo pueda salir y volver antes de vencer para renovar el período: cerrarlo quitaba la baja voluntaria en cursos con duración.
- **GUID de Bunny canónico en todo uso con credenciales de plataforma (F8, F9).** Reproducción, firma de subida, consulta y borrado remoto exigen el GUID en minúsculas con su forma exacta; la restauración rechaza una fila `BUNNY` que no la cumpla (`BackupTable.withRowValidator`). Cierra los trucos de firma por concatenación y las variantes de mayúsculas. **Se descartó** el registro de propiedad solo de servidor: rompía la restauración entre instalaciones que comparten biblioteca ([[0027-video-bunny-subida-directa-reproduccion-firmada]]). **Queda abierto** reclamar el GUID exacto de un vídeo huérfano en Bunny.
- **Freno de login del superadministrador con direcciones reconocidas (F6, F7).** En base de datos (migración `V26`, tablas `platform_login_address` y `platform_login_attempt`): los intentos desde direcciones no reconocidas comparten un contador por cuenta (5 en 30 min, luego 429 con `Retry-After` sin evaluar la contraseña); una dirección queda reconocida 90 días tras un login correcto desde ella y no sufre ese cierre, pero deja de estarlo tras 5 fallos seguidos. Correos inexistentes hacen el mismo trabajo (hash señuelo) y se frenan igual. Configurable en `app.platform.login-throttle` (`threshold: 0` lo desactiva). **Se descartó** el bloqueo duro por cuenta: con una sola cuenta y sin recuperación, cualquiera que conozca el correo dejaba fuera al administrador ([[0022-portal-superadmin-separado]]).
- **Correo crítico en carril propio, sin cuotas (F11).** `MailDispatcher` tiene dos colas servidas por los mismos trabajadores: la transaccional (restablecer contraseña, alta) va primero y los avisos no pueden ocuparla; la de avisos (`EmailSender.sendBulk`) conserva toda la capacidad, con subcolas por institución atendidas por turnos y un cupo por institución (un cuarto de la cola) cuando hay otras esperando. Si se llena se descarta el correo entrante, nunca uno ya aceptado. **Se descartaron** las cuotas por hora: recortaban anuncios legítimos. Modifica [[0036-envio-asincrono-acotado-sin-cola-duradera]]: ya no es una única cola.
- **Importación de matrícula con cuerpo acotado (F10).** El CSV se lee por trozos y se corta al pasar de 2.000.000 de caracteres; el JSON de la misma ruta se limita a 5 MB antes de que Jackson lo procese.

## Consecuencias
- **Despliegue:** Flyway 24 → 26 (`V25` dominios, `V26` freno de login). `platform-app` arranca con Flyway desactivado: la app pública debe migrar antes, o el login de plataforma responde 500. Actualizar todas las réplicas a la vez.
- **Primer login tras desplegar:** ninguna dirección está reconocida todavía; conviene entrar al portal enseguida. Desbloqueo de emergencia: `DELETE FROM platform_login_attempt` o `APP_PLATFORM_LOGINTHROTTLE_THRESHOLD=0`.
- Un hash guardado fuera de los límites deja de verificar y un respaldo que lo contenga ya no se restaura; lo mismo un GUID de Bunny con mayúsculas. Antes de desplegar conviene comprobar que no hay filas así en producción.
- La memoria máxima de correo en cola se duplica (dos colas de `queue-capacity`).
- Riesgos que siguen abiertos y aceptados: volumen de correo masivo a direcciones sin verificar (incluido el correo de bienvenida), multiplicación de cupos registrando instituciones, administrador en una dirección nunca usada durante un ataque sostenido, y los 31 hallazgos bajos de los reportes.
- La frase de [[0014-resolucion-host-dominios]] sobre el índice único de `hostname` queda sustituida: la unicidad es solo entre dominios verificados.
- Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]].
