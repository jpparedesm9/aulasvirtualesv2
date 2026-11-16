---
tipo: adr
estado: aceptada
fecha: 2026-11-16
tags: [decision, rendimiento, backend, pool, hikari, argon2, concurrencia, transacciones, matricula, contrasenas]
---

# ADR-0124: el hash se prepara antes de abrir la transacción y el tope de Argon2 es configurable con techo de 8

## Contexto

[[0123-lecturas-con-cache-sin-transaccion-y-argon2-con-tope]] sacó Argon2 de la transacción solo en el ingreso (`verifyPassword`) y puso un tope de cálculos a la vez. Quedaron dos restos, que el usuario pidió cerrar (2026-11-16, «Sí, cerrar Argon2»):

- **Hash con la conexión tomada** en el alta de cuentas, el cambio de contraseña, el enlace de restablecimiento, el alta pública de membresía y la automatrícula con clave. Con el tope, quien espera turno lo hace reteniendo una conexión de un pool de 8. Las pruebas escritas antes del arreglo lo confirmaron en los cinco caminos (`HashProbe`: `true` = conexión atada al hilo mientras se calcula).
- **Tope sin efecto en producción:** era `max(2, núcleos)` y el CT 103 enseña 48 núcleos. 48 cálculos a la vez por réplica no frenan nada.

Tres de los cinco llamadores abren su propia transacción antes de pedir el hash (`PasswordResetService.confirm`, `MembershipJoinService.joinNew`, `EnrollmentService.selfEnrol`), así que no bastaba con tocar `UserAccountService`.

## Decisión

- **`UserAccounts.preparePassword(raw)`** valida la política y calcula el hash sin abrir transacción (`SUPPORTS`) y devuelve un `PreparedPassword` opaco. `create(NewUser, PreparedPassword)`, `createPending(NewUser, PreparedPassword)` y `changePassword(UUID, PreparedPassword)` lo guardan sin calcular nada. `changePassword(UUID, String)` desaparece (no le quedaban llamadores). Solo vale el objeto que devuelve `preparePassword`: otra implementación de la interfaz se rechaza.
- **Quien llama prepara antes de abrir su transacción:** `TenantUserController.create`, `PasswordController.change`, `MembershipJoinService.joinNew` (tras el freno por IP y el plan de PayPal, antes de la transacción del alta) y `PasswordResetService.confirm`.
- **`PasswordResetService.confirm` deja de ser `@Transactional`:** mira sin gastarlo que el enlace sirve y que la cuenta está activa, prepara la contraseña y, en una `TransactionTemplate`, consume el token de forma atómica (repite la comprobación) y cambia la contraseña. Un enlace inventado, vencido o usado sigue sin costar un cálculo.
- **Automatrícula en dos pasos (`SelfEnrolment`):** `EnrollmentService.selfEnrol` decide en una transacción corta; si le falta saber si la clave vale para un método, lo devuelve sin escribir nada, `SelfEnrolment` calcula el Argon2 sin transacción y repite el paso con el resultado. Mismas reglas que antes (idempotencia, cupo, ventana, tope de 5 comprobaciones por petición, freno de 20 intentos por persona y método, que cuenta una vez por cálculo).
- **Tope de Argon2:** `app.security.password-hash-concurrency` (`APP_SECURITY_PASSWORD_HASH_CONCURRENCY`); 0 = automático: los núcleos que ve la JVM, nunca menos de 2 ni más de 8. El valor efectivo sale en el log al arrancar.

## Alternativas descartadas

- **`SUPPORTS` o `NOT_SUPPORTED` en el método que escribe, con una `TransactionTemplate` dentro:** la transacción interior es real, pero al no estrenar sincronización `isActualTransactionActive()` dice que no y un `@TransactionalEventListener` publicado dentro se descarta en silencio. Por eso la orquestación va fuera del bean transaccional (controlador, servicio sin anotación o `SelfEnrolment`) y `SUPPORTS` queda solo en `preparePassword`, que no escribe.
- **Calcular el hash dentro de `create`/`changePassword` antes de su propia transacción:** no sirve cuando quien llama ya trae la suya, que eran tres de los cinco casos.
- **Comprobar la clave de matrícula por adelantado contra todos los métodos:** gastaría cálculos (y contaría para el freno) en casos que hoy no calculan nada: ya matriculada, método lleno.
- **Sustituir el bean del hasher en un contexto de Spring de prueba:** cada contexto abre su pool y la suite ya roza el máximo de conexiones; `HashProbe` cambia el campo en los beans existentes.
- **Tope igual a los núcleos sin techo:** es lo que había; en un servidor compartido de 48 núcleos equivale a no tener tope.

## Consecuencias

- Ningún Argon2 de las réplicas `app` se calcula ya con una conexión tomada en los caminos concurridos; esperar turno no gasta pool.
- El tope pasa de 48 a 8 por réplica en producción: como mucho 128 MiB y 8 núcleos en hashes a la vez. Si un cálculo ronda los 50 ms (estimado, sin medir en ese servidor), un aula de 500 entrando a la vez tardaría unos 3 s en vaciar la cola. Ajustable sin recompilar.
- Varios confirm simultáneos con el mismo enlace válido calculan todos su hash y solo uno gana el consumo; los demás reciben `TOKEN_INVALID` tras pagar el cálculo. Solo puede provocarlo quien tiene un enlace válido y lo acota el tope: aceptado.
- La automatrícula con clave hace dos transacciones cortas en vez de una (unas pocas lecturas repetidas).
- Al crear una cuenta desde administración, una contraseña que no cumple la política se rechaza antes de mirar si el correo ya existe (antes al revés), y un alta duplicada gasta un cálculo.
- **Queda dentro de su transacción, a propósito:** poner la clave de un método de matrícula (`EnrollmentService.applySpec`: una docente configurando, sin ráfagas, y calcular antes obligaría a hacerlo antes de comprobar el permiso), el alta del administrador al crear una institución (`IdentityTenantInitializer`) y el cambio de contraseña de plataforma (`PlatformAccountService`, en `platform-app` con su propio pool).
