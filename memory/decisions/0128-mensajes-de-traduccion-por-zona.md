---
tipo: adr
estado: aceptada
fecha: 2026-11-19
tags: [decision, rendimiento, frontend, i18n, next-intl, html, zonas]
---

# ADR-0128 — Las traducciones viajan al navegador por zonas, no el catálogo entero

## Contexto

`app/layout.tsx` pasaba a `<Providers>` todos los mensajes de `messages/<locale>.json`. El catálogo (320 KB, 95 KB con gzip, 56 espacios de nombres) iba dentro del payload RSC de **cada documento HTML**: el landing del apex medía 115 KB con gzip y `/login` de una institución 97 KB, casi todo traducciones de pantallas que ese visitante no abre (consola de plataforma, administración, cuestionarios, libro de notas). El presupuesto de bundle ([[0010-frontend-accesibilidad-presupuesto]]) solo mide JS, así que el HTML creció de ~60 KB a ~100 KB sin que nada avisara. Diagnóstico en [[rendimiento-frontend-diagnostico]] §5.

Los componentes de servidor no dependen de esto: traducen en el servidor con el catálogo completo. Solo cuenta lo que usan los componentes de cliente, y el uso es regular: 951 llamadas `useTranslations('…')` con literal y una sola sin él.

## Decisión

1. **Zonas de mensajes.** Una zona es un directorio de `src/app` con un `layout.tsx` que envuelve todo lo que devuelve en `<ZoneMessages zone="…">` (`src/components/app/zone-messages.tsx`). La raíz pasa su zona a `<Providers>`. El mapa zona → directorio → espacios de nombres vive en `src/i18n/zones.ts`.
2. **Doce zonas:** `root`, `platform`, `console`, `tenant`, `verify`, `join`, `home`, `app`, `admin`, `calendar`, `profile` y `course`. Seis layouts nuevos que solo envuelven (`(app)/admin`, `(app)/calendar`, `(app)/profile`, `(app)/courses/[id]`, `verificar`, `unirse`); no se movió ningún archivo ni cambió ninguna URL.
3. **Cada zona envía solo lo que añade** a las zonas que la contienen. `ZoneMessagesClient` une sus mensajes con los del proveedor de arriba (`useMessages()`), porque un `NextIntlClientProvider` anidado sustituye los mensajes del padre en lugar de unirlos. Idioma y zona horaria se heredan del proveedor raíz.
4. **Granularidad de primer nivel** (`admin`, no `admin.billing`): menos ahorro por página, pero el mapa solo cambia cuando un espacio de nombres nuevo entra en una zona.
5. **El mapa no se mantiene a ojo.** `src/i18n/zones.test.ts` recorre el grafo de imports desde cada `page`, `layout`, `error` y `not-found`, separa el código que se ejecuta en el navegador (`'use client'` y todo lo que importa) y exige que cada zona declare **exactamente** los espacios de nombres que usa. También falla con un `useTranslations` sin literal en código de cliente, con un layout de zona que devuelva algo sin envolver y con traducciones en `global-error.tsx` (se pinta sin proveedor). El analizador (`src/test/i18n-zones.ts`) tiene sus propias pruebas y se equivoca hacia el lado seguro: enviar de más.
6. `app/error.tsx` pasa de `useTranslations()` a dos llamadas con literal (`errors`, `common`).
7. **Presupuesto:** `ZoneMessagesClient` añade 310 bytes con gzip al JS inicial de todas las rutas. `/tenant/design` estaba en el borde del redondeo y pasa de 306 a 307 KB; su límite sube a 307 en `scripts/check-bundle.mjs`.

## Alternativas descartadas

- **Un proveedor por página (lo ideal en bytes: `/login` necesita 5 KB).** Un layout no sabe qué página pinta en una navegación sin recarga, así que haría falta envolver las 97 páginas o generar código. Demasiados archivos tocados con muchas ramas en vuelo.
- **Zonas con grupos de rutas hermanos** (`platform/(public)`, `tenant/(public)`): evita que una zona hija herede la del padre, pero obliga a mover una veintena de directorios.
- **Rutas con punto** (`admin.billing`): ahorra dentro de la administración, a cambio de tocar el mapa con cada componente nuevo.
- **Generar el mapa en el build:** añade un paso al build y un archivo generado; la prueba da la misma garantía sin tocar el pipeline.

## Consecuencias

Medido en producción tras desplegar (2026-11-19, Workers `17218100` y `dfbf85bf`), HTML con gzip:

| Documento | Antes | Después |
|---|---|---|
| Landing del apex | 115 KB | 34 KB |
| Portada de una institución (`testing./`) | 101 KB | 15 KB |
| `/login` de una institución | 97 KB | 9 KB |
| `/verificar` · `/unirse` | — | 11 KB · 9 KB |

El TTFB en caliente del apex baja de 0,19–0,25 s a 0,11 s (el Worker ya no serializa el catálogo en cada petición).

- Entrar por primera vez en una zona con una navegación sin recarga trae sus mensajes en el payload del layout (antes ya estaban en memoria): unos pocos KB más en ese salto, a cambio de decenas menos en la carga inicial.
- La consola hereda la zona `platform` (landing, 16 KB sin comprimir) y las páginas de institución heredan `tenant`. Es el coste de no mover directorios.
- **Al usar un espacio de nombres nuevo en un componente de cliente, `zones.test.ts` falla** y muestra la lista esperada: se copia en `zones.ts`. Sin ese paso el navegador mostraría la clave en lugar del texto. Aplica a las ramas en vuelo cuando se integren.
- Una zona nueva: entrada en `zones.ts` con `namespaces: []`, `layout.tsx` con `<ZoneMessages>` y copiar la lista que pide la prueba.
- Verificado con sesión solo en local (mismo build, backend y datos del seed): las doce zonas sin claves crudas ni `MISSING_MESSAGE`. En producción, páginas públicas.
- Pendiente: afinar con rutas con punto o más zonas si la zona `course` (la mayor) pesa; fase 4 de [[rendimiento-frontend-diagnostico]] (región del backend) sigue sin empezar.

Relacionado: [[0018-frontend-bff-cloudflare]] · [[0083-rendimiento-fase-3-cascada-ssr-y-placement-hint]] · [[aprendizajes]]
