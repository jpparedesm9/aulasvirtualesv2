# Búsqueda semántica del foro — diseño

Fecha: 2026-10-13 · Estado: diseño aprobado en conversación; spec pendiente de revisión · ADR previsto: [[0048-busqueda-semantica-del-foro-sin-pgvector]]

Base de código: `main` en `c131727` (última migración: V21; módulos `forum`, `ai`, `gamification` ya fusionados; el módulo de IA está activo en producción, incluida la sección Embeddings, según el usuario). Rama de trabajo: `feature/busqueda-semantica`. Es el **subproyecto 4b de 4** ([[foro-hoja-de-ruta]]): cierra el proyecto 4 (4a gamificación y 4c comentarios de vídeo ya están fusionados).

## 1. Problema y objetivo

Hoy la búsqueda del foro es por palabras (`tsvector` en español): solo encuentra lo que usa las mismas palabras que la consulta. Objetivo: encontrar mensajes por **significado** («¿cómo entrego la tarea tarde?» encuentra «plazo vencido, ¿se puede subir después?»). Es una búsqueda **adicional**: la de palabras no cambia.

**Fuera de alcance (a propósito):** `pgvector` e índices vectoriales (pendiente de decidir si el volumen lo pide; ver §11), búsqueda sobre el material del curso (páginas, archivos), asistente conversacional / RAG con chat, búsqueda híbrida con ranking fusionado, pantalla de búsqueda para actividades y vídeos (la búsqueda por palabras tampoco la tiene; el API sí acepta cualquier espacio), facturar los tokens de embeddings (hoy se registran en 0), indexado inmediato tras publicar, mensajes adjuntos.

## 2. Decisiones

| # | Decisión | Origen |
|---|---|---|
| S1 | Alcance: el foro de cada curso (muro, actividades y comentarios de vídeo); un espacio por búsqueda | usuario |
| S2 | Vectores en una columna `real[]` de Postgres estándar y parecido de coseno calculado en SQL, acotado por espacio; sin `pgvector` ni cambios de infraestructura | usuario |
| S3 | Un trabajo programado indexa por lotes (también la carga inicial); idempotente y tolerante a fallos | usuario |
| S4 | Modo aparte «Buscar por significado» con los N más parecidos (sin paginación); la búsqueda por palabras no cambia | usuario |
| S5 | Un solo filtro de visibilidad para ambas búsquedas: la semántica nunca devuelve lo que la de palabras ocultaría | diseño |
| S6 | Los vectores llevan su modelo; solo se usan los del modelo asignado hoy a Embeddings | diseño |
| S7 | Sin capabilities nuevas: quien puede ver el foro puede buscar | diseño |

## 3. Modelo de datos (`V22`, aditiva, RLS forzada)

- `forum_post_embedding(post_id uuid PRIMARY KEY REFERENCES forum_post(id) ON DELETE CASCADE, tenant_id uuid NOT NULL REFERENCES tenant(id) ON DELETE CASCADE, space_id uuid NOT NULL REFERENCES forum_space(id) ON DELETE CASCADE, model_id text NOT NULL, dimensions int NOT NULL CHECK (dimensions > 0), vector real[] NOT NULL, norm real NOT NULL CHECK (norm > 0), text_hash bytea NOT NULL, embedded_at timestamptz NOT NULL DEFAULT now())`, con `ENABLE` + `FORCE ROW LEVEL SECURITY` y política `tenant_isolation` (USING y WITH CHECK `tenant_id = app_current_tenant()`), igual que `forum_activity`.
- `CHECK (cardinality(vector) = dimensions)`. Índices: `(space_id, model_id)` para el recorrido de la búsqueda y un índice parcial de apoyo al job si hace falta (decidido en el plan con `EXPLAIN` sobre datos de prueba).
- `space_id` se duplica a propósito (el mensaje ya lo implica por el tema) para que la búsqueda recorra un solo índice sin unir tres tablas; lo fija el job al guardar.
- `norm` = norma euclídea del vector, calculada una vez al guardar (Java, `double` acumulado). Un vector de norma cero se rechaza (no se guarda; el mensaje queda sin vector).
- Función SQL `forum_dot(real[], real[]) RETURNS double precision` (`IMMUTABLE PARALLEL SAFE STRICT`, `LANGUAGE sql` con `unnest … WITH ORDINALITY` o equivalente verificado en el plan) para el producto escalar. Parecido = `forum_dot(v, q) / (norm * qnorm)`.
- `forum_post_embedding` entra en `RlsInvariantTest.EXPECTED` y se excluye del respaldo como las demás tablas del foro (`BackupFlowTest`); no hay datos que respaldar (se regeneran).

