# Frente E, entrega 2 (cuestionarios): decisiones tomadas durante la ejecución

- Plan: `2026-11-13-frente-e-entrega-2-cuestionarios.md`.
- Spec: `../specs/2026-11-13-frente-e-entrega-2-cuestionarios-diseno.md`.
- Decisión de diseño: ADR-0116.

El usuario delegó el diseño del frente E. Estas son las decisiones que ni la spec ni el plan resolvían, en el orden en que se tomaron, cada una con lo que costaría si fuera incorrecta.

| # | Decisión | Coste si es incorrecta |
|---|----------|------------------------|
| 1 | La Tarea 1 cambió de forma mecánica las importaciones de certificados al puerto común y la Tarea 2 cambió el comportamiento. | La Tarea 1 tocó dos archivos de certificados. |
| 2 | La Tarea 3 (esquema) se hizo antes que la 2 (certificados). | Ninguno. |
| 3 | `GET /quizzes/{itemId}` es solo para el personal; el estudiante usa `GET /me`. | Un endpoint más en el cliente. |
| 4 | Borrar una categoría con preguntas devuelve 422 `notEmpty`. | Ninguno. |
| 5 | «Resultados» empezó como un componente provisional que la Tarea 14 reemplazó. | Un archivo que se reescribió. |
| 6 | Las restricciones de puntaje en V56 son `>= 0`; el servicio exige `> 0` salvo en «Descripción». | La regla vive en el servicio, no en la base. |
| 7 | Rechazo al cerrar, en este orden: pesos → actividades abiertas → sin calificar. El 409 trae las tres listas. | El código de error varía según cuál falle primero. |
| 8 | ★ Una columna oculta («nota después del cierre») deja la nota oficial **no definitiva** hasta el cierre general. | La nota oficial aparece «no definitiva» hasta el cierre. |
| 9 | El puntaje por defecto es mayor que 0 y hasta 100; «Descripción» vale 0. | Ninguno. |
| 10 | Barrido de imágenes de preguntas huérfanas (más de 24 h). | Un barrido diario más. |
| 11 | Tabla de tokens de importación dentro de V56, editada en su sitio porque no estaba desplegada. | Una base local con V56 necesita `flyway repair`. |
| 12 | Tolerancia de suma de fracciones: `0.00001` (repartos de 1/6 y 1/7 de Moodle). | Una suma de 0,99999 se acepta como 1. |
| 13 | `max-swallow-size` de 12 MB, para que el 422 de un archivo grande llegue al cliente. | Ninguno. |
| 14 | Casillas: entre 0 y 100 puntos; la de «Descripción» fija vale 0; las de azar siempre puntúan. | Ninguno. |
| 15 | Aceptadas: nota siempre visible tras el cierre (422 `marksAfterClose`); al azar no repite las fijas; PATCH con «ausente = sin cambio, null = borrar». | Una regla más al configurar. |
| 16 | Claves opacas por intento en todas las opciones, elementos y enunciados. | Una tabla de correspondencias por intento. |
| 17 | Aceptadas: comentario de hasta 10 000 caracteres; lista paginada; no se avisa `quiz.graded` con la nota oculta; recalificar solo toca los intentos enviados. | Las de ese paso. |
| 18 | Recalificar «Emparejar» compara también los textos de las respuestas. | Un arreglo de redacción en una respuesta no se puede recalificar. |
| 19 | Panel del personal en su propio módulo, cargado aparte. | Un archivo más. |
| 20 | Una pregunta archivada que ya estaba en la estructura se acepta al guardar. | Ninguno. |
| 21 | Se aceptó subir el límite de `/tenant/design`; después se volvió a 305. | Ninguno. |
| 22 | `to-grade` acepta `questionId` (calificar por pregunta, con azar). | Un parámetro más. |
| 23 | La vuelta atrás de §46 exige SUPERUSER o BYPASSRLS y aborta si algo queda. | Hay que operar con un rol de permisos totales. |
| 24 | ★ Tope de inicios de intento: 10 claves erróneas por minuto por persona y cuestionario; techo de 2000/min por IP (aprobado por el usuario el 2026-11-14). | Con N réplicas son N×10 fallos; un reinicio borra la cuenta. |
| 25 | Para después: carrera de FK que da 500 (reintentar funciona) y una persona dada de baja a mitad del intento. | Casos raros, sin daño a los datos. |
| 26 | Para después: cerrar sesión desde «sesión expirada» borra las respuestas no enviadas; cierre con un cuestionario programado más tarde u oculto; «Ordenar» de 2 elementos. | Casos de borde visibles para algunas personas (en el backlog). |

El resto de los menores pendientes están en `memory/tasks/backlog.md` y en los límites conocidos de `docs/deploy.md` §46.
