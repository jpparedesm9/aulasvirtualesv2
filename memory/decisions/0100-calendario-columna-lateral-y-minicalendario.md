---
tipo: adr
estado: aceptada
fecha: 2026-11-05
tags: [calendario, ux, minicalendario, layout, bundle]
---

# ADR-0100: Calendario: columna lateral izquierda con minicalendario

## Contexto
La pestaña Calendario del curso tenía los controles arriba y la tarjeta del curso («Abrir el aula») a la derecha, espacio perdido en esa pestaña. El usuario tomó Google Calendar como referencia y pidió un minicalendario para saltar rápido de día.

## Decisión
- **Columna de controles a la IZQUIERDA** (como Google, y porque se lee antes que la vista): «Nuevo evento», minicalendario, filtros «Mostrar» (Próximos / Entregas), «Suscribirse» (solo en `/calendar`, vía `onSubscribe`) y la zona horaria. Sticky en escritorio; en móvil va arriba y el minicalendario es un desplegable «Ir a una fecha».
- **`MiniCalendar`** (`courses/[id]/calendar/mini-calendar.tsx`): botones con `aria-pressed`/`aria-current`, foco itinerante, mes propio que sigue al día elegido. Sin rejilla ARIA (no choca con la del mes). Sin datos: no pide eventos.
- **Día elegido** (`picked`) en `CalendarTab`: la agenda arranca en él (rango `anchor → anchor+60d`), el mes lo marca (`MonthView.selectedDay`/`onDayChange`) y «Hoy» lo reinicia.
- **Ficha del curso:** en la pestaña Calendario (sin panel de gestión) `CourseView` no pinta `CourseRail`: el calendario usa todo el ancho. Las demás pestañas no cambian.

## Consecuencias
Presupuesto de `/tenant/courses/[id]` 315/321 KB (antes ~313). Descartado: filtro por curso en `/calendar` (el endpoint solo filtra por un `courseId`); puntos de eventos en el minicalendario (requeriría pedir el mes aparte).
