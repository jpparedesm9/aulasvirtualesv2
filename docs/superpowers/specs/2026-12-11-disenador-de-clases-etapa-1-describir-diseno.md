# Diseñador de clases con IA, etapa 1: botón de entrada y pantalla «Describir»

Fecha: 2026-12-11 · Estado: aprobado y construido (etapa 1) · Relacionado: `docs/propuesta-disenador-de-clases-ia.pptx` (propuesta aprobada por el cliente), [[0097-curso-por-unidades-y-apartados]], [[0064-gateway-ia-multiproveedor-cadena-y-desborde]]

## 1. Intención

El cliente aprobó el diseñador de clases con IA (recorrido de cinco pasos: Describir, Plan, Generar, Editar, Publicar). Se construye **por etapas**, probando cada una con el usuario antes de seguir. Esta es la primera: el docente entra a una unidad, ve un botón que se reconoce como «con IA», lo pulsa y llega a la pantalla **Describir**, donde cuenta qué quiere que aprendan sus estudiantes. Lo que escribe se guarda en el servidor como borrador de esa unidad. Todavía no se llama a ningún modelo.

Motivo de empezar aquí: es la puerta de entrada de todo el recorrido y fija dónde vive el borrador. Con esto en pie, la etapa 2 solo añade «generar el plan» sobre datos que ya existen.

## 2. Objetivos, no objetivos y anti-objetivos

**Objetivos**
- El diseñador está **apagado por defecto** y se enciende **por institución** desde la consola de la plataforma: mientras el recorrido esté incompleto, solo lo ven las instituciones elegidas (por ejemplo `testing`).
- En una institución con el diseñador encendido, quien puede editar el curso ve en la página de una unidad el botón «Diseñar con IA» (con icono y color de IA) junto a «Editar unidad».
- El botón abre la pantalla Describir de esa unidad: objetivo de aprendizaje, textos de apoyo pegados, duración, nivel, idioma, tono y apartados a preparar.
- «Guardar borrador» guarda en el servidor; al volver (otro día, otro navegador, otro docente del curso) la pantalla aparece como quedó.
- «Proponer plan» valida, guarda y pasa al paso 2, que en esta etapa solo avisa de que el plan llega en la siguiente.
- Los datos quedan en una forma que la etapa 2 usa tal cual, sin migrarlos.

**No objetivos (etapas siguientes)**
- Llamar a la IA, generar el plan o cualquier contenido.
- Adjuntar archivos o elegir videos del curso como fuente (solo «Pegar texto»).
- «Formato de la lección principal»: **retirado del diseño** por decisión del usuario.
- Otras puertas de entrada (rejilla de unidades, editor de contenido, «crear con IA» por apartado).
- Guardado automático, historial de versiones del borrador, edición simultánea con aviso.
- App móvil.

**Anti-objetivos**
- Que un estudiante vea el botón, la pantalla o el borrador, o que algo de su vista cambie.
- Que un docente de una institución sin el diseñador encendido vea el botón o llegue a la pantalla, aunque la versión esté desplegada.
- Que el administrador de la institución pueda encenderlo por su cuenta (por eso no va en `tenant.settings`, que él puede reescribir).
- Que el docente pierda lo escrito sin aviso al cerrar o recargar la pestaña o al salir por los enlaces de la propia pantalla (límite conocido en §5.5).
- Que el botón parezca de IA y no deje claro qué pasa al pulsarlo.
- Guardar el borrador dentro del módulo `material` (ver §4).

## 3. Estado actual (verificado en el código el 2026-12-11, `main` en `e2210ac5`)

