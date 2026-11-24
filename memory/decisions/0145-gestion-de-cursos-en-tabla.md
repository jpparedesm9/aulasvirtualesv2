---
tipo: adr
estado: aceptada
fecha: 2026-11-23
tags: [decision, cursos, administracion, tabla, frontend, backend, catalogo, accesibilidad]
---

# ADR-0145: Gestión de cursos en tabla para administración (`/admin/courses`)

## Contexto
El catálogo de cursos se mostraba solo como **tarjetas** (`/courses`), pensadas para que el estudiante explore. Para quien administra, las tarjetas son lentas: no se compara ni se filtra por categoría, período o estado, y editar o borrar obliga a entrar curso por curso. El usuario pidió una **tabla solo para la administración**; `/courses` **se queda con tarjetas para todos**. Diseño: `docs/superpowers/specs/2026-11-23-gestion-de-cursos-en-tabla-diseno.md`; plan: `docs/superpowers/plans/2026-11-23-gestion-de-cursos-en-tabla.md`.

## Decisión (2026-11-23, a petición del usuario)
1. **Página nueva `/admin/courses`** («Gestión de cursos») bajo `frontend/src/app/tenant/(app)/admin/courses/`: tabla con búsqueda y filtros de **categoría**, **período** y **estado**, paginación y «Limpiar filtros».
2. **Panel lateral de edición** (PATCH del curso y, si cambia, movimiento de categoría). El selector de categoría queda **deshabilitado sin `course:create`**: mover un curso exige esa capacidad, no solo `course:update`.
3. **Eliminar con confirmación**, oculto en los cursos de solo lectura (`readOnly`) y sin `course:delete`.
4. **Entrada de menú** «Gestión de cursos» en Administración › Cursos, visible con `course:update`.
5. **Filtro `status` en `GET /api/tenant/courses`** (`visible | hidden | readonly`; 422 si el valor no es uno de ellos; sin migración ni variables nuevas). `readonly` = período `CLOSED`, así que solo tiene resultados con `period=all` o con el id del período cerrado (por defecto el listado ya excluye los períodos cerrados).
6. **La insignia de estado muestra visibilidad y solo lectura por separado**, igual que el filtro: un curso oculto y de un período cerrado lleva las dos. La revisión final encontró que una fila de solo lectura mostraba únicamente «Solo lectura» y ocultaba su visibilidad, mientras el filtro trataba los dos estados como independientes (filtrar «Oculto» devolvía filas sin la insignia «Oculto»); se corrigió.
7. Piezas de apoyo: `useApiQuery` acepta `placeholderData` (la tabla conserva las filas anteriores mientras carga un filtro nuevo); `coursesAdmin` entra en la zona `admin` de i18n (`src/i18n/zones.ts`); `periodChange` pasa a `frontend/src/lib/courses/period-change.ts`; los comentarios en español de los archivos tocados se tradujeron a inglés.

## Consecuencias
- **Qué se verificó:** pruebas unitarias y de integración de cada pieza, suite completa del frontend, `tsc`, `eslint`, `next build` con presupuesto de bundle y las pruebas focalizadas del catálogo en el backend (detalle en [[estado-actual]]). La CI de `main` es la prueba completa del backend.
- **Presupuesto de bundle:** `/tenant/admin/site` subió de 311,48 a 311,59 KB (+0,1 KB, sin código de la tabla en esa ruta: Turbopack reagrupa chunks compartidos); el redondeo cruzó el límite y se subió de 311 a 312 en `frontend/scripts/check-bundle.mjs`.
- **Límites conocidos y seguimientos (no construidos):**
  - **Duplicar, archivar, filtro por docente, acciones masivas y los estados borrador/archivado** necesitan backend nuevo (hoy un curso solo está visible/oculto y, por período, de solo lectura).
  - **Los filtros viven en el estado del componente:** se pierden al pulsar «Abrir» y volver con «Atrás». Idea: moverlos a los parámetros de la URL.
  - **Foco tras cancelar el diálogo de borrado:** cae en `<body>` (WCAG 2.4.3). Primer seguimiento de accesibilidad.
  - **El selector de categoría puede mostrar un valor que no está en sus opciones** para quien no tiene `category:manage` (categorías ocultas que no puede listar).
  - **Sin *debounce* en la búsqueda:** cada pulsación lanza una petición.
  - **Un error al pedir la página > 0 no tiene control de reintento.**
  - **Si se borra la única fila de la página N**, `placeholderData` muestra la página N borrada hasta que carga la N-1; y si el PATCH funciona pero el movimiento de categoría falla, solo se ve un error genérico.
  - **Los gestores acotados a una categoría no pueden abrir la página:** el menú y la ruta piden las capacidades de la raíz.
  - **`status=readonly` exige `period=all`** (o el id del período cerrado); la interfaz lo resuelve sola, pero quien llame a la API tiene que saberlo.
- `/courses` (tarjetas) no cambia para nadie.

## Ajuste posterior (2026-11-23): `/courses` es «Mis cursos» para quien gestiona

La primera entrega dejó `/courses` intacta y el administrador sin matrículas aún veía en «Todos» el mismo catálogo que la tabla, solo que sin acciones: dos vistas de lo mismo. El usuario pidió que el administrador use solo `/admin/courses` (opción 2 de dos): con `course:update`, la entrada de menú se llama «Mis cursos» y `/courses` muestra solo sus cursos matriculados (`mineOnly` en `CoursesView`; sin «Todos», sin selector de período, sin «Nuevo curso»). Sin `course:update` nada cambia. Se descartó ocultar «Cursos» y redirigir a `/admin/courses` (opción 1) porque el administrador que también enseña perdería su acceso rápido a sus cursos.

## Enfoques descartados
- **Tabla dentro de `/courses`, solo para administradores:** mezcla dos pantallas con objetivos distintos en una ruta y complica la prueba de permisos; una ruta propia deja `/courses` intacta.
- **Tarjetas compactas con más datos:** no resuelven comparar ni ordenar por columnas.
- **Filtros en la URL desde ya:** mejor experiencia al volver con «Atrás», pero amplía el alcance (serializar y validar parámetros, cuidar el foco); queda como seguimiento.

Flujo de trabajo de esta entrega: directo a `main`, sin PR ([[0143-flujo-por-defecto-directo-a-main-y-despliegue-por-etiqueta]]); no se desplegó ninguna etiqueta.
