---
tipo: adr
estado: aceptada
fecha: 2026-12-06
tags: [decision, calendario, reuniones, nexora, computehub, realtimekit]
---

# ADR-0149: Reuniones con Nexora como segundo proveedor, sin grabar primero

## Contexto
[[0095-reuniones-realtimekit-grabadas-a-r2]] dejó las reuniones en la plataforma con Cloudflare RealtimeKit (0,002 USD por minuto-participante), desplegadas con el interruptor apagado en todas las instituciones y sin probar contra RealtimeKit real. El usuario decidió (2026-12-04, ADR 0019 de ComputeHub) usar **Nexora**, una videoconferencia propia sobre el SFU de Cloudflare que ComputeHub ofrece como servicio «Reuniones» (0,001 USD por minuto-participante). Nexora está desplegado solo en staging (`nexora-staging.kiwikoders.com`); producción de Nexora y del hub no existen.

Spec: `docs/superpowers/specs/2026-12-06-reuniones-con-nexora-diseno.md` (aprobada el 2026-12-06). Plan: `docs/superpowers/plans/2026-12-06-reuniones-con-nexora.md` (9 tareas, ejecutadas el 2026-12-06; ver «Estado de la implementación»).

## Decisión
Del usuario:
1. **Primero clases en vivo sin grabar** («Sin grabar primero»). La grabación llega con el diseño 4 de Nexora; mientras tanto, los eventos que necesiten grabar siguen con RealtimeKit.
2. **Tope de personas por sala:** 100 por defecto; si hacen falta más, **lo configura el operador en Nexora** (tarea `0017` del backlog de Nexora). AulasVirtuales no envía `maxParticipants` ni lo configura.

Mías, a revisar (con su costo si fallan, en la spec §9):
3. **Proveedor por evento** (`event.meeting_provider` admite `NEXORA`), con proveedor por defecto de la plataforma y anulador por institución, para empezar en `testing` y volver atrás cambiando un valor. Se descartaron sustituir de golpe (pierde la grabación sin vuelta atrás) y un interruptor global (no permite probar en una sola institución).
4. Interfaz `MeetingBackend` con dos implementaciones; id de Nexora en `event.meeting_ref` (no es uuid) y `event.meeting_id = event.id` para eventos Nexora.
5. Medición de minutos con `participantMinutes` de `meeting.ended` (dato real), idempotente por sesión (`event_meeting_session`); la asistencia de certificados sigue contando la entrada.
6. Conexión con solo la clave `nx_` (como el servicio de vídeo), webhook firmado con HMAC y recogida del secreto cada 10 minutos.

## Consecuencias
- Dos clientes conviven hasta que la grabación esté resuelta; después se retira RealtimeKit (código, ajustes, kit de ~585 KB y orígenes de la CSP).
- La sala con Nexora pesa ~39 KB frente a ~585 KB del kit.
- **Sin verificar:** nada contra Nexora real desde AulasVirtuales; en Nexora faltan el cobro en el hub, la prueba de corte, 100 personas, cámara real, Safari y móviles.
- No se despliega a producción hasta que existan el hub y Nexora de producción (claves nuevas); cada paso lo aprueba el usuario.

## Estado de la implementación
**Implementado en `main` el 2026-12-06; sin empujar, sin etiquetar, sin desplegar y sin probar nunca contra Nexora real** (todo se probó contra `FakeNexora` y pruebas de componentes). Commits (rango `91b3a631..d8f43732`, más el de documentación de la tarea 9):

