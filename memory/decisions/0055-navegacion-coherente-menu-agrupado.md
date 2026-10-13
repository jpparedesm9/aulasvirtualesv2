---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, frontend, navegacion, menu, accesibilidad]
---

# ADR-0055 — Navegación coherente: marca a la portada, menú agrupado plegable y migas de pan

## Contexto
Revisión completa de la navegación pedida por el usuario: el logotipo no llevaba a la portada en todas partes (login, recuperación, portada pública, aula), el menú lateral mostraba todo Administración desplegado (11 enlaces) y varias páginas del curso (muro de la comunidad, actividad/foro, participación) no ofrecían cómo volver, o lo hacían con enlaces «← Volver» sueltos y distintos en cada vista.

## Decisión
- **La marca siempre lleva a `/`** (portada de la institución o de la plataforma) con `title` «Ir a la página principal»: menú lateral, barra superior, `AuthLayout` (login, recuperar y restablecer contraseña, login y registro de plataforma; prop `homeHref`), portada pública y la cabecera del aula (`Brand compact`, solo logotipo). La pantalla de mantenimiento no enlaza (la portada redirige a ella).
- **Menú con agrupadores plegables, como Moodle** (`nav-config.ts`: `NavGroup`, `NavSection.collapsible`, helper `group()` que omite grupos vacíos y aplana los de un solo ítem). Tenant: sección «Administración» plegable con Institución (ajustes, dominios, mantenimiento, respaldos), Personas (usuarios, roles, cohortes), Cursos (categorías) y Apariencia (tema, página principal, componentes). Plataforma: Apariencia (temas, componentes) y Servicios (almacenamiento, vídeo, cuotas, correo, IA).
  - Abierto = preferencia del usuario (`localStorage` `aulas:nav:open`, `useSyncExternalStore` compartido por el menú de escritorio y el de móvil) o, si no la hay, contener la página actual. Al llegar a una página de un grupo que el usuario plegó se olvida la preferencia: la página actual siempre queda a la vista.
  - Lo plegado usa `hidden` (fuera del árbol de accesibilidad y del tabulador); el botón lleva `aria-expanded`/`aria-controls`.
  - Barra superior (`navStyle: 'topbar'`): la sección plegable o el grupo es un desplegable (`top-nav.tsx`). La paleta de comandos aplana los grupos («Administración › Personas»).
  - `NavItemDef.also`: rutas extra que marcan la entrada como activa (p. ej. `/console/settings/ai` → «IA»).
- **Migas de pan como único patrón de «volver»** en las subpáginas del curso (`CourseBreadcrumbs`, síncrono, en el servidor): «Cursos › {curso} › Comunidad › …». En una actividad, el estudiante tiene además la miga «Aula» (`/courses/{id}/learn?item=…`, vuelve al aula en ese ítem); quien edita el curso no (viene del editor). Se quitaron los «← Volver a …» de tema, búsqueda, moderación y participación. También migas en Perfil › Preferencias de avisos y en IA › Modelos / Proveedores de la consola. `Breadcrumbs` admite una última miga con `href` (solo antecesores).
- **La pestaña del curso va en la dirección** (`?tab=`, con `replaceState`): «atrás» desde un participante, el aula o el foro vuelve a la misma pestaña; una pestaña no visible se ignora.
- Páginas de error: 404 y error global ofrecen «Ir a la página principal»; 403 dice lo mismo en vez de «Volver» (iba ya a `/`).

## Consecuencias
- Administración empieza plegada: los e2e de plataforma despliegan «Apariencia» / «Servicios» antes de pulsar «Temas» / «Almacenamiento».
- Bundle: el menú cuesta ~1–2 KB; máximo 299 KB en `/tenant/design` (límite 300 KB, [[0010-frontend-accesibilidad-presupuesto]]). Queda ~1 KB de margen.
- Las subpáginas del curso hacen una lectura más (`/api/tenant/courses/{id}`) para el nombre corto de la miga; si falla se omite esa miga.
- Estado en [[estado-actual]]; aprendizajes en [[aprendizajes]].