- Página de unidad: `frontend/src/app/tenant/(app)/courses/[id]/units/[sectionId]/page.tsx` (servidor) y `unit-view.tsx` (cliente). La cabecera muestra «Editar unidad» si `canEdit` (`CourseAccess.canUpdate`), que lleva a `/courses/{id}?tab=content&edit=1&unit={unidad}`.
- Una unidad es una fila de `course_section`; sus ítems llevan `block` ∈ `RESOURCES | ACTIVITIES | ASSESSMENT | PROJECT | LIVE`. Nombres, iconos y colores de los apartados: `frontend/src/lib/material/blocks.ts` (`BLOCKS`, `BLOCK_META`) y claves `units.block.*`.
- El curso (`CourseDto`) **no guarda materia ni nivel**: solo nombre corto, nombre completo, categoría, resumen y horas.
- IA: `ai.AiGateway.status()` dice si el hueco `TEACHER` tiene modelo usable; `billing.Entitlements.current().aiEnabled()` dice si el plan incluye IA. El frontend no tiene hoy un indicador de «IA disponible» fuera de facturación.
- Componente de IA del sistema de diseño: `components/ui/ai-panel.tsx` usa el icono `Sparkles` y un degradado de la escala `iris` (color fijo de la IA, no el acento de la institución).
- Módulos del backend: Spring Modulith (`ModularityTest` verifica los límites). `quiz`, `assignment`, `forum`, `scorm` y `calendar` dependen de `material`; `material` no depende de ellos.
- Última migración: `V68`. Tablas de institución: RLS forzada con `tenant_isolation` (`tenant_id = app_current_tenant()`), como `V64`.
- Persistencia de los módulos recientes: `JdbcClient` en clases `*Store` (por ejemplo `scorm/internal/ScormActivityStore.java`), autorización en una clase `*Access` por módulo (`ScormAccess`, `MaterialAccess`), tablas declaradas en un `*BackupContributor`.

## 4. Enfoques

| | Enfoque | A favor | En contra |
|---|---|---|---|
| **A (elegido)** | Módulo nuevo `designer` con tablas propias | En la etapa 5 «publicar» crea cuestionarios, tareas, foros y clases; el orquestador tiene que estar por encima de esos módulos | Un módulo más desde el primer día |
| B | Dentro de `material` | Menos archivos hoy | `material` tendría que llamar a `quiz`/`assignment`, que ya dependen de él: ciclo. Habría que mudarlo |
| C | Columna JSON en `course_section` | Lo más rápido | Mezcla el borrador de IA con la unidad, mismo ciclo que B y crece mal con el plan y las piezas |

El usuario dejó el «cómo» a quien construye; se va con **A**. La pantalla es una **página propia** (no un diálogo): sobrevive a recargar y al botón Atrás, y el recorrido de cinco pasos necesita su espacio.

Qué hace «Proponer plan» en esta etapa lo decidió el usuario: **guardar y avisar** (frente a llamar ya a la IA o a una maqueta sin servidor).

Quién lo ve mientras está incompleto también lo decidió el usuario: **interruptor por institución** (frente a no poner interruptor, o a uno global por entorno que impediría probar en producción). El trabajo va directo a `main` y cualquier etiqueta lo llevaría a producción.

## 5. Diseño

### 5.1 Entrada: botón «Diseñar con IA»

- En la cabecera de `unit-view.tsx`, a la izquierda de «Editar unidad», con su misma condición (`canEdit`) **y** el diseñador encendido para la institución (§5.9). También se ve en «Ver como estudiante», igual que «Editar unidad».
- Es un enlace con aspecto de botón a `/courses/{curso}/units/{unidad}/design`.
- Aspecto: variante nueva `ai` del botón del sistema de diseño: degradado de la escala `iris` (el mismo lenguaje que `AIPanel`), texto claro e icono `Sparkles` delante. Debe cumplir contraste 4,5:1 en tema claro y oscuro; los tonos exactos los elige quien construye.
- Con el periodo del curso cerrado `canEdit` es falso: no hay botón.

### 5.2 Página Describir

Ruta: `/courses/[id]/units/[sectionId]/design`. Página de servidor con las mismas lecturas que la de la unidad (sesión, ficha, permisos, material de editor) más el borrador. Sin `canUpdate` redirige a la página de la unidad; unidad inexistente o diseñador apagado para la institución, 404.