| Tarea | Commit | Contenido |
|---|---|---|
| T1 | `1eacccad` | V66 (`meeting_ref`, `meetings_provider`, `event_meeting_session` con RLS), `EventStore` |
| T2 | `abc16b69`, `5db59687` | cliente `NexoraClient`, configuración, errores `MEETING_SERVICE_*`, `FakeNexora`; arreglo: 404 por código |
| T3 | `9de1ef91`, `f099f0f8` | ajustes de plataforma, «Probar» y «Conectar», recogida del secreto cada 10 min; arreglo: el refresco no crea la conexión |
| T4 | `e8b86646`, `d19024bd` | proveedor por institución y por evento; arreglo: dos errores hallados por pruebas de series |
| T5 | `2b0b442b` | `MeetingBackend` (RealtimeKit y Nexora), entrada, terminar/borrar remoto tras el commit |
| T6 | `5d51e985` | webhook firmado, cobro idempotente, conciliación en el barrido |
| T7 | `9cc3c5fa` | sala `<nexora-meeting>`, formulario del evento, CSP `NEXORA_ORIGINS` |
| T8 | `d8f43732` | página `/console/settings/nexora`, selector de proveedor en la institución |
| T9 | (este commit) | runbook `docs/deploy.md` §58 y memoria |

**Verificación final (2026-12-06, sobre `d8f43732`):** `./mvnw verify` (Docker/Testcontainers) ejecutó 5479 pruebas: **1 fallo, 0 errores, 0 omitidas**. El fallo es `MigrationHeaderTest.everyMigrationFromV40CarriesACompatHeader`: **`V66__nexora_meetings.sql` no lleva `-- compat: additive` en su PRIMERA línea** (empieza con dos comentarios; V65 sí la lleva). Era determinista (fallaba igual aislada) y venía de la tarea 1; ninguna prueba dirigida de las tareas 1 a 8 la corría. **Corregido en `da6c53df`** (`-- compat: additive` movida a la línea 1, y de paso `event_meeting_ref_ck` pasó a `meeting_provider IS NOT DISTINCT FROM 'NEXORA'`, con prueba). **Nuevo `./mvnw verify` completo sobre `da6c53df`: 5480 pruebas, 0 fallos, 0 errores, 0 omitidas, BUILD SUCCESS (21 min 41 s).** Las pruebas de Nexora (cliente, ajustes, webhook, barrido, entrada, eventos y sala) pasaron todas. Frontend: `pnpm test` 491 archivos y 5829 pruebas en verde; `pnpm typecheck` y `pnpm lint` limpios; `pnpm build` correcto y `node scripts/check-bundle.mjs` «Presupuesto OK» (`/tenant/meet/[eventId]` 768 de 840 KB: 182 iniciales y 586 perezosos). El aviso de fragmentos perezosos de `/tenant/(app)/courses/[id]/page` ya existía.

**Sin verificar:** una reunión real con Nexora (la comparación de minutos con «Uso y cobro»), la inserción del script con `strict-dynamic` sin nonce, la altura del elemento y el origen de Nexora en la CSP en un navegador real, más de 3 personas, y todo lo de Nexora y del hub ya listado en las consecuencias. Runbook y pasos (todos con aprobación del usuario): `docs/deploy.md` §58.

## Desviaciones y decisiones tomadas durante la implementación
Cada una con su costo si resulta equivocada.

