---
tipo: adr
estado: aceptada
fecha: 2026-10-12
tags: [decision, frontend, landing, directorio, registro]
---

# ADR-0035 — Landing del apex con lanzador y directorio público de instituciones

## Contexto
`aulasvirtuales.cloud` es el punto de entrada de venta. La landing era un hero mínimo (`src/app/platform/page.tsx`). Se quería una portada de conversión, responsive, que muestre las instituciones inscritas cuando su administrador las marque como públicas (como Skool).

## Decisión
- La landing vive en `src/components/landing/` y la compone `src/app/platform/page.tsx`. Solo usa tokens y componentes del sistema de diseño (Geist, `accent`, escala de espaciado); sin fuentes nuevas ni estilos en línea (CSP).
- **Lanzador del hero:** nombre → subdominio en vivo con disponibilidad real (`public/slugs/{slug}/availability`) → `/register?name=&slug=&listed=1`. El asistente de registro arranca en el paso «Acceso» con esos valores.
- **Directorio:** contrato `GET /api/public/directory` → `{ items: [{ name, hostname, city, kind, courseCount }] }`, `kind` = `community.kind` (V16). La landing valida con zod, descarta elementos defectuosos, cachea 5 min y **nunca falla**: sin endpoint no muestra directorio ni el interruptor «Mostrar en el directorio».
- El registro envía `listed: true` opcional en `public/registrations`; mientras el backend no lo implemente se ignora.
- En `next dev` sin endpoint se usan datos de muestra (`SAMPLE_DIRECTORY`); nunca en producción.

## Consecuencias
- **Pendiente backend:** columna de visibilidad pública por institución (migración V17), `listed` en el registro, ajuste en `/admin/settings` y `GET /api/public/directory` (solo ACTIVE y listadas; sin datos personales).
- No se prometen funciones que v2 aún no tiene (clases en vivo, cobros, comunidad, IA al usuario final). El bento solo describe lo desplegado.
- Precios y pruebas sociales quedan fuera hasta tener datos reales.

Relacionado: [[0018-frontend-bff-cloudflare]] · [[0019-tokens-tema-v2]] · [[0010-frontend-accesibilidad-presupuesto]]