De arriba abajo (la referencia visual es la maqueta que aprobó el usuario, sin el bloque de formato):

1. **Barra superior:** migas `Cursos › {nombre corto} › {Unidad N} › Diseñar con IA` y, a la derecha, los cinco pasos (`Describir · Plan · Generar · Editar · Publicar`) con «Describir» activo. Los demás son solo rótulos, no enlaces.
2. **Título:** «¿Qué quieres que aprendan tus estudiantes?». Debajo, una línea de contexto: `{nombre completo del curso} · Unidad N: {título}` con la etiqueta «tomado del curso».
3. **Aviso de IA** (solo si la IA no está lista, según el estado de §5.7). No bloquea nada en esta etapa; siempre termina con «Puedes guardar la descripción.»:
   - `NOT_IN_PLAN`: «El plan de tu institución no incluye IA.»
   - `QUOTA_EXHAUSTED`: «Tu institución agotó el cupo de IA de este mes.»
   - `NOT_CONFIGURED`: «La IA todavía no está configurada en la plataforma.»
4. **Objetivo:** área de texto grande, obligatoria para «Proponer plan». Dentro del mismo recuadro, la fila de **fuentes**: una ficha por texto pegado (`{título} · {n} palabras`, con botón de quitar) y el botón «Pegar texto».
5. **Cuatro campos en fila:** Duración, Nivel, Idioma, Tono.
6. **«¿Qué apartados preparo?»:** cinco fichas conmutables con el nombre y el color de cada apartado. Todas marcadas al empezar; al menos una.
7. **Acciones:** «Guardar borrador» a la izquierda; «Proponer plan» a la derecha (variante `ai`, icono `Sparkles`).

En pantallas estrechas los cuatro campos pasan a dos columnas y luego a una; las fichas de apartados se parten en varias líneas.

### 5.3 Campos

| Campo | Control | Valores | Por defecto |
|---|---|---|---|
| Objetivo | Área de texto | 0 a 2000 caracteres al guardar borrador; 20 a 2000 para proponer plan | vacío |
| Duración | Selector | 1, 2, 3, 4, 6 u 8 semanas | 2 semanas |
| Nivel | Texto libre con sugerencias | hasta 60 caracteres; opcional | vacío |
| Idioma | Selector | Español, Inglés | Español |
| Tono | Selector | Cercano, Formal, Motivador | Cercano |
| Apartados | Fichas | subconjunto no vacío de los cinco | los cinco |

- **Nivel** es texto libre porque el curso no lo guarda y las instituciones no comparten una escala (colegios, institutos, empresas). Sugerencias: los niveles ya usados en otros borradores del mismo curso.
- **Valores heredados:** una unidad sin borrador abre con la duración, el nivel, el idioma y el tono del borrador guardado más reciente del mismo curso; si no hay ninguno, con los de la tabla. El objetivo y las fuentes nunca se heredan.
- **«Guardado»** significa que alguien pulsó «Guardar borrador» o «Proponer plan» al menos una vez (`brief_saved_at` con fecha, §5.6). Solo los borradores guardados cuentan para heredar valores y para las sugerencias de nivel.

### 5.4 Fuentes: «Pegar texto»

- Diálogo con **Título** (1 a 120 caracteres) y **Texto** (1 a 20 000 caracteres). «Agregar» lo guarda en el servidor en el momento (no espera a «Guardar borrador») y aparece como ficha.
- Si la unidad aún no tiene fila, agregar una fuente la crea con los valores que la lectura habría devuelto (heredados o de la tabla) y **sin marcar como guardada**: `saved` sigue en `false`, no abre el paso 2 y no cuenta para heredar. Lo que el docente tenga escrito en el formulario sigue siendo un cambio pendiente.
- Hasta 5 fuentes por unidad. Con 5, «Pegar texto» se desactiva con una explicación.
- Quitar una ficha la borra del servidor tras confirmar.
- El texto completo no viaja en la lectura del borrador: solo título y número de palabras.
- «Adjuntar archivo» y los videos del curso **no aparecen** en esta etapa (no se muestran botones que no hacen nada).

