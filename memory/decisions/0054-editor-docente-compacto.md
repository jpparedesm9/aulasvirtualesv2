---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, material, frontend, editor, docente]
---

# ADR-0054 — Editor del docente compacto

## Contexto
Tras el aula del estudiante ([[0053-aula-del-estudiante-ruta-propia]]) el editor de la pestaña Contenido seguía ocupando mucho espacio: secciones siempre abiertas, filas altas con botones siempre visibles y dos barras de cuota fijas. Subproyecto E de la serie del aula.

## Decisión
- **Una sola columna compacta**, no dos paneles (índice + detalle): el docente trabaja sobre la lista completa y evita el estado de selección y el espacio perdido en móvil.
- **Secciones plegables**, con el estado plegado persistido en `localStorage` por curso (hook de secciones plegadas); barra superior con resumen, «Plegar todo / Desplegar todo» y el interruptor «Ver como estudiante» (`ContentTab` se lo entrega al editor vía `trailing`; en vista previa va en su propia fila).
- **Cuotas plegadas a un resumen** (`QuotaSummary`): una línea con el porcentaje (`Math.floor`, para que 79,6 % no parezca 80 %); las barras se despliegan bajo demanda. **Los avisos en texto (80 %/100 %) siguen siempre visibles**, nunca solo por color ni dependientes del pliegue. `QuotaBar` ignora `statusText` si `hideStatus` está activo.
- **Fila de ítem compacta con miniatura** (`ItemThumb`) y acciones agrupadas.
- **`Reveal` con grupos con nombre** para mostrar las acciones de fila al pasar el ratón o enfocar, sin perder acceso por teclado.

## Consecuencias
- **Límite conocido:** no se puede arrastrar un ítem a una sección plegada; hay que desplegarla o usar «Mover a…».
- Bundle: ruta del curso 290 KB gzip, máximo 297 KB en `/tenant/design` (límite 300 KB, [[0010-frontend-accesibilidad-presupuesto]]).
- E2E: las barras de cuota ya no están visibles de entrada; hay que desplegar el resumen antes de buscar el `meter`.
- Pendientes en [[backlog]]; estado en [[estado-actual]].