## 4. Fronteras entre módulos

- Todo vive en `forum` (posee los mensajes y la visibilidad). Depende de `ai` solo por su API pública (`AiGateway.embed/status`, `EmbeddingRequest/Response`, `AiStatus`); `ai` no depende de `forum`. `ModularityTest` debe seguir pasando.
- Clases nuevas en `forum/internal`: `SemanticIndexJobs` (lote + reintentos de la pasada), `SemanticIndexScheduler` (bucle por institución, igual que `ActivityScheduler`), `EmbeddingStore` (JdbcClient: pendientes, guardado, búsqueda), `SemanticSearchService`, `SemanticText` (texto a indexar y su hash); controlador `ForumSemanticSearchController` en `web`.
- Propiedades `app.forum.semantic.*` (`@ConfigurationProperties` anidada o campos en `ForumProperties` con `@DefaultValue`, validados): `enabled` (true), `tick` (PT2M), `initial-delay` (PT2M), `batch-size` (64, máx 256), `max-per-tenant-per-tick` (256), `max-candidates` (5000), `min-similarity` (0.30), `limit` (20). Conmutador `app.scheduling.enabled` como el resto de jobs.

## 5. Texto indexado y reindexado

- Texto de un mensaje: el cuerpo (Markdown tal cual, sin transformar) recortado a 8 000 caracteres (límite de `embed`); en la **raíz** de un tema se antepone «título\n\n» (el título de un tema de vídeo, «3:42», no se antepone: no aporta significado). Se descartan mensajes de menos de 3 caracteres útiles tras recortar.
- `text_hash` = SHA-256 del texto indexado. Un mensaje necesita (re)indexado si no tiene fila, si su `model_id` ≠ el modelo asignado hoy, o si el hash cambió (edición). Los mensajes ocultos o eliminados no se indexan; si un mensaje se oculta/elimina después, la visibilidad de la búsqueda lo excluye (su fila se borra con la fila del mensaje o se ignora).
- Mensajes de cualquier espacio (`WALL`, `ACTIVITY`, `VIDEO`).

## 6. El trabajo programado

Cada `semantic.tick` y por institución activa (`TenantContext.runAs`, fallos aislados, solo se registra la clase de la excepción):
1. Si `AiGateway.status().embedding()` es falso, no hace nada (sin llamar al proveedor).
2. Lee, en una transacción corta de solo lectura, hasta `batch-size` mensajes que necesitan indexado, los más recientes primero, respetando el tope `max-per-tenant-per-tick` por pasada (varios lotes por pasada hasta el tope).
3. **Fuera de toda transacción**, calcula el hash, llama a `AiGateway.embed(texts, maxWait corto)`; `AI_BUSY` / proveedor caído / `IllegalStateException` ⇒ la pasada de esa institución termina sin error (reintento en el siguiente tick).
4. Guarda los vectores en una transacción nueva con `INSERT … ON CONFLICT (post_id) DO UPDATE` (modelo, dimensiones, vector, norma, hash, `embedded_at`); un mensaje borrado u oculto entre la lectura y el guardado se omite (la restricción de clave foránea y una comprobación en el `INSERT … SELECT` lo cubren); un vector con dimensiones distintas a las declaradas o norma cero se descarta con un aviso sin datos personales.
- Varias réplicas pueden coincidir: el `ON CONFLICT` hace el guardado idempotente (a lo sumo se paga un embedding repetido, nunca hay duplicados). Sin bloqueo asesor en esta versión.
- Cambio de modelo: el job reindexa poco a poco; la búsqueda solo usa filas del modelo actual (§7), así que nunca mezcla modelos.

## 7. Consulta y API

