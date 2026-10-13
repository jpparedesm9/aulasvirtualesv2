# Aula del estudiante (subproyecto A)

Fecha: 2026-10-13 · Estado: spec para revisión · Parte 2 de 3 del rediseño de la pantalla del curso
(P progreso ✅ → **A aula del estudiante** → E editor del docente).

## Intención

Hoy el estudiante entra a la pestaña «Contenido»: una lista plegable de filas de texto; al abrir un ítem la lista
desaparece y hay que volver para cambiar de ítem. Hay varias pantallas de desplazamiento (cabecera, pestañas,
cuotas) antes del contenido, no hay miniaturas ni progreso visible, y no hay «continuar donde lo dejé».

A entrega un **aula a pantalla completa** al estilo Udemy: reproductor/contenido grande y un índice lateral con
miniaturas, duración y estado de progreso, para aprender sin desplazarse ni volver a una lista.

**Éxito:** el estudiante abre el curso, pulsa «Continuar» y llega al ítem donde iba; ve contenido e índice a la
vez; cambia de ítem con un toque; ve qué ha completado; las miniaturas de vídeo se ven.

## Decisiones tomadas

| Tema | Decisión |
|---|---|
| Disposición | **Opción A**: contenido ~2/3 a la izquierda, índice ~1/3 a la derecha; en móvil el índice es un panel inferior. |
| Ubicación | Ruta propia a pantalla completa `/courses/{id}/learn?item=<id>&t=<s>`, con cabecera mínima. |
| Pestaña Contenido (estudiante) | Pasa a **portada**: progreso, botón «Continuar» y lista de secciones con miniaturas; tocar un ítem abre el aula en ese ítem. |
| Docente | Conserva su editor. «Ver como estudiante» abre el aula en vista previa (banner, sin registrar progreso). |
| Miniaturas | YouTube y Bunny usan `thumbnailUrl`; vídeos S3 usan un **marcador** (icono + duración). Generar miniaturas reales para S3 queda fuera de A. |
| Backend | Sin cambios. Se usan `material` (vista de estudiante), `progress` (P) y `thumbnailUrl`/`durationSeconds` que ya vienen en el DTO. |

## Rutas y navegación

- `courses/[id]/learn/page.tsx`: Server Component que valida el curso y renderiza `ClassroomView`. Misma
  autorización que la ficha del curso (curso oculto ⇒ 404; sin permiso ⇒ 403 como hoy).
- Cabecera mínima: enlace «Volver al curso», título del curso, barra de progreso y botón «Continuar».
- **Compatibilidad de enlaces:** el backend genera `/courses/{curso}?item={ítem}&t={segundo}` (notificaciones de
  comentarios de vídeo, `ForumNotifier`). Para estudiantes, la ficha del curso con `?item=` **redirige** a
  `/courses/{curso}/learn?item=…&t=…`. Los editores mantienen el comportamiento actual (vista previa).
- `?item` desconocido o no visible se ignora y abre el primer ítem; `t` inválido se ignora (empieza en 0).

## Estructura de la pantalla

```
┌ Cabecera: ← Curso · título · [██░░ 38 %] · [Continuar] ─────────────┐
│ ┌ Contenido del ítem (≈2/3) ───────────┐ ┌ Índice (≈1/3) ─────────┐ │
│ │ Reproductor / archivo / enlace / foro │ │ Sección 1        2/3   │ │
│ │                                      │ │ ▭ Introducción  4:12 ✓ │ │
│ ├ Pestañas: Resumen · Comentarios ─────┤ │ ▭ Testing…      8:40 ● │ │
│ │ Anterior              Siguiente      │ │ Sección 2        0/2   │ │
│ └──────────────────────────────────────┘ └────────────────────────┘ │
└──────────────────────────────────────────────────────────────────────┘
```

- **Índice (`OutlinePanel`)**: secciones plegables con `hechos/total`; la sección del ítem actual se abre al
  entrar. Cada fila: miniatura, título, duración o tipo, y estado (hecho ✓ / en curso ● / pendiente ○). El ítem
  actual lleva `aria-current="true"` y se resalta.
- **Contenido (`ItemContent`)**: el cuerpo que hoy vive en `ItemViewer` (`ItemBody`) se extrae como componente
  reutilizable: vídeo (S3 nativo, Bunny, YouTube), archivo, enlace y foro. El progreso y la reanudación de P no
  cambian.
- **Pestañas**: *Resumen* (título, tipo y resumen de la sección) y *Comentarios* (el panel de comentarios de vídeo
  existente para vídeos S3; para el resto, enlace al foro de la actividad). Sin pestaña «Archivos» (YAGNI).
