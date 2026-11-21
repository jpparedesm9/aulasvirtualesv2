---
tipo: tarea
estado: pendiente
fecha: 2026-11-18
tags: [tarea, cobros, pagoplux, pasarela-local, investigacion, certificacion, ecuador]
---

# Integrar PagoPlux como procesador principal (junto a PayPal)

Estado (2026-11-19): **Plan 1 construido en la rama (tareas 1–16), sin integrar ni probar en el sandbox.** Faltan la fase 0 (trámites con PagoPlux), la **tarea 17 (sandbox y certificación)**, la revisión final de la rama, el merge y el despliegue (guía `docs/deploy.md` §54), y el **Plan 2 (recurrentes)**, que depende de las respuestas P0. Modalidad **«Ambas»** confirmada por el usuario (2026-11-18). Spec `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` · plan 1 `docs/superpowers/plans/2026-11-18-pagoplux.md` (17 tareas; se construye sin credenciales con dobles de prueba y la tarea 17 es la de sandbox) · rama `claude/pagoplux-integration-3f6602`. **Ola 1 de correcciones de la revisión independiente (2026-11-19, rama `claude/pagoplux-ola1-correcciones`, sin fusionar ni desplegar):** datos del pagador saneados (I1), pago en curso al recargar `/pagar` (I3), cuarentena de avisos ilegibles con 200 (I5, V61) y cuarta lista de la bandeja (I6); decisiones en [[0131-pagoplux-cuarentena-y-pago-en-curso]]. Quedan para el sandbox I2, I4, I7, I8 y las preguntas (las llaves del sandbox vienen en camino). **Ola 2 (desplegada apagada como `v2.15.0`, V62, 2026-11-19):** «Registrar aviso» y «Enviar a revisión» desde la bandeja, `PAGADO` de cuarentena fijados arriba y datos del pagador ([[0132-pagoplux-reconciliacion-desde-la-bandeja]]). **Ola 3 (2026-11-19, rama `claude/pagoplux-ola3-bandeja`, sin fusionar ni desplegar; V63, próxima etiqueta `v2.16.0`):** «Anular registro» de un aviso registrado y «Descartar» una fila de cuarentena ([[0134-pagoplux-anular-registro-y-descartar-cuarentena]]); el huérfano del cobro tardío de PayPal, que seguía, está construido en la rama `claude/paypal-cobro-tardio-huerfano` (apilada sobre esta, sin fusionar ni desplegar; [[0135-paypal-cobro-huerfano-sobre-membresia-cerrada]]). Estudio: [[pagoplux-estudio-de-integracion]] · decisión (propuesta): [[0125-pagoplux-procesador-principal-junto-a-paypal]] · contexto: [[estado-actual]] · pasarela actual: [[0061-paypal-subscriptions-y-webhook]].

## Fase 0 — Trámites con PagoPlux (sin código)
- [ ] **Responder la modalidad: «Ambas»** (pagos únicos y recurrentes).
- [ ] **Devolver el formulario sandbox** (`Formulario PagoPlux_V1_23_TEST.xlsx`): razón social, RUC, tipo de industria, teléfono, correo de notificaciones, dirección matriz y usuario administrador (cédula, correo del panel, teléfono con WhatsApp). Marcar además *Cobros recurrentes* y *Permiso Api de Pago*; decidir *Cobros internacionales*.
- [ ] **Pedir la documentación de la API REST** y **enviar las preguntas P0/P1** (borrador abajo).
- [ ] Pedir **tarifas** (por medio y tarjeta), **plazo y cuenta de liquidación**.
- [ ] Preguntar si se puede cobrar con **DeUna** vía PagoPlux (no figura en ninguno de los 5 PDF ni los 4 Excel entregados; pregunta 8 del borrador). Si no, valorar su propia API como proceso aparte.
- [ ] Redactar **términos y condiciones del establecimiento** y la **URL de anulación de suscripción**.
- [ ] Revisión **legal y tributaria**: un único establecimiento que cobra por varias instituciones, IVA y factura electrónica.

## Fase 1 — Decisiones nuestras
- [ ] Quién es el establecimiento (propuesta: la plataforma).
- [ ] Precios: ¿incluyen IVA?, cómo se parten base 0 / base 12.
- [ ] Casos adicionales del checklist (pasaporte, modal en inglés, recurrentes SÍ/NO según fase).
- [ ] Pasar [[0125-pagoplux-procesador-principal-junto-a-paypal]] a **aceptada** al resolver los P0.