### 5.5 Guardar y avanzar

- **Guardar borrador:** guarda los seis campos tal como estén (validación suave: longitudes y valores permitidos). Aviso breve «Borrador guardado».
- **Proponer plan:** validación completa en el navegador (objetivo de 20 caracteres o más, al menos un apartado). Si pasa, guarda y navega a `?step=plan`.
- **Paso 2 en esta etapa:** misma barra superior con «Plan» activo y un estado vacío: «Tu descripción quedó guardada. El plan de la unidad llega en la próxima etapa.» con el botón «Volver a describir».
- La página abre siempre en Describir; `?step=plan` solo se alcanza con «Proponer plan». Abrirlo a mano vuelve a Describir salvo que el borrador esté guardado y sea válido para proponer (objetivo de 20 caracteres o más y al menos un apartado).
- **Cambios sin guardar:** con cambios pendientes, cerrar o recargar la pestaña pide la confirmación del navegador (`beforeunload`, como `admin/site/use-autosave.ts`), y los enlaces de la propia pantalla (las migas) piden confirmación con un diálogo antes de salir. **Límite conocido de esta etapa:** el menú general de la aplicación y el botón Atrás del navegador no avisan; el repositorio no tiene una guarda de navegación interna y construirla queda fuera.
- **Errores:** fallo al guardar ⇒ aviso con el mensaje del servidor y los datos siguen en pantalla. Curso de solo lectura (409) ⇒ su mensaje habitual.
- Un borrador por unidad, compartido por quienes pueden editar el curso. Gana el último guardado; se anota quién y cuándo.

### 5.6 Datos (migración `V69`, aditiva)

`unit_design`, una fila por unidad:

| Columna | Tipo | Notas |
|---|---|---|
| `section_id` | uuid, PK | FK a `course_section(id)` con borrado en cascada |
| `tenant_id` | uuid | FK a `tenant`; RLS forzada |
| `course_id` | uuid | FK compuesta `(section_id, course_id)` → `course_section(id, course_id)` |
| `objective` | text | hasta 2000 |
| `duration_weeks` | smallint | 1 a 8 |
| `level` | text | hasta 60 |
| `language` | text | `es` \| `en` |
| `tone` | text | `WARM` \| `FORMAL` \| `MOTIVATING` |
| `blocks` | text[] | subconjunto no vacío de los cinco apartados |
| `brief_saved_at` | timestamptz, nulo | Nulo: la fila existe solo porque se agregó una fuente; con fecha: el docente guardó el borrador |
| `created_at`, `updated_at`, `updated_by` | | |

`unit_design_source`, las fuentes:

| Columna | Tipo | Notas |
|---|---|---|
| `id` | uuid, PK | |
| `tenant_id` | uuid | RLS forzada |
| `section_id` | uuid | FK a `unit_design(section_id)` con borrado en cascada |
| `kind` | text | solo `TEXT` en esta etapa (archivo y video llegarán como valores nuevos) |
| `title` | text | 1 a 120 |
| `body` | text | 1 a 20 000 |
| `created_at`, `created_by` | | |

Borrar la unidad borra su borrador y sus fuentes. Las dos tablas entran en el respaldo nativo (un `BackupContributor` del módulo, después del material).

### 5.7 API (módulo `designer`, bajo `/api/tenant`)

| Método y ruta | Qué hace | Permiso |
|---|---|---|
| `GET /sections/{sectionId}/design` | El borrador de la unidad. Sin fila: valores por defecto (§5.3) y `saved: false` | `course:update` en el curso |
| `PUT /sections/{sectionId}/design` | Crea o reemplaza los seis campos y marca el borrador como guardado | `course:update` y curso con escritura abierta |
| `POST /sections/{sectionId}/design/sources` | Agrega una fuente de texto (crea el borrador con valores por defecto si no existe) | igual que `PUT` |
| `DELETE /sections/{sectionId}/design/sources/{sourceId}` | Quita una fuente | igual que `PUT` |