- **Anterior / Siguiente** sobre el orden de lectura de `flattenItems`; selección directa desde el índice.
- **Móvil (< lg)**: el índice no ocupa columna; se abre como panel inferior con el `Sheet` existente desde un
  botón «Contenido del curso».

## «Continuar»

`continueTarget(flatItems, progress)`:
1. El primer ítem **en curso** en orden de lectura (sin completar y con `position > 0`), si existe (el DTO de progreso no trae fechas, así que no se puede hablar de «el más reciente»);
2. si no, el primer ítem sin completar en orden de lectura;
3. si todo está completo, el primero (o el último visto).

Sin progreso (`tracked=false`, vista previa del docente) ⇒ el primer ítem.

## Miniaturas

`ItemThumb`: `<img>` con `thumbnailUrl` (YouTube: `https://i.ytimg.com/vi/<id>/hqdefault.jpg`; Bunny: URL del CDN);
`loading="lazy"`, relación 16:9, `alt=""` (decorativa, el título está en la fila). Sin URL, o si falla la carga
(`onError`), muestra el marcador: icono del tipo de ítem + duración. Archivo y enlace usan solo icono.

## Datos

Sin endpoints nuevos: `useCourseMaterial(courseId, 'student')` (secciones e ítems vivos), `useCourseProgress`
(`tracked`, `items[].completed/position`, `course.percent`). La barra de la cabecera usa `course.percent`; los
contadores por sección salen de `sections[]` del mismo DTO.

## Errores y estados

- Sin contenido publicado: `EmptyState` (el existente `emptyStudent`).
- Carga: esqueleto del layout (contenido + índice). Fallo: alerta con «Reintentar».
- Sin progreso disponible (error del GET): el aula funciona sin checks ni barra (el progreso nunca bloquea).
- Ítem en borrador o sección oculta: no aparece (la vista de estudiante ya lo filtra).

## Seguridad y configuración

- **CSP de imágenes:** `i.ytimg.com` ya está permitido; las miniaturas de Bunny dependen de `MEDIA_CDN_ORIGINS`
  de los Workers, hoy **vacío** en producción. Si se usan vídeos Bunny con miniatura, ese origen debe
  configurarse; mientras tanto el marcador cubre el fallo (`onError`).
- El aula no añade orígenes de marcos ni de scripts.
- La vista previa del docente no registra progreso (ya garantizado: `tracked=false` para quien edita).

## Accesibilidad

- Cabecera y contenido con landmarks (`header`, `main`, `nav` para el índice, `aria-label` propio).
- `aria-current` en el ítem actual; el foco pasa al título del ítem al cambiar; foco devuelto al botón del panel
  móvil al cerrarlo; navegación completa por teclado; estado del ítem con texto accesible (no solo color/icono).
- Respeta `prefers-reduced-motion` en el plegado de secciones.

## Pruebas

- **Unitarias:** `continueTarget` (con y sin progreso, todo completo, posición guardada); estados del ítem.
- **Componente:** `OutlinePanel` (apertura de la sección actual, contadores, `aria-current`, estados),
  `ItemThumb` (miniatura, fallo → marcador, solo icono), `ClassroomView` (cambio de ítem sin recargar,
  Anterior/Siguiente, panel móvil, `?item` desconocido, vista previa sin latidos).
- **Ficha del curso:** `?item=&t=` redirige al aula para estudiantes y no para editores.
- **Regresión:** `MaterialViewer`/`ItemViewer` actuales se mantienen para el docente («Ver como estudiante» pasa a
  abrir el aula; se decide en el plan si se conserva el visor antiguo detrás de un flag o se elimina).

## Fuera de alcance de A

Miniaturas reales para S3 (captura de fotograma al subir); editor compacto del docente (E); autoplay del
siguiente ítem, velocidad y notas; certificados; progreso por actividades calificadas.

## Riesgos y preguntas abiertas

- **Bunny + CSP:** confirmar `MEDIA_CDN_ORIGINS` real antes de contar con miniaturas de Bunny.
- **Redirección de enlaces antiguos:** hacerla en el servidor (sin parpadeo) y con `t` conservado.
- **Convivencia con E:** `OutlinePanel` e `ItemThumb` se diseñan sin dependencias del aula para que el editor del
  docente los reutilice.
- **Peso del bundle:** la ruta nueva debe respetar el presupuesto de 300 KB (carga diferida del índice móvil y de
  los reproductores, como hoy).