## Fase 2 — Spec y plan (cuando haya respuestas)
- [x] Spec de diseño (`docs/superpowers/specs/2026-11-18-pagoplux-diseno.md`) y plan 1 de tareas (`docs/superpowers/plans/2026-11-18-pagoplux.md`).
- [ ] Decidir recurrentes: el Plan 1 usa **prepago por periodos** (se renueva pagando otra vez); la API de planes y los cobros automáticos son el **Plan 2**, que se escribe cuando lleguen las respuestas P0.

## Fase 3 — Implementación (Plan 1 hecho en la rama `claude/pagoplux-integration-3f6602`, 2026-11-19)
- [x] Ajustes `pagoplux.*` cifrados + pantalla en el portal (`/console/settings/pagoplux`; tarifas y modo de impuesto en el grupo de cobros; la pimienta `APP_PAGOPLUX_HASH_PEPPER` es una variable de entorno).
- [x] Pedido local (`payment_intent`, V60), constructor del objeto `data` en el servidor, saneo de parámetros; el importe lo fija el servidor.
- [x] Receptor del webhook (`/api/webhooks/pagoplux`): Basic Auth en tiempo constante, idempotencia por `(id_transaccion, state)`, validación de monto e identificación (HMAC), aparcado en la bandeja si llega sin pedido.
- [x] Endpoint de «reclamo» desde el navegador (`/api/public/pagoplux/claim`) y pantalla de retorno del alta pública de membresía.
- [x] Página de pago `/pagar` (en lugar de un `PagoPluxButton` suelto) con datos de facturación + selector de medio (PagoPlux / PayPal) en planes, paquetes y membresías.
- [ ] CSP por ruta de pago (orígenes descubiertos en el sandbox): **hecha la CSP confinada a `/pagar` con los orígenes por defecto y `PAGOPLUX_ORIGINS`**; faltan los orígenes reales y saber si el Paybox pide `'unsafe-eval'` (tarea 17).
- [x] Libro mayor, comisión y matrícula por membresía reutilizados con `provider` (paquetes, planes y membresías por periodo prepago).
- [x] Bandeja de revisión (`/console/billing/pagoplux`: vincular, descartar, liberar) y **reembolso manual solo de membresías** con asiento; columna «Proveedor» en los pagos del portal.
- [x] `FakePagoPlux` (backend) y pruebas (idempotencia, carreras, montos, autenticación) + e2e `frontend/e2e/pagoplux-checkout.spec.ts` con un Paybox simulado (`page.route`).
- [x] **Ola 1 (2026-11-19, rama `claude/pagoplux-ola1-correcciones`):** saneador común de parámetros del Paybox y `actor()` de plataforma; cuarentena `pagoplux_rejected_notice` (V61) con 200; cuarta lista «Avisos con otro estado»; 409 `PAYMENT_IN_PROGRESS` y reanudación de `/pagar` con `?intent=`; pantalla «verificando», foco, `beforeunload` y reclamo guardado en `sessionStorage`. Seguimientos en [[backlog]] («PagoPlux, ola 1: seguimientos»).
- [x] **Ola 2 (2026-11-19, desplegada apagada como `v2.15.0`):** V62 `resolved_at`; «Registrar aviso» (una fila `PAGADO` de cuarentena pasa a un aviso sin casar que solo «Vincular» liquida) y «Enviar a revisión» (un `CLAIMED` atascado); orden fijado y `UNKNOWN`; datos del pagador. Seguimientos en [[backlog]] («PagoPlux, ola 2: seguimientos»).
- [x] **Ola 3 (2026-11-19, rama `claude/pagoplux-ola3-bandeja`; fusionada a `main` el 2026-11-20 en `ef154325` y desplegada ese día como `v2.16.0`):** V63 `registered_event_id` y `discard_note`; «Anular registro» (borra un aviso registrado abierto y sin casar y reabre su fila: corregir es anular y registrar otra vez); «Descartar» una fila de cuarentena con nota (la nota solo se lee por SQL); «Descartar» un aviso registrado pasa a 409 y «Vincular» comprueba que el aviso siga existiendo; auditoría solo con ids. Despliegue y procedimientos en `docs/deploy.md` §54.9 y §54.10.

