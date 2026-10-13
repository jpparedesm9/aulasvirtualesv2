---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, material, progreso, frontend, aula]
---

# ADR-0051 — Aula del estudiante: ruta propia a pantalla completa

## Contexto
El visor del material vivía dentro de la pestaña Contenido de la ficha del curso ([[0026-modelo-material-curso]]): poco espacio, índice mezclado con la edición y sin una forma clara de «continuar donde lo dejé». Con el progreso del estudiante ya registrado ([[0050-progreso-del-estudiante-latido-y-servidor]]) hacía falta un espacio de estudio dedicado.

## Decisión
- **Ruta propia `/courses/{id}/learn`** a pantalla completa, con **modo foco** en el shell del tenant (cabecera mínima, sin navegación lateral). Contenido a 2/3 y índice a 1/3; en móvil el índice pasa a un panel inferior abierto con «Contenido del curso».
- **La pestaña Contenido de la ficha pasa a ser una portada**: progreso, botón «Continuar» y la lista del material. Los enlaces antiguos `/courses/{id}?item=&t=` redirigen al aula para el estudiante matriculado; quien edita con un `?item` válido pasa a `/learn?…&preview=1` mediante `router.replace` en `ContentTab` (un ítem desconocido le deja el editor).
- **Búsqueda por título restaurada** en la portada (`CourseHome`, `filterByTitle`, insensible a acentos; las coincidencias abren todas las secciones).
- **Sin pestañas Resumen/Comentarios por ahora.** El panel de comentarios ya vive dentro de `VideoPlayer`, así que duplicarlo en pestañas no aportaba; queda en [[backlog]].
- **Visor antiguo retirado**, no conservado tras un flag.
- **Ítem inicial latcheado.** El ítem de arranque (parámetro `?item=` o regla «Continuar») se fija cuando ya se resolvieron el material y el progreso. Sin ese latch, los ítems que se completan al abrir (archivo, enlace) movían el objetivo de «Continuar» y producían una cascada de autocompletado. **Regla de re-latch:** solo se vuelve a fijar cuando ni el ítem elegido a mano ni el inicial siguen en el material (p. ej. el docente lo oculta); así un refetch no encadena finalizaciones.
- **Miniaturas** de YouTube y Bunny por URL https; las de S3 (archivos y vídeo propio) muestran un marcador hasta que haya miniaturas reales. Si la imagen falla (`onError`) también cae al marcador.
- **Cambio de ítem sin recarga del servidor:** estado local más `window.history.replaceState`; el enlace compartido refleja el ítem al recargar.

## Consecuencias
- Bundle: `/tenant/courses/[id]/learn` pesa 251 KB gzip y la ficha 290 KB, ambos bajo el límite de 300 KB ([[0010-frontend-accesibilidad-presupuesto]]).
- Las miniaturas de Bunny las bloquea la CSP mientras `MEDIA_CDN_ORIGINS` siga vacío en producción (cae al marcador); ver [[aprendizajes]].
- Pendientes y menores diferidos en [[backlog]]; despliegue y estado en [[estado-actual]].