- `GET /api/tenant/courses/{courseId}/forum/search/semantic?q=` y `/forum/spaces/{spaceId}/search/semantic?q=` (las mismas dos rutas por espacio que la búsqueda por palabras). Autorización primero (`ForumAccess.requireView`, 404 si no ve el foro). `q`: 2–100 caracteres tras recortar, sin caracteres de control (mismas reglas que la búsqueda por palabras, 422).
- Orden de ejecución: (1) autorizar y validar sin transacción abierta larga; (2) `AiGateway.embed(List.of(q))` **fuera de toda transacción** (usa la caché de embeddings); (3) transacción de solo lectura con la consulta SQL.
- Respuesta: `{items:[SearchHit + score], status}`. `status`: `OK`; `NOT_READY` (el espacio no tiene ningún vector del modelo actual); `UNAVAILABLE` (`AiStatus.embedding()` falso, `AI_NOT_CONFIGURED`, `AI_BUSY`, `AI_PROVIDER_ERROR` u otro fallo del proveedor: **200** con la lista vacía, nunca un 5xx). `AI_INPUT_TOO_LARGE` no ocurre (la consulta mide ≤ 100).
- SQL: candidatos = los `max-candidates` mensajes más recientes del espacio con vector de `model_id = actual` y `dimensions = qdim`, que cumplen **el mismo predicado de visibilidad que `SearchStore`** (no oculto, no eliminado, `{POST_VISIBLE}` de «responde primero», regla R8 del título oculto) — el predicado se extrae a un único fragmento reutilizado por ambas búsquedas, sin copiarlo; parecido = `forum_dot(v, :q) / (norm * :qnorm)`; se filtra por `min-similarity`, se ordena por parecido descendente y `id` y se devuelve el top `limit`. Sin cursor.
- El resultado usa el mismo `SearchHit` (tema, mensaje, título solo si se puede ver la raíz, extracto sin HTML, autor, categoría, fecha) más `score` (parecido redondeado a 3 decimales).
- Un mensaje del que no hay vector todavía no aparece (se indexa en una pasada posterior); no es un error.

## 8. Interfaz

- La página de búsqueda de la comunidad (`community/search`) gana un selector accesible «Por palabras | Por significado» (grupo de botones/radios con etiqueta; el modo se recuerda en la URL `?mode=semantic`). El modo semántico usa el componente de resultados existente y muestra, además, una indicación textual de parecido (p. ej. «Muy parecido / Parecido», no solo un número ni solo color).
- Estados: cargando, vacío («No encontramos mensajes parecidos»), `NOT_READY` («Estamos preparando la búsqueda por significado para este foro; vuelve en unos minutos»), `UNAVAILABLE` («La búsqueda por significado no está disponible ahora»), con botón «Buscar por palabras» que cambia de modo conservando el texto. TanStack v5: `isError` puede coexistir con datos.
- Paridad es/en completa, axe, presupuesto de bundle (ruta de búsqueda hoy ≈ 236 KB; límite 300 KB; `/tenant/admin/site` 298 KB no se toca). No hay pantalla de búsqueda para actividades ni vídeos en esta entrega.

## 9. Seguridad y privacidad

- Autorización por el embudo existente (`ForumAccess`) y RLS forzada en la tabla nueva; un espacio ajeno, de otro curso o de otra institución ⇒ 404 idéntico al de la búsqueda por palabras.
- **La visibilidad es una sola**: el fragmento SQL compartido; las pruebas comparan ambas búsquedas sobre el mismo conjunto de datos (lo oculto no aparece nunca, incluida la regla «responde primero» y el título oculto R8).
- El texto de los mensajes y de la consulta viaja al proveedor de IA configurado por el superadmin, a través del gateway (con su caché de consultas); el job solo corre en instituciones con `AiStatus.embedding()` activo. Se documenta en el ADR y en la guía de despliegue.
- La consulta del usuario nunca se concatena en SQL (parámetro); el vector de la consulta tampoco se registra en logs ni en métricas con el texto.
- Sin entrada libre salvo `q` (2–100) y `mode`; `limit` fijo por configuración (no lo elige el cliente).

## 10. Pruebas (TDD por tarea)

Backend (Testcontainers, proveedor de embeddings falso y determinista: vectores derivados del texto con dimensiones fijas): `V22MigrationTest` (restricciones, cascadas, RLS con dos instituciones, `forum_dot` correcta con casos conocidos, vectores de dimensión distinta rechazados); job: indexa por lotes y es idempotente, reindexa al editar (hash), ignora ocultos y eliminados, respeta `batch-size` y `max-per-tenant-per-tick`, cambia de modelo sin mezclar, `status().embedding()=false` no llama al proveedor, `AI_BUSY` termina la pasada sin error y sin perder lo ya guardado, fallo de una institución no detiene al resto, vector con norma cero o dimensión incorrecta descartado, ningún `embed` dentro de una transacción; consulta: ordena por parecido, aplica el umbral y el tope de candidatos, solo modelo actual, `NOT_READY`, `UNAVAILABLE` (200 con lista vacía) para cada fallo del gateway, aislamiento entre instituciones y entre cursos/espacios, **paridad de visibilidad con la búsqueda por palabras** (oculto, eliminado, «responde primero», título oculto R8, mensajes de otro espacio), validación de `q`, 404 sin acceso; `RlsInvariantTest`, `ModularityTest`, `BackupFlowTest`.
Frontend: selector y estados (vacío, no listo, no disponible, error con datos), cambio de modo conservando el texto, axe, paridad es/en, presupuesto de bundle.

## 11. Despliegue y riesgos

