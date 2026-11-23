---
tipo: diseno
estado: aprobado
fecha: 2026-11-23
tags: [cursos, administracion, tabla, frontend]
---

# Gestión de cursos en tabla (administración)

## Intención y por qué

El administrador gestiona los cursos desde `/courses`, que es un catálogo de tarjetas pensado para estudiantes y docentes. Para administrar (buscar, editar, ver estado) una **tabla** es más densa y rápida. El usuario descartó las tarjetas para administración; se parte de su documento de observaciones (`recomendaciones_interfaz_administracion_cursos_aulasvirtuales.md`) y del mockup en lista.

## Objetivos

- Página de administración con todos los cursos de la institución en una tabla.
- Buscar por nombre o código; filtrar por categoría («grado»), período y estado; limpiar filtros.
- Editar un curso sin abrirlo (panel lateral) y eliminarlo con confirmación.
- «+ Nuevo curso» siempre visible.

## No objetivos

- Sin tarjetas ni selector Lista | Tarjetas en esta página.
- Fuera de esta entrega (requieren backend nuevo): duplicar, archivar, filtro por docente, acciones masivas, estados borrador/archivado.
- `/courses` no cambia: sigue siendo el catálogo de tarjetas para todos.

## Anti-objetivos

- Que el administrador tenga dos vistas contradictorias de la misma ruta.
- Perder los filtros al paginar o al volver de editar.

## Restricciones

- Permiso: `course:update` (el que ya exige el backend para editar). Crear sigue con `course:create`.
- Componentes existentes: `Table`, `Select`, `Input`, `Pagination`, `Sheet`, `DropdownMenu`, `AlertDialog` (`frontend/src/components/ui`).
- API existente: `GET/POST /api/tenant/courses`, `PATCH/DELETE /api/tenant/courses/{id}`. «Grado» = categoría del curso.
- Comentarios de código en inglés; textos de interfaz en español (`messages/es.json` y `en.json`).

## Enfoques considerados

1. **Página nueva `/admin/courses`** (elegida): separa «Mis cursos»/catálogo de «Gestión de cursos», como pide el documento; sin riesgo para `/courses`.
2. Tabla dentro de `/courses` solo para administradores: dos presentaciones en una ruta, más condicionales y pruebas cruzadas.

El usuario eligió una página para administradores, dejando `/courses` intacta.

## Diseño

- **Ruta:** `/admin/courses`; entrada «Gestión de cursos» en Administración › Cursos (`tenant-shell.tsx`), visible con `course:update`.
- **Servidor (`page.tsx`):** `requireCapability('/admin/courses', 'course:update', …)`; carga primera página, categorías y períodos.
- **Cliente (`courses-admin-view.tsx`):** cabecera con título, descripción y «+ Nuevo curso» (reutiliza `CreateCourseDialog`); búsqueda y filtros (categoría, período, estado) que consultan `tenant/courses` paginado; tabla con columnas Curso (nombre + código), Categoría, Período, Estado, Acciones.
- **Estado:** Visible / Oculto / Solo lectura (período cerrado, `readOnly`). Etiquetas discretas.
- **Acciones por fila:** abrir (`/courses/{id}`), editar (panel lateral con `PATCH`), menú ⋯ con eliminar y confirmación.
- **Backend:** parámetro nuevo `status` en `GET /api/tenant/courses` (`visible`, `hidden`, `readonly`); el administrador ve ocultos (`includeHidden`). Prueba de integración del filtro.
- **Pruebas:** unitarias del componente (filtros, estados, acciones), prueba del filtro en backend, revisión en navegador.

## Qué queda al constructor

- Nombres exactos de claves i18n y de componentes internos.
- Si el panel de edición reutiliza campos de `settings-panel.tsx` o es un formulario mínimo (nombre, código, categoría, período, visibilidad).
- Orden por defecto (alfabético por nombre, como hoy).
