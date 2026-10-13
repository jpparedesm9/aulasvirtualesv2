---
tipo: adr
estado: aceptada
fecha: 2026-10-13
tags: [decision, foro, busqueda, ia, embeddings, postgres, privacidad]
---

# ADR-0048 — Búsqueda semántica del foro sin `pgvector`

## Contexto
La búsqueda del foro es léxica (`tsvector` en español). Hay IA activa en producción con una sección de embeddings ([[0032-gateway-ia-un-solo-punto-de-entrada]]) y se quiere encontrar mensajes por significado. Es el subproyecto 4b de [[foro-hoja-de-ruta]]. El motor y sus reglas de visibilidad vienen de [[0039-foro-motor-con-espacios]], [[0041-moderacion-posterior]], [[0042-motor-del-foro-por-espacio-y-actividad]] y [[0043-responde-primero-filtro-de-lectura]].

## Decisión
- **Columna `real[]` y producto escalar en SQL, sin `pgvector`.** Migración V22 aditiva: tabla `forum_post_embedding(post_id, space_id, tenant_id, model_id, dimensions, vector real[], norm, text_hash, …)` con RLS forzada, la función `forum_dot(real[], real[])` y dos índices. Por qué: sin cambio de infraestructura (ni extensión ni imagen de Postgres nueva), y la búsqueda es siempre **por espacio** (un muro, una actividad, un vídeo), así que el conjunto a recorrer es pequeño. **Cuándo pasar a `pgvector`:** si hay espacios que superen de forma habitual el tope de candidatos y el alcance temporal deja de ser aceptable, o si se quiere buscar a través de espacios. Alternativa intermedia medida: `ALTER COLUMN vector SET STORAGE MAIN` (no aplicada).
- **Trabajo programado en lugar de cola o indexado en la consulta.** `SemanticIndexScheduler` (cada 2 min, por institución) llama a `SemanticIndexJobs.tick()`. Una consulta nunca indexa. Se descartó una cola porque el estado (qué falta indexar) ya está en la propia base y un tick idempotente lo recupera todo, también tras un cambio de modelo.
- **El vector guarda modelo, dimensiones, hash y norma.** Un cambio de modelo o de dimensiones deja las filas viejas ignorables (la consulta filtra por modelo y dimensiones actuales) y se reindexan. **`text_hash` es el hash de la fuente** (sha256 del título crudo con prefijo, solo en raíces que no son de VIDEO, más `"\n\n"` más el cuerpo), no del texto ya limpio; así el cambio se detecta **en SQL**. El índice `forum_post_visible_recent_idx` está en V22 (sin publicar, editada en el sitio).
- **Trabajo de indexado.** Sonda de embed fuera de transacción y memorizada por tick; embed del lote fuera de transacción; un guardado por vector en su transacción. Lote de 64 y máximo 256 por institución y tick. **Mensajes veneno:** si el lote falla con error del proveedor, se reintenta cada texto solo y se para tras 2 fallos seguidos; tres pasadas con fallo (strikes) apartan el mensaje 6 h en memoria; los apartados se excluyen en SQL con su hash. Coste conocido: en régimen estable el SQL calcula el hash de cada mensaje visible de la institución en cada pasada (≈25 ms por 5 000 mensajes; el arreglo posterior es guardar el hash en `forum_post`); el mapa de apartados en memoria tiene un tope compartido de 10 000 entre instituciones; el aplazamiento es por réplica y se pierde al reiniciar.
- **Modo aparte, sin fusionar rankings.** `GET …/forum/search/semantic` (y la variante por espacio) devuelve los mensajes ordenados por parecido (coseno, umbral 0,30, 20 resultados); la búsqueda por palabras no cambia. No se mezclan puntuaciones de dos sistemas distintos.
- **Visibilidad compartida con la búsqueda por palabras.** El predicado vive en un único fragmento, `SearchVisibility`, que usan las dos búsquedas. Se aplica antes del tope de candidatos (un mensaje oculto no ocupa plaza), sobre el mensaje real y no sobre la fila del vector. El título de una raíz oculta nunca se devuelve.
- **Estados `OK` / `NOT_READY` / `UNAVAILABLE`, siempre 200.** `NOT_READY` si el espacio no tiene ningún vector del modelo actual; `UNAVAILABLE` si la IA está apagada, falla o responde algo inservible, o si la persona agotó su cupo. La búsqueda por palabras sigue disponible.
- **Cupo por persona.** `app.forum.semantic.max-searches-per-user-per-minute` (20, rango 1..600, ventana fija de un minuto por réplica). Cada consulta paga una llamada de embed y la capacidad del modelo es global entre instituciones. Pasado el cupo: 200 `UNAVAILABLE` sin llamar al proveedor.
- **Rendimiento medido y R4 (`forum_dot` no se usa en la consulta).** `forum_dot` es una función SQL con subconsulta y Postgres **no la inlinea**: 3,3 s con 5 000 candidatos. La consulta usa la misma suma escrita en línea (`EmbeddingStore.DOT`, comprobada igual a `forum_dot` con tolerancia 1e-9). Con 1 024 dimensiones y 5 000 vectores en un contenedor de pruebas: con el tope de 2 000 candidatos mediana de 0,27–0,30 s (p95 0,3–0,4 s); con 5 000 candidatos 0,63 s de mediana y 0,78 s de p95; 4 búsquedas a la vez con 2 000 candidatos, p95 ≈0,4–0,48 s. Calcular en Java (traer los vectores) fue más lento bajo carga. **`max-candidates` por defecto 2 000** (la spec decía 5 000). Prueba `SemanticSearchPerformanceTest`. `forum_dot` queda sin uso en producción (solo pruebas): candidata a retirarse en una migración posterior.
- **Extracto en texto plano.** Se quitan las etiquetas con la expresión `<[^>]*(>|$)`; un texto como «a < b y c > d» pierde la parte entre los signos.
- **Sin pantalla para actividades ni vídeos.** El backend sirve las rutas por espacio, pero la interfaz solo ofrece el selector «Por palabras | Por significado» en la búsqueda de la comunidad del curso.