- Migración V22 aditiva (tabla nueva, función SQL). Despliegue: reconstruir `app` ×2 y los Workers; sin ajustes obligatorios (`app.forum.semantic.*` con valores por defecto). La indexación inicial se hace sola por tandas tras el despliegue: **el consumo de IA aparece desde el primer tick**; el superadmin puede apagarlo con `app.forum.semantic.enabled=false`. Orden con migraciones pendientes (V20/V21): Flyway las aplica en orden; comprobar el estado de producción.
- **Riesgos:** (1) el coste de la búsqueda crece con el tamaño del espacio (sin índice vectorial): se mitiga con `max-candidates` y se valida con una prueba de rendimiento sobre un espacio sintético de 5 000 mensajes (el resultado se anota en el ADR; si no es aceptable, el plan prevé pasar a `pgvector` en una entrega posterior); (2) un retraso de unos minutos entre publicar y poder buscar por significado; (3) el contenido de los mensajes sale hacia el proveedor de IA; (4) un fallo del proveedor deja la búsqueda en `UNAVAILABLE` (la de palabras sigue); (5) los tokens de embeddings se registran en 0 (facturación pendiente en el backlog).
- Entrega con el mismo proceso: plan → ejecución por subagentes con revisión por tarea → revisión final → ADR 0048, `docs/deploy.md` §19, guion `memory/tasks/0007-despliegue-busqueda-semantica.md`, estado y aprendizajes en la memoria de Obsidian.

## 12. Enmiendas durante la ejecución

Cambios respecto a lo escrito arriba, decididos durante la implementación y la revisión (rama `feature/busqueda-semantica`, ADR [[0048-busqueda-semantica-del-foro-sin-pgvector]]):

- **`max-candidates` = 2000, no 5000 (R4; §4 y §9, riesgo 1).** El benchmark de la Tarea 3 midió, con 1 024 dimensiones: tope de 2 000 con mediana de 0,27–0,30 s (p95 0,3–0,4 s; 4 a la vez p95 ≈0,4–0,48 s); 5 000 candidatos 0,63 s de mediana y 0,78 s de p95. Consecuencia: en espacios con más de 2 000 mensajes con vector, los más antiguos no se encuentran por significado (sí por palabras). Los candidatos son los más recientes.
- **El parecido no llama a `forum_dot` (R4; §6).** La spec decía «parecido = `forum_dot(v, :q) / (norm * :qnorm)`». `forum_dot` es una función SQL con subconsulta que Postgres no inlinea: 3,3 s con 5 000 candidatos. La consulta usa la misma suma escrita en línea (`EmbeddingStore.DOT`, igual a `forum_dot` con tolerancia 1e-9). Calcular en Java fue más lento bajo carga. `forum_dot` sigue en V22 y solo la usan las pruebas.
- **`text_hash` guarda el hash de la fuente (R3; §3 y §5).** sha256 del título crudo con prefijo (solo en raíces que no son de VIDEO) más `"\n\n"` más el cuerpo, de modo que el cambio se detecta en SQL. Se añadió `forum_post_visible_recent_idx` a V22 (sin publicar, editada en el sitio).
- **Mensajes veneno (§6).** Reintento de cada texto solo si falla el lote, parada tras 2 fallos seguidos, apartado de 6 h en memoria tras 3 pasadas con fallo, y exclusión en SQL de los apartados por hash.
- **Cupo por persona (§7 y §9).** `app.forum.semantic.max-searches-per-user-per-minute` (20, 1..600, ventana fija de un minuto por réplica); pasado el cupo, 200 `UNAVAILABLE` sin llamar al proveedor.
- **Extracto (§7).** Texto plano con las etiquetas quitadas (`<[^>]*(>|$)`).
- **`NOT_READY` (§7).** Se decide con la existencia bruta de vectores del modelo y las dimensiones actuales, sin visibilidad.
- **Espera de 3 s (§7).** Solo acota el permiso de capacidad del gateway; el tiempo del proveedor (hasta 60 s) no queda acotado por ella.
- **Visibilidad (§7).** El predicado se extrajo a un fragmento único, `SearchVisibility`, compartido por las dos búsquedas.
- **Interfaz (§8).** El modo se deriva de `?mode=semantic` y se escribe con `history.replaceState`; la consulta de pago usa `retry:false` y `staleTime` de 5 min; al volver a «Por palabras» el foco pasa a la caja de búsqueda.
- **Fuera de esta rama (§11).** Las peticiones de embed por lote de `BedrockClient` no llevaban `"truncate":"END"` (módulo `ai`); se corrigió después en `fix/bedrock-embed-truncate`.
