# Frente E, entrega 1 (calificador): decisiones tomadas durante la ejecución

Plan: `2026-11-12-frente-e-entrega-1-calificador.md`. Spec: `../specs/2026-11-12-frente-e-calificador-diseno.md`. ADR-0115.

El usuario delegó el diseño («propón lo que consideres mejor»). Estas son las decisiones que la spec y el plan no resolvían, en el orden en que se tomaron. Cada una dice qué cuesta si resulta equivocada. Las marcadas «reemplazada» se corrigieron después.

| # | Decisión | Coste si es incorrecta |
|---|----------|------------------------|
| 1 | Las pruebas de lectura (T6) crean el bloque cerrado y sus fotos directamente, sin esperar al cierre de T8. | Algo de preparación duplicada en pruebas. |
| 2 | V55 se corrige en su sitio (nunca se desplegó). | Una base local que ya aplicó V55 debe recrearse. |
| 3 | Un hijo al 0 % bajo «Porcentajes» no cuenta ni bloquea la nota definitiva. | Un curso puede verse definitivo con un ítem sin porcentaje pendiente (se marca «sin porcentaje»). |
| 4 | T3 se lanzó en paralelo a la revisión de T2 (archivos disjuntos). | Un commit mezclado, visible en revisión. |
| 5 | `AssignmentReturned` solo se publica si la devolución cambia algo visible. | Ninguno práctico. |
| 6 | Las equivalencias cualitativas cubren toda la escala, contiguas y con 2 decimales, desde 0. | La institución debe definir rangos hasta 0. |
| 7 | La colocación por fecha usa la zona de la plataforma (America/Guayaquil), no UTC. | Una lectura de propiedad. |
| 8 | ~~La plantilla se aplica al primer uso del libro.~~ **Reemplazada** por 8/15 revisada. | — |
| 9 | Los ítems manuales y cualitativos se pueden borrar; el historial conserva el registro. | Las notas borradas solo quedan en el historial. |
| 10 | Mover o borrar un hijo con peso de un padre «Porcentajes» exige los nuevos pesos en la misma petición. | El docente reparte los pesos en el mismo diálogo. |
| 11 | Se permite pasar a «Porcentajes» una categoría con solo tareas sin fila (quedan «sin porcentaje»). | Total «sin nota» hasta poner pesos. |
| 12 | Bloques hermanos no pueden solaparse en fechas. | La institución elige fechas distintas por bloque. |
| 13 | Publicar u ocultar en un bloque cerrado → 409; con plantilla fija, las fechas del bloque se bloquean. | El docente pide desbloquear para corregir una fecha. |
| 14 | Las escrituras de categorías respetan `version` (409 si está desactualizada). | Un campo más en las peticiones. |
| 15 | ~~La primera lectura materializa la plantilla aun en periodo cerrado.~~ **Reemplazada** por 8/15 revisada. | — |
| 16 | Las tareas aún no visibles para el estudiante quedan fuera de la nota oficial; quien no tiene foto de un bloque cerrado lo ve en vivo. | Los certificados no ven la nota de una tarea en borrador hasta publicarla. |
| 17 | La cuadrícula muestra estudiantes en cualquier estado de matrícula, filtrados por paralelo. | Aparecen suspendidos (marcados). |
| 18 | Se añadió la escala y nota mínima por curso (faltaba en el plan). | Dos columnas y un endpoint. |
| 19 | Si el curso cambia de escala, no hereda las equivalencias de la institución; si la institución prohíbe ajustes, el ajuste deja de aplicar. | Ese curso no muestra etiquetas cualitativas. |
| 20 | El aviso de pesos ignora las tareas sin fila. | Una categoría de solo tareas sin fila puede cerrarse con todo al 0 %. |
| 21 | ~~Una celda vaciada se borra.~~ **Reemplazada**: la celda vaciada se conserva vacía y su versión sigue subiendo (evita que una pestaña vieja pise una nota nueva). | Se acumulan filas vacías. |
| 22 | El historial de una celda lo ve `grades:viewall` y quien califica (por paralelo); quitar una exoneración no guarda motivo nuevo. | Cambio de un argumento. |
| 23 | La cuadrícula trae las celdas vacías (por su versión) pero los totales las tratan como ausentes. | Ninguno. |
| 24 | Una tarea fechada dentro de un bloque ya cerrado no entra en sus totales; se marca «añadida después del cierre»; cerrar fija las tareas del bloque. | Hay que reabrir para incluirla. |
| 25 | Una tarea con fila al 0 % también cuenta como «sin porcentaje». | Un bloque de tareas al 0 % cierra sin que cuenten. |
| 26 | Cerrar el curso cierra la raíz; reabrir un bloque de un curso cerrado exige reabrir el curso primero. | Reapertura en dos pasos. |
| 27 | Cerrar un bloque en un periodo ya cerrado → 409; el historial guarda una fila por celda fotografiada. | El historial crece personas × columnas por cierre. |
| 28 | Un bloque «Porcentajes» que perdió su tarea con peso muestra un aviso informativo, no bloquea el cierre. | Puede cerrarse tras ignorar el aviso. |
| 29 | La foto guarda qué columnas veía el estudiante al cerrar; «Mis notas» y el CSV oficial usan eso. | Una clave más en la foto. |
| 30 | Los oyentes de certificados usan `@EventListener` + savepoint (no hay tabla de eventos de Modulith). | Un fallo del oyente se contiene con savepoint, no con transacción aparte. |
| 31 | «Sin nota» definitiva da «en curso», nunca 0 % ni «no alcanza»; la nota mínima del certificado se propone desde la del curso, redondeada hacia arriba. | Quien está exonerado de todo nunca obtiene certificado de aprobación automático. |
| 32 | Importar CSV: celda vacía = sin cambio; sin control de versión (gana el último); separador detectado por la cabecera. | Para borrar una nota hay que usar la cuadrícula; una importación puede pisar una edición hecha después de la vista previa. |
| 33 | Regenerar un certificado conserva la nota con que se emitió. | Tras una recalificación legítima hay que reemitir. |
| 34 | Si la plantilla del certificado ocultaba la nota al emitir, regenerar no la imprime; una tarea obligatoria «no entregada» solo en la foto de un bloque no resuelve la aprobación. | Reemitir; la persona entrega, se le exonera o pasa la fecha. |
| 35 | El CSV exporta decimales con coma; filas con problemas se omiten enteras; un archivo exportado se reimporta sin errores. | Cambio de una línea para usar punto. |
| 36 | `grades:viewall` puede exportar la vista completa; la importación acepta archivos marcados como Excel u octet-stream. | Auditores ven ítems no publicados en el CSV, como ya en la cuadrícula. |
| 37 | T11 se lanzó en paralelo a la re-revisión de T10 (archivos disjuntos). | Un commit mezclado. |
| 38 | La cuadrícula muestra nota oficial y vista previa lado a lado; enlace «Calificaciones» también en la cabecera del curso. | Una petición extra por cierre. |
| 39 | El formulario de escala y nota mínima del curso va en el panel de estructura. | Un formulario pequeño. |
| 40 | Archivos extra aceptados; los ajustes del curso devuelven también la escala y nota de la institución; «Aplicar la plantilla» siempre visible (explica si no hay). | Un botón que explica en vez de ocultarse. |
| 41 | Cerrar y reabrir también desde el panel de estructura, para quien solo tiene `course:update`. | El mismo diálogo en dos sitios. |
| 42 | El informe del cierre por periodo incluye nombres de curso; `period:manage` puede leer la plantilla; la cabecera consulta los roles para mostrar «Mis notas» al estudiante. | Un rol de periodos ve los bloques de la plantilla. |
| 8/15 revisada | La plantilla solo se aplica a cursos creados después de guardarla (oyente de creación de curso); los cursos existentes quedan en «Suma de puntos» sobre todas sus tareas. | Los cursos existentes deben aplicar la plantilla a mano. |
| 43 | Con el curso cerrado, una tarea obligatoria «no entregada» en la foto del curso resuelve la aprobación. | Quien entrega después del cierre del curso se decide igual por la foto. |
| 44 | A quien se matriculó después de cerrar un bloque se le puede calificar en ese bloque (solo a ellos). | Se editan celdas de matriculados tardíos en un bloque cerrado. |
| 45 | La plantilla se aplica dentro de la creación del curso. | Con una plantilla dañada en base de datos no se pueden crear cursos hasta arreglarla. |
| 46 | No hay segunda ronda de correcciones: quedan pendientes líneas de la guía §45 (ver abajo). | Un operador que siga §45 tal cual obtiene 0 filas en la consulta previa. |

## Pendiente de la revisión final (solo documentación, `docs/deploy.md` §45)

- La consulta previa al despliegue debe ejecutarse con `SUPERUSER` o `BYPASSRLS` (el dueño del esquema no basta con `FORCE ROW LEVEL SECURITY`); reutilizar la comprobación `pg_roles` de §42.
- §45 dice que a un matriculado tardío se le califica y exonera en un bloque cerrado; en la cuadrícula solo funciona la importación CSV (o la API).
- La restauración del SQL de vuelta atrás borra la tabla de respaldo sin avisar de las instituciones omitidas; conviene contarlas y quitar la sección con la app detenida.
- Consulta `missedInClosedRoot` con predicado no indexable (`i.id::text = c.key`); menor.
