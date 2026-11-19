---
tipo: tarea
estado: pendiente
fecha: 2026-11-18
tags: [tarea, cobros, pagoplux, pasarela-local, investigacion, certificacion, ecuador]
---

# Integrar PagoPlux como procesador principal (junto a PayPal)

Estado: **investigación y plan hechos, sin código.** Modalidad **«Ambas»** confirmada por el usuario (2026-11-18). Spec `docs/superpowers/specs/2026-11-18-pagoplux-diseno.md` · plan 1 `docs/superpowers/plans/2026-11-18-pagoplux.md` (17 tareas; se construye sin credenciales con dobles de prueba y la tarea 17 es la de sandbox) · rama `claude/pagoplux-integration-3f6602`. Estudio: [[pagoplux-estudio-de-integracion]] · decisión (propuesta): [[0125-pagoplux-procesador-principal-junto-a-paypal]] · contexto: [[estado-actual]] · pasarela actual: [[0061-paypal-subscriptions-y-webhook]].

## Fase 0 — Trámites con PagoPlux (sin código)
- [ ] **Responder la modalidad: «Ambas»** (pagos únicos y recurrentes).
- [ ] **Devolver el formulario sandbox** (`Formulario PagoPlux_V1_23_TEST.xlsx`): razón social, RUC, tipo de industria, teléfono, correo de notificaciones, dirección matriz y usuario administrador (cédula, correo del panel, teléfono con WhatsApp). Marcar además *Cobros recurrentes* y *Permiso Api de Pago*; decidir *Cobros internacionales*.
- [ ] **Pedir la documentación de la API REST** y **enviar las preguntas P0/P1** (borrador abajo).
- [ ] Pedir **tarifas** (por medio y tarjeta), **plazo y cuenta de liquidación**.
- [ ] Redactar **términos y condiciones del establecimiento** y la **URL de anulación de suscripción**.
- [ ] Revisión **legal y tributaria**: un único establecimiento que cobra por varias instituciones, IVA y factura electrónica.

## Fase 1 — Decisiones nuestras
- [ ] Quién es el establecimiento (propuesta: la plataforma).
- [ ] Precios: ¿incluyen IVA?, cómo se parten base 0 / base 12.
- [ ] Casos adicionales del checklist (pasaporte, modal en inglés, recurrentes SÍ/NO según fase).
- [ ] Pasar [[0125-pagoplux-procesador-principal-junto-a-paypal]] a **aceptada** al resolver los P0.

## Fase 2 — Spec y plan (cuando haya respuestas)
- [ ] Spec de diseño (`docs/superpowers/specs/…-pagoplux-diseno.md`) y plan de tareas.
- [ ] Decidir recurrentes: API de planes o prepago por periodos (fase 1 = pagos únicos).

## Fase 3 — Implementación (esquema, no definitivo)
- [ ] Ajustes `pagoplux.*` cifrados + pantalla en el portal.
- [ ] Pedido local (`payment_intent`), constructor del objeto `data` en el servidor, saneo de parámetros.
- [ ] Receptor del webhook (`/api/webhooks/pagoplux`): Basic Auth en tiempo constante, idempotencia por `id_transaccion`, validación de monto e identificación, aparcado si llega antes del reclamo.
- [ ] Endpoint de «reclamo» desde el navegador y pantallas de retorno.
- [ ] Componente `PagoPluxButton` + datos de facturación + selector de medio (PagoPlux / PayPal).
- [ ] CSP por ruta de pago (orígenes descubiertos en el sandbox).
- [ ] Libro mayor, comisión y matrícula por membresía reutilizados con `provider`.
- [ ] Bandeja de pedidos sin confirmar y reembolsos manuales con asiento.
- [ ] `FakePagoPlux` y pruebas (idempotencia, carreras, montos, autenticación).

## Fase 4 — Certificación
- [ ] Matriz manual en sandbox con las 25 tarjetas (éxito, sin cupo, expirada, bloqueada, par/impar) y flujos OTP (Diners) y 3DS (Visa).
- [ ] Conciliar con el panel (clientes y montos).
- [ ] Completar el **checklist web** (16 requisitos), enlace HTTPS de pruebas y usuario temporal.

## Fase 5 — Producción
- [ ] Credenciales y `PayboxRemail` de producción; pruebas finales con Operaciones de PagoPlux.
- [ ] Webhook de producción registrado en el panel; despliegue con `deploy.sh` y humo.

## Borrador de respuesta a PagoPlux (NO enviado)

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
> 8. **Medios y alcance:** efectivo (Facilito), BIMO y transferencia —activación y notificación del pago—, cobros internacionales, y si el sandbox simula recurrentes y reversos.
> 9. **Certificación:** qué flujos debemos demostrar con pagos recurrentes y si un cambio mayor posterior exige volver a certificar.
>
> Quedamos atentos.

## Relacionado
[[pagoplux-estudio-de-integracion]] · [[0125-pagoplux-procesador-principal-junto-a-paypal]] · [[backlog]] · [[0101-modelo-de-precios-v2-un-eje-todo-incluido-con-cupos]]