Respuesta del borrador:

```json
{
  "sectionId": "…", "courseId": "…", "saved": true,
  "brief": { "objective": "…", "durationWeeks": 2, "level": "10.º EGB", "language": "es", "tone": "WARM",
             "blocks": ["RESOURCES", "ACTIVITIES", "ASSESSMENT", "PROJECT", "LIVE"] },
  "sources": [ { "id": "…", "kind": "TEXT", "title": "Guía del docente", "words": 812 } ],
  "levelSuggestions": ["10.º EGB"],
  "ai": "READY",
  "updatedAt": "2026-12-11T15:04:05Z"
}
```

- Códigos: diseñador apagado para la institución, 404 en las cuatro rutas (antes de mirar permisos); unidad o curso inexistente o de otra institución, 404; sin `course:update`, 403; curso de solo lectura al escribir, 409 `COURSE_READ_ONLY`; datos fuera de rango, 422 `VALIDATION`; sexta fuente, 422 `VALIDATION`.
- `saved` = `brief_saved_at` con fecha. Sin fila, o con una fila creada solo por una fuente, `false`.
- `ai`, el primero que aplique: `NOT_CONFIGURED` (el hueco `TEACHER` no tiene modelo usable, `AiGateway.status().teacher()`); `QUOTA_EXHAUSTED` (`Entitlement.aiEnabled()` falso con los cupos en vigor y el de llamadas de IA agotado: `quotasEnforced()` y `quotas().aiCalls().exhausted()`); `NOT_IN_PLAN` (`aiEnabled()` falso por cualquier otra causa); `READY`. No consume cupo ni lanza error. La etapa 2 usará este mismo estado para permitir o no la generación.
- Dependencias del módulo: `material` (unidad y su curso), `catalog` y `access` (curso y permiso), `ai` y `billing` (disponibilidad), `tenancy` y `settings` (interruptor y su auditoría). Ninguno depende de `designer`.

### 5.8 Frontend

- La página de servidor de la unidad lee `GET /api/tenant/designer/availability` junto a sus otras lecturas y pasa el resultado a `UnitView`; el botón no hace una petición propia desde el navegador.
- Consola de la plataforma, ficha de la institución (`platform/console/tenants/[id]`): tarjeta «Diseñador de clases con IA» con un interruptor, al estilo de `tenant-meetings-card.tsx`.

- `frontend/src/lib/designer/`: tipos, cliente de la API, hooks (`@tanstack/react-query`, como `lib/scorm`) y validación del formulario.
- Ruta `…/units/[sectionId]/design/`: página de servidor, vista de cliente (barra, pasos y cambio de paso), paso Describir, diálogo «Pegar texto» y el estado vacío del paso Plan.
- Textos en un espacio de nombres nuevo `designer` de `messages/es.json` y `messages/en.json`. Los nombres de los apartados se reutilizan de `units.block.*`.
- Variante `ai` en `components/ui/button.tsx`.
- La página de la unidad solo gana un enlace; su presupuesto de bundle no debe moverse de forma apreciable.

### 5.9 Interruptor por institución

- **Dato:** tabla `designer_access` del módulo, una fila por institución: `tenant_id` (PK, FK a `tenant` con borrado en cascada), `enabled` boolean, `updated_at`, `updated_by`. Sin fila = apagado. RLS forzada como el resto. Es un dato de la plataforma, no de la institución: **queda fuera del respaldo nativo**, igual que `tenant_quota` (`MaterialBackupContributor` lo deja fuera por ese motivo). `unit_design` y `unit_design_source` sí entran (§5.6).
- **Consola de la plataforma:** `GET` y `PUT /api/platform/tenants/{tenantId}/designer` con `{ "enabled": true }`, solo `PLATFORM_ADMIN`, con registro en la auditoría de la plataforma, al estilo de `PlatformMaintenanceController` (institución inexistente, 404).
- **Institución:** `GET /api/tenant/designer/availability` → `{ "enabled": false }` para cualquier usuario con sesión. No revela nada más.
- **Efecto de apagarlo:** el botón desaparece y la página y las cuatro rutas del borrador responden 404. Los borradores guardados **no se borran**: al volver a encenderlo siguen ahí.
- **En local:** se enciende desde la consola de la plataforma del entorno local, igual que en producción. Las pruebas automáticas lo encienden por institución en su preparación.

