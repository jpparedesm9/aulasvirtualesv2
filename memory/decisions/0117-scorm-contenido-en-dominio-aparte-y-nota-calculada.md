---
tipo: adr
estado: aceptada
fecha: 2026-11-14
tags: [decision, frente-e, scorm, contenido-externo, cloudflare, r2, worker, calificador, certificados]
---

# ADR-0117: SCORM servido desde un dominio aparte por un Worker, con la nota calculada al pedirla

## Contexto

Es la entrega 3 del frente E ([[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]], [[0115-calificador-totales-calculados-dos-metodos-y-foto-al-cerrar]], [[0116-cuestionarios-foto-por-intento-y-puerto-comun-de-actividades]]). La hoja de ruta pide SCORM 1.2 y 2004: importar paquetes, registrar avance y enviar la nota al calificador.

El usuario delegó el diseño y eligió paquetes **con varios módulos**, con índice. Para el dominio de contenido eligió **`aulas-contenido.kiwikoders.com`**.

Spec aprobada: `docs/superpowers/specs/2026-11-14-frente-e-entrega-3-scorm-diseno.md`.

## Decisión

- **Actividad `SCORM` en un módulo propio.** Un ítem del material con tablas propias:
  - actividad;
  - paquete (versión y estado);
  - módulos (SCO);
  - intentos;
  - seguimiento por intento y módulo (CMI en `jsonb`).
- **El paquete se descomprime en R2 y lo sirve un Worker nuevo** en `aulas-contenido.kiwikoders.com`, un dominio registrable distinto de `aulasvirtuales.cloud`.
  - Los enlaces llevan un token HMAC **en la ruta**, por paquete, persona y origen del aula, válido 6 h.
  - La caché del borde no lleva el token.
  - `frame-ancestors` sale del origen firmado.
- **Una página contenedora en ese dominio ofrece la API SCORM** (`scorm-again`) y manda el avance al aula por `postMessage` (solo acepta el origen firmado). El aula lo guarda por el BFF con la sesión, con autoguardado por secuencia como los cuestionarios.
- **El `.zip` se conserva.** Cuenta en la cuota junto con lo descomprimido. Viaja en los respaldos con archivos y se reprocesa al restaurar.
- **La nota se calcula al pedirla:**
  - por intento: promedio, más alta, suma o módulos completados;
  - entre intentos: más alta, promedio, primero o último (la función pasa del módulo `quiz` al módulo `grading`).
  - Va al calificador por el puerto `grading`.
  - Los eventos `ScormGradeChanged` y `ScormAttemptFinished` alimentan los certificados.
- **Reemplazar el paquete no reinicia los intentos en curso:** siguen con su versión.
- **En desarrollo y en la e2e,** el backend sirve el contenido en `/api/dev/scorm/...`, solo con el perfil `dev`.

## Alternativas descartadas

- **El backend sirve los archivos:** sin caché en el borde y con carga en la JVM.
- **Motor comercial (SCORM Cloud):** costo por estudiante y datos en un tercero.
- **Subdominio de `aulasvirtuales.cloud`:** un paquete podría plantar cookies para todas las instituciones, porque las de sesión no llevan `__Host-`.

## Consecuencias

- ★ La zona `kiwikoders.com` tiene que estar en la cuenta de Cloudflare de los Workers.
- ★ Las demás aplicaciones de `kiwikoders.com` no deben fiarse de cookies de dominio: un paquete puede fijarlas, aunque no leerlas.
- ★ Los paquetes rara vez son adaptables. A menos de 768 px se avisa de que conviene usar pantalla completa o una computadora.
- Quedan en el [[backlog]]:
  - secuenciación de SCORM 2004;
  - AICC;
  - informe de interacciones;
  - abrir el paquete en una ventana aparte;
  - excepciones por estudiante.