## Fase 4 — Certificación (**tarea 17 del plan; necesita usuarios y credenciales del sandbox**)
- [ ] Matriz manual en sandbox con las 25 tarjetas (éxito, sin cupo, expirada, bloqueada, par/impar) y flujos OTP (Diners) y 3DS (Visa).
- [ ] Conciliar con el panel (clientes y montos).
- [ ] Completar el **checklist web** (16 requisitos), enlace HTTPS de pruebas y usuario temporal.
- [ ] **Lo que la revisión final dejó para el sandbox (2026-11-19):**
  - [ ] **`id_transaccion`: entropía, longitud y formato.** Si es adivinable, un reclamo del navegador puede adelantarse al aviso de otro pagador (I8): entonces descartar el reclamo cuyo importe o identificación no coincidan con el aviso autenticado y seguir por el casado automático.
  - [ ] **Tipos JSON de `clientID` e `id_transaccion`:** hoy se exigen texto; un `clientID` numérico mandaría todos los pagos a `REVIEW` (sin identificación) y un `id_transaccion` numérico va a cuarentena (desde la ola 1; se guarda allí como texto y, si dice `PAGADO`, se responde 500).
  - [ ] **El texto exacto del estado de éxito** (hoy `PAGADO`, sin distinguir mayúsculas ni espacios) y el resto del vocabulario (`WARN` «Aviso PagoPlux … con estado «…»»).
  - [ ] **Nuestro 401 frente a 500 ante los reintentos de PagoPlux:** si un 4xx no se reintenta, revisar qué respuestas deben ser 500.
  - [ ] **RUC de sociedades** (tercer dígito 9 o 6, módulo 11; la spec §7 dice «cédula/RUC»): si el Paybox lo acepta, implementar el RUC societario y de entidades públicas en `EcuadorId` (I7: hoy una institución persona jurídica recibe 422).
  - [ ] **Pagadores con pasaporte o extranjeros:** qué identificación manda el Paybox y cómo casarla.
- [ ] **Lo que la ola 1 dejó para el sandbox (2026-11-19; comprobaciones en `docs/deploy.md` §54.5):**
  - [ ] **Política de reintentos de PagoPlux ante un 5xx** (cuántas veces, con qué espera, si se detiene): desde la revisión final de la ola (Ruling 6) un aviso autenticado pero ilegible cuyo `state` es `PAGADO` se guarda en cuarentena **y se responde 500** para que PagoPlux reintente (el resto de ilegibles sigue con 200). **Si reintenta sin fin**, acotarlo (p. ej. 200 a partir de N filas del mismo `id_transaccion`); **si no reintenta nunca**, la acción «Registrar aviso» de la bandeja ([[backlog]], prioridad alta) es la única vía con traza contable. Ajustar `WebhookService.rejected` y §54.4.
  - [ ] **Probar la cuarentena en el sandbox:** cuerpo vacío, no JSON, `{}` y `state` numérico con la credencial correcta ⇒ 200 y una fila en la bandeja, sin liquidar nada; un `PAGADO` con importe `"7,00"` o `id_transaccion` desmesurado ⇒ **500** y una fila «Posible pago sin aplicar»; sin credencial ⇒ 401; ráfaga de avisos ilegibles (200 o 500) sin 429 a un `PAGADO` válido.
  - [ ] **Verificar en un navegador real** que `history.replaceState` con `?intent=` no rompe el enrutador de Next 16 (solo se probó en jsdom) y que el aviso `beforeunload` aparece solo en «Procesando»; recargar `/pagar` en cada fase (formulario, Paybox abierto, tras pagar, procesando) y comprobar que nunca invita a pagar de nuevo con un `CLAIMED`/`SETTLING`.
  - [ ] **Confirmar si `id_transaccion` es único y opaco** entre pagadores y entre el sandbox y producción (I4; la clave de idempotencia y el casado lo suponen) y su longitud real (el webhook acepta hasta 128).
  - [ ] **Los vocabularios de `state` reales** (reversos, anulaciones, el «Aprobada» del panel): la lista «Avisos con otro estado» los muestra; decidir si alguno debe liquidar o revertir.
  - [ ] **Datos del pagador** con `&`, `=`, `{{7*7}}` o `<script>` (que ahora se quitan): el Paybox debe abrir y el pago casar. **Qué hace el Paybox con lo que el saneador deja pasar**, en nombre, dirección, teléfono, correo y `PayboxRename`: `+` (un `juan+pagos@gmail.com` se convertiría en espacio si construye una query sin codificar), `%`, `#`, `?`, `;`, comillas `"` y `'`, barra invertida y caracteres Unicode de formato (cero ancho, bidi); comprobar el pago, el correo de confirmación y lo que muestra el panel (`docs/deploy.md` §54.5, punto 5).