## 6. Pruebas y verificación

- **Interruptor:** apagado por defecto; encender y apagar desde la consola (solo `PLATFORM_ADMIN`, auditado); con él apagado, disponibilidad `false`, 404 en las rutas del borrador y los datos intactos al reencender; una institución encendida no enciende a otra.
- **Backend:** lectura sin fila (valores por defecto y heredados del curso), fila creada por una fuente (`saved: false`, no se hereda de ella), los cuatro estados de `ai`, guardar y releer, validaciones (422), permisos (403 estudiante, 404 otra institución, 409 solo lectura), fuentes (alta, baja, límite de 5, texto no devuelto en la lectura), cascada al borrar la unidad, aislamiento entre instituciones, `ModularityTest`, respaldo y restauración con las tablas nuevas.
- **Frontend:** el botón aparece solo con `canEdit` y el diseñador encendido, y apunta a la ruta; la página redirige sin permiso y da 404 con el diseñador apagado; la tarjeta de la consola lee y cambia el interruptor; Describir carga el borrador, valida, guarda, agrega y quita fuentes, muestra el aviso de IA que corresponda y el aviso de cambios sin guardar (pestaña y migas); «Proponer plan» lleva al paso 2 y `?step=plan` a mano sin borrador válido vuelve a Describir.
- **Juntos, en el navegador** (pila local): comprobar que sin encenderlo no hay botón; encenderlo en la consola; entrar a una unidad como docente, pulsar el botón, escribir, pegar un texto, guardar, recargar y ver todo igual; proponer plan y ver el aviso; entrar como estudiante y comprobar que nada cambió.

## 7. Qué queda a quien construye

- Tonos exactos del degradado `ai` y su estado al pasar el cursor y enfocar, dentro del contraste exigido.
- Aspecto fino de los cinco pasos y de las fichas, siguiendo la maqueta y los tokens del sistema de diseño.
- Nombres de clases, archivos y claves de traducción; orden del `BackupContributor`.
- Cómo contar palabras (separación por espacios basta).

## 8. Decisiones tomadas sin el usuario (para que las revise)

1. Página propia en vez de diálogo.
2. Solo «Pegar texto» como fuente; archivo y video, etapa siguiente; sus botones no se muestran.
3. Nivel como texto libre con sugerencias del propio curso.
4. Opciones de duración (1, 2, 3, 4, 6, 8 semanas) y de tono (Cercano, Formal, Motivador); idiomas Español e Inglés.
5. Un borrador por unidad, compartido entre docentes del curso; gana el último guardado.
6. Valores heredados del borrador más reciente del curso.
7. Institución sin IA: el botón se ve y la pantalla muestra un aviso; no se oculta.
8. Aviso al cerrar, recargar o salir por las migas con cambios sin guardar; el menú general y el botón Atrás no avisan en esta etapa; sin guardado automático.
9. Las fuentes se guardan al agregarlas, no con «Guardar borrador».
10. El botón también se ve en «Ver como estudiante» (como «Editar unidad»).
11. El interruptor vive en una tabla propia (`designer_access`) y se maneja solo desde la consola de la plataforma; apagarlo no borra borradores.
12. Una fila creada solo por «Pegar texto» no cuenta como borrador guardado (columna `brief_saved_at`).
13. El aviso de IA distingue tres causas (plan sin IA, cupo agotado, plataforma sin configurar) en vez de un único «no disponible».
