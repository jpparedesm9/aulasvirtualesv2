---
tipo: adr
estado: aceptada
fecha: 2026-10-07
tags: [decision, frontend, accesibilidad, temas]
---

# ADR-0020: El texto de estado se deriva del token (`text-status-*-fg`); `fg-subtle` no se usa para texto

## Contexto
El E2E con axe (Task 15, WCAG 2.2 AA) reveló que los tokens del tema `aulas` no alcanzan 4,5:1 como **texto**: `fg.subtle` `#8c8c84` sobre blanco da 3,38:1 y los `status.*` (`#12b76a` sobre `#ecfdf3` = 2,48:1, etc.) quedan entre 2 y 3,8:1. Los mismos colores sirven bien como relleno, punto, anillo o icono. Cambiar los valores obligaba a una migración Flyway sobre los 5 temas del catálogo (y a revisar a mano cada paleta) y no cubría los temas que personalicen los tenants.

## Decisión
- Los colores de estado como **texto** usan utilidades nuevas `text-status-{success,info,warning,danger,xp}-fg`, definidas en `src/styles/tailwind.css` como `color-mix(in srgb, var(--status-*) 55%, var(--fg-primary))`: oscurece en temas claros y aclara en oscuros, para cualquier valor de tema. Rellenos, puntos y anillos siguen con `bg-/ring-status-*`.
- `text-fg-subtle` queda para iconos (3:1 basta); el texto (placeholders, pistas, kbd, grupos de la paleta de comandos) usa `text-fg-muted`.
- Los valores de los tokens del tema no cambian.

## Consecuencias
Sin migración y válido para temas de tenant. Limitación: la derivación no *garantiza* 4,5:1 para cualquier paleta arbitraria; el editor de temas no valida contraste (ver [[backlog]]). Complementa [[0010-frontend-accesibilidad-presupuesto]] y [[0019-tokens-tema-v2]].