- [ ] **Probar en staging las dos acciones de la ola 3** («Anular registro», «Descartar» una fila, el 409 de «Descartar» sobre un aviso registrado y dos pestañas anulando a la vez; lista en `docs/deploy.md` §54.10) antes de habilitar PagoPlux en producción.

## Fase 5 — Producción (pasos en `docs/deploy.md` §54.2)
- [ ] Credenciales y `PayboxRemail` de producción; pruebas finales con Operaciones de PagoPlux.
- [ ] Webhook de producción registrado en el panel; despliegue con `deploy.sh` y humo.

## Borrador de respuesta a PagoPlux (NO enviado)

> [!warning] Primero el bloqueo del sandbox
> Las tarjetas de «Éxito» de la guía son rechazadas («Transacción no permitida», 2026-11-21): el correo corto para PagoPlux está en [[0009-correo-pagoplux-rechazo-sandbox]]. Este borrador general va aparte o después.

> [!example] Para revisar y completar antes de enviar
> **Asunto:** Integración Botón de pagos — modalidad y consultas técnicas
>
> Estimados, gracias por la documentación. Nuestra aplicación está hecha en Next.js/React y vende planes recurrentes, membresías recurrentes y paquetes de pago único; por eso la modalidad que contemplamos es **ambas (pagos únicos y recurrentes)**. Adjuntamos el formulario de usuarios sandbox completo.
>
> Para diseñar la integración necesitamos aclarar:
> 1. **API REST** (permiso «Manejo de API’s»): documentación para consultar una transacción por `id_transaccion`, crear/modificar/cancelar planes y suscripciones, reversos y registro de tarjeta, con URL de sandbox y producción.
> 2. **Webhook:** ¿puede incluir una referencia nuestra (eco de un campo del botón, de la descripción, del correo del pagador, del plan o del id de suscripción)? ¿Cuál es la cabecera exacta (`Authorization` o `Authentication`), la política de reintentos, el código HTTP esperado, el tiempo máximo, las IP de origen y la lista de eventos y valores de `state` (pago, recurrente cobrado o fallido, reverso, anulación, efectivo, transferencia)?
> 3. **Recurrentes:** ¿los planes se pueden crear por API? ¿Hay frecuencia anual? ¿Se puede fijar un importe distinto por suscripción (no solo el primer pago)? ¿Qué ocurre cuando un cobro falla y cómo se notifica? ¿Cómo se cancela o se pausa una suscripción y cómo se conoce el próximo cobro?
> 4. **Devoluciones:** además del reverso del mismo día hasta las 17:30, ¿hay reembolsos posteriores o parciales, y por API? ¿Cómo se notifican los contracargos?
> 5. **Modelo de establecimiento:** nuestra plataforma cobra en nombre de varias instituciones y luego les liquida. ¿Es aceptable con un único establecimiento? ¿Existen subcomercios o varios MID bajo un mismo RUC?
> 6. **Navegador:** ¿hay que registrar los dominios desde los que se carga el botón (usamos subdominios por institución y dominios propios)? ¿Qué orígenes usa el Paybox (script, iframe, XHR, imágenes, estilos y flujos 3DS/OTP) para ajustar nuestra política de seguridad de contenido? ¿Podemos servir jQuery 3.4.1 desde nuestro propio dominio?
> 7. **Comercial:** comisión por medio y tipo de tarjeta, plazo y cuenta de liquidación, tratamiento del IVA y si PagoPlux emite factura electrónica; límites mínimo y máximo por transacción.
> 8. **Medios y alcance:** efectivo (Facilito), BIMO y transferencia —activación y notificación del pago—, cobros internacionales, y si el sandbox simula recurrentes y reversos. Además, **DeUna** (la aplicación de pagos de Banco Pichincha): la documentación no la menciona; ¿se puede cobrar con DeUna a través de PagoPlux, bajo qué opción del Paybox («Billetera» o «Transferencia»), con qué activación, y cómo se notifica ese pago al webhook (mismos campos y `state` que la tarjeta)? Y la opción «Billetera» del Paybox, ¿qué medios incluye? Los manuales describen BIMO como «Criptomoneda»: ¿es correcto?
> 9. **Certificación:** qué flujos debemos demostrar con pagos recurrentes y si un cambio mayor posterior exige volver a certificar.
>
> Quedamos atentos.

## Relacionado
[[pagoplux-estudio-de-integracion]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[0131-pagoplux-cuarentena-y-pago-en-curso]] · [[0132-pagoplux-reconciliacion-desde-la-bandeja]] · [[0134-pagoplux-anular-registro-y-descartar-cuarentena]] · [[backlog]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]]