1. **`meeting_id = event.id` para eventos Nexora** (la del punto 4, confirmada). Las marcas «en curso» y las entradas se llaman por `meeting_id`, que es `uuid`; el id `mtg_…` va en `meeting_ref`. *Costo si falla:* cambiar la clave obliga a migrar las marcas y a tocar `setLive`/`liveByMeeting` y las entradas; un evento no puede tener dos reuniones de Nexora a la vez (tampoco lo necesita).
2. **Las constantes `SettingKeys` pasaron de T3 a T2** (el escaneo previo vio que el proveedor de configuración de T2 las leía). *Costo:* ninguno funcional; entre T2 y T3 las claves existían sin estar en el registro.
3. **`http` permitido hacia `localhost` y `127.0.0.1`** en `NexoraConfig`/`NexoraProperties` (el `FakeNexora` escucha en `127.0.0.1`). *Costo:* un operador podría apuntar a un Nexora local sin TLS; la clave solo sale de la máquina. La sala, en cambio, exige `https`/`wss`, así que no conectaría.
4. **`provider` se añadió al `GET`/`PUT` de ajustes de Nexora (T3)** porque la consola (T8) edita el predeterminado de la plataforma. *Costo:* ninguno.
5. **`staleLive` solo devuelve eventos `REALTIMEKIT`; los de Nexora tienen su propia lista** (`staleLiveNexora`) y `clearStaleLive` no toca los Nexora con referencia: los apaga la conciliación solo cuando Nexora respondió y no queda sesión abierta. *Costo:* si Nexora queda sin configurar o inalcanzable, un evento «en curso» no se apaga solo (a propósito: no perder minutos cobrables). Sin este filtro, el barrido de RealtimeKit habría cobrado dos veces.
6. **El refresco del secreto solo recoge rotaciones de un secreto ya guardado** (arreglo de T3: la primera versión guardaba el primer secreto sin registrar la URL del webhook y dejaba `connected` en verdadero). *Costo:* si el operador nunca pulsa «Conectar», no hay webhook: la sala funciona, pero **no se marca «en curso» ni se cobran minutos** (la conciliación solo alcanza eventos ya marcados en curso). Por eso «Conectar» es un paso obligatorio del runbook (§58.4).
7. **Cambiar la clave de API borra el secreto de webhook guardado** (adición de T3 no pedida): el secreto era del inquilino de la clave anterior. *Costo:* hay que pulsar «Conectar» de nuevo tras cambiar la clave.
8. **404 por código, no por estado** (arreglo de T2): solo `404 NOT_FOUND` significa «reunión inexistente». *Costo:* si Nexora respondiera 404 sin código para una reunión borrada, el usuario vería 502 en lugar de que se recreara la reunión.
9. **Ordenar `clearMeeting` antes del `UPDATE` en `write()`** (arreglo de T4, hallado por pruebas): el `CHECK` `event_meeting_ref_ck` rechazaba el cambio de proveedor con la referencia aún puesta. *Costo:* ninguno; todo va en la misma transacción.
10. **Con `PLATFORM` en una serie, cada ocurrencia conserva su proveedor y las que no tienen toman el vigente de la institución** (arreglo de T4). *Costo:* la regeneración de series (cambio de regla, día o zona) sigue dándole a **todas** las ocurrencias futuras el proveedor de la fila editada; solo afecta a series con proveedores mezclados.
11. **Terminar y borrar la reunión remota ocurre tras el commit, en el hilo de la petición** (T5), con el mismo patrón que `deleteAssetsAfterCommit`; un fallo solo deja un aviso (id, ref y clase de la excepción). *Costo:* con Nexora caído, el guardado o borrado tarda hasta 15 s y la conexión de base de datos sigue ocupada; la reunión descartada con Nexora desconectado nunca se termina (vence sola); una reunión descartada solo se termina, no se borra, hasta que se borra el evento. Alternativa: un ejecutor asíncrono.
12. **La asignación de Nexora por institución comprueba que haya clave guardada**, no la configuración completa, porque `material` no puede depender de `calendar` (ciclo). La creación del evento sí usa `isConfigured()` (clave y URL válidas). *Costo:* se puede asignar con clave y sin URL; el error llega después como 409 `MEETINGS_NOT_CONFIGURED` al crear eventos. Además, apagar una institución asignada a Nexora da 409 si la clave se quitó.
13. **`PUT …/meetings` reemplaza todo el estado** (`enabled` y `provider` juntos), como el `PUT` de cupos. *Costo:* un cliente viejo que mande solo `enabled` borra el anulador; la consola nueva manda siempre ambos.
14. **`MeetingService` conserva el orden de comprobaciones de siempre** (visible, interruptor, cupo, configurado, ventana) y añade una guarda: si el proveedor de la fila cambió mientras se creaba la reunión, no crea nada (`MEETING_NOT_AVAILABLE`) en vez de provocar una violación del `CHECK` y una reunión huérfana. *Costo:* un reintento del usuario.
15. **`serverUrl` y `provider` en la respuesta de `join`**; la sala elige por `provider` y cualquier valor distinto de `NEXORA` va a RealtimeKit. *Costo:* un frontend anterior contra un evento Nexora abre la sala equivocada (por eso el orden del despliegue y la reversión de `docs/deploy.md` §58).
16. **Firmas de `onStarted`/`onEnded` ampliadas** (sesión, inicio, fin, referencia) para que una sesión tardía no apague una más nueva; `meeting_live_since` es el `startedAt` de la sesión, no la hora de recepción. `meeting.ended` y la conciliación también fijan `meeting_held_at`. *Costo:* la asistencia puede contar una sesión de una reunión ya descartada.
17. **Redondeo del cobro:** el webhook cobra `ceil(participantMinutes)` (dos decimales) y la conciliación `ceil(participantSeconds / 60)`. *Costo:* hasta un minuto de diferencia por sesión según el camino; hay que elegir una unidad.
18. **Agujero conocido del cobro:** `recordSession` (que marca la sesión) y `UsageMeter.addMeetingMinutes` (`REQUIRES_NEW`) no son atómicos: si el segundo falla tras el primero, el reintento de Nexora no vuelve a cobrar y esos minutos se pierden sin ruido. *Prioridad para la revisión final;* arreglo: indicador `metered` en `event_meeting_session` o una línea `ERROR` con el id de sesión.
19. **`event_meeting_session` queda fuera del respaldo** (registro de idempotencia del cobro; se añadió a la lista de exclusión de `BackupFlowTest`). *Costo:* tras restaurar una institución, una sesión ya cobrada solo se contaría otra vez si Nexora volviera a entregar su aviso (improbable).
20. **`connect` hace una sola llamada**; no se implementó `GET /v1/integration` (YAGNI). *Costo:* la consola no puede mostrar el estado del webhook en Nexora, solo que se guardó el secreto.
21. **Sala:** sin tiempo de espera de carga (si el script carga pero el elemento no se registra, la sala se queda en «cargando»), sin escuchar `joined`, el control de salida es un enlace con aspecto de botón; la salida `left` vuelve al evento al instante y las demás razones muestran el motivo. *Costo:* una persona atascada sin mensaje en ese caso raro.
22. **Formulario del evento:** crea con `PLATFORM` y solo envía proveedor al añadir reunión a un evento sin ella; **el texto «se graba automáticamente» sigue saliendo para instituciones Nexora** (falso, el formulario no conoce el proveedor). *Costo:* una expectativa errónea del docente; corregir en el seguimiento.
23. **Defecto de la tarea 1, ya corregido (`da6c53df`):** `V66` no llevaba `-- compat: additive` en la primera línea (ver «Verificación final»). *Costo:* se editó una migración sin desplegar (no se ha aplicado en ningún entorno real; solo una base local de pruebas que persista tendría que recrearse por la suma de verificación de Flyway).
24. **Atribución de commits:** T5 y T6 llevan `Co-Authored-By: Claude Opus 5.5` (el modelo que trabajó) y no el trailer indicado; aceptado.

Otros menores aplazados (no cambian el comportamiento descrito): `CHECK` de `meeting_ref` que deja pasar un proveedor `NULL` (usar `IS NOT DISTINCT FROM`), `DROP CONSTRAINT IF EXISTS`, sin pruebas del plazo total y de la respuesta demasiado grande del cliente, `FakeNexora` más permisivo que el real, comentarios en español que el cambio no tocó, entrar justo al cierre da 502 y no `MEETING_CLOSED`, la «Conectar» de la consola usa la clave guardada y no la escrita.

Relacionado: [[0095-reuniones-realtimekit-grabadas-a-r2]] · [[0099-grabaciones-se-publican-solas]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]] · [[0146-video-service-errores-de-computehub]] · [[estado-actual]]