## Consecuencias
- **Retraso de minutos** entre publicar o editar y poder encontrarlo por significado (tick de 2 min y tandas acotadas).
- **Tope de candidatos:** en espacios con más de 2 000 mensajes con vector, los más antiguos no se encuentran por significado (la búsqueda por palabras sí los encuentra). Los candidatos son los más recientes.
- **Privacidad:** el texto de los mensajes se envía al proveedor de IA configurado. **El coste de IA empieza en el primer tick tras desplegar** (reindexado inicial: un embed por mensaje, 64 por lote, máximo 256 por institución y tick). Se apaga con `app.forum.semantic.enabled=false`.
- **Facturación invisible:** los tokens de los embeddings se registran como 0.
- **El tiempo de espera de 3 s** solo acota el permiso de capacidad del gateway; el tiempo del proveedor (hasta 60 s, `ai.provider.timeout_ms`) no lo acota.
- `hasVectors` ignora la visibilidad: decide entre `OK` vacío y `NOT_READY` con la existencia bruta de vectores.
- Un fallo de red del proveedor tras éxitos previos puede apartar 6 h a unos pocos mensajes; el apartado se pierde al reiniciar la réplica.
- Seguimiento fuera de esta rama: las peticiones de embed de Cohere en `BedrockClient` no llevan `"truncate":"END"`; textos largos podrían ser rechazados por el proveedor (el trabajo los aísla, pero quedan sin indexar). Cambio en el módulo `ai`; ver [[backlog]].
- Frontend: el modo semántico va en `?mode=semantic`, escrito con `history.replaceState`; la consulta de pago no reintenta (`retry:false`, `staleTime` de 5 min). La integración con Next no se verificó en un navegador real, solo con un simulacro de prueba.

Spec: `docs/superpowers/specs/2026-10-13-busqueda-semantica-diseno.md` (§12 enmiendas). Plan: `docs/superpowers/plans/2026-10-13-busqueda-semantica.md`. Despliegue: `docs/deploy.md` §19 · guion [[0007-despliegue-busqueda-semantica]].
Relacionado: [[0032-gateway-ia-un-solo-punto-de-entrada]], [[0039-foro-motor-con-espacios]], [[0041-moderacion-posterior]], [[0042-motor-del-foro-por-espacio-y-actividad]], [[0043-responde-primero-filtro-de-lectura]], [[0047-comentarios-de-video-sobre-el-motor-del-foro]], [[0010-frontend-accesibilidad-presupuesto]]
