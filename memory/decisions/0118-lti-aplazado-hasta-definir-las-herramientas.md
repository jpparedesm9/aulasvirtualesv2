---
tipo: adr
estado: aceptada
fecha: 2026-11-14
tags: [decision, frente-e, lti, hoja-de-ruta, aplazado, a-discutir]
---

# ADR-0118: LTI 1.3 queda aplazado hasta definir qué herramientas se quieren conectar

## Contexto

La [[0105-hoja-de-ruta-de-requisitos-tecnicos-y-calificador-primero]] ponía como entrega 4 del frente E: LTI 1.3 como plataforma, con lanzamiento OIDC, Deep Linking y devolución de notas (AGS) al calificador; la lista de participantes (NRPS) quedaba para después. «Cumplido» significaba: un administrador registra una herramienta, un docente la añade a un curso, el estudiante entra sin volver a identificarse y la nota vuelve al calificador.

Al empezar el diseño (2026-11-14), tras desplegar SCORM en `v2.7.0` ([[0117-scorm-contenido-en-dominio-aparte-y-nota-calculada]]), quedó abierta la pregunta que más cambia lo que se construye: **qué herramientas concretas quieren conectar las instituciones en el primer uso**. El usuario respondió que esta parte «no está tan bien definida» y pidió anotarla como característica a discutir más adelante, solo en la memoria.

## Decisión

- **LTI 1.3 no se diseña ni se construye ahora.** Pasa a ser una característica **a discutir**, sin fecha.
- La tarjeta 2 de la hoja de ruta («xAPI y LTI 1.3») queda **sin cumplir en su parte de LTI** hasta retomarla.
- No se escribe spec ni plan. Lo averiguado al empezar queda abajo para no repetir el trabajo.

## Lo que hay que decidir al retomarlo

Cada respuesta cambia el diseño:

1. **Qué herramientas** (por nombre) se quieren conectar primero. Esto define todo lo demás.
2. **Quién registra la herramienta:**
   - el dueño de la plataforma, para todas las instituciones;
   - el administrador de cada institución;
   - el docente en su curso.
   Moodle lo admite a nivel de sitio y de curso.
3. **Registro manual o dinámico.** En el dinámico, la herramienta se autorregistra con un enlace de un solo uso. Depende de lo que soporten las herramientas elegidas.
4. **Cómo se abre:** incrustada en el aula o en una ventana nueva. Muchas herramientas fallan incrustadas en Safari y Chrome por el bloqueo de cookies de terceros; la ventana nueva es lo más fiable, pero cambia la experiencia.
5. **Cuánto pesa el Deep Linking**, en el que el docente elige el contenido dentro de la herramienta. Algunas herramientas lo necesitan para cualquier cosa útil.
6. **Si hace falta la lista de participantes (NRPS)** desde el principio.

## Lo que ya se sabe (recon del 2026-11-14)

- **Código:** no hay nada de LTI.
  - El calificador ya recibe notas de cualquier actividad por el puerto común `grading`, el mismo que usan tareas, cuestionarios y SCORM, así que AGS entraría por ahí.
  - Existe un JWKS (`auth/internal/web/JwksController`, `/.well-known/jwks.json`), pero es el de las sesiones propias. Para firmar los `id_token` de LTI conviene una clave aparte, con su `kid` y rotación.
- **Diseño multiinstitución:** habría que decidir si cada institución es su propio emisor (`iss` = su dominio) o si hay un emisor de la plataforma con un `deployment_id` por institución. Los dominios propios de las instituciones influyen.
- **Moodle (referencia):**
  - `mod/lti` hace de plataforma, con registro de herramientas a nivel sitio o curso, manual o dinámico, Deep Linking, AGS con creación de columnas y NRPS.
  - El descubrimiento y el lanzamiento simulado están documentados en [[moodle-ejecucion-lti-descubrimiento]].
  - La lectura de código está en [[moodle-interoperabilidad-lti-oauth-estandares]].
  - Moodle además es «herramienta» (`enrol/lti`), que aquí sigue fuera de alcance según la hoja de ruta.
- **Alcance ya fijado por la hoja de ruta:**
  - «compatible con LTI 1.3», no «certificado» (la certificación de 1EdTech es de pago);
  - LTI como herramienta, fuera.

## Consecuencias

- La tarjeta 2 solo se podrá afirmar a medias mientras LTI siga aplazado.
- El frente E sigue con E5 (xAPI) si el usuario lo confirma. xAPI tiene la misma duda de fondo: qué herramienta externa enviaría sentencias.
- Retomarlo empieza por la pregunta 1 de la lista, dentro de un diseño nuevo (brainstorming → spec → plan).
- Queda en el [[backlog]] como «a discutir».
