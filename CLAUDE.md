## Comentarios del código (estándar permanente)

- **Todo comentario de código se escribe en inglés**, siempre (código nuevo o editado, Javadoc/TSDoc, comentarios en línea y de pruebas). Si tocas un archivo con comentarios en español, tradúcelos.
- Formato Natural Docs (`Class:` / `Function:` / `File:`, `Parameters:` / `Returns:` / `Throws:`, sin `@param` en Java): ver `docs/convencion-comentarios-natural-docs.md` y [[0140-comentarios-de-codigo-con-natural-docs]].
- Lo que no es comentario conserva su idioma: textos de interfaz, mensajes de error, claves i18n, y la memoria Obsidian (en español).

## Flujo de trabajo y despliegue (estándar permanente)

- **Por defecto se trabaja directo a `main`, sin *pull request*,** salvo que el usuario pida otra cosa; al terminar, fusiona y empuja a `main` sin preguntar (una sola espera de CI).
- **«Desplegar»** (el usuario lo pide mientras trabajas): fusionar a `main`, empujar, esperar la CI verde de ese commit, pedir al usuario el `approve` en el host y empujar la etiqueta `vX.Y.Z`. **Empujar `main` no despliega; solo la etiqueta.** Nunca empujes una etiqueta sin esa orden ni sin su `approve`.
- Pasos, versiones y qué hacer si falla: [[como-desplegar]] y [[0143-flujo-por-defecto-directo-a-main-y-despliegue-por-etiqueta]].

## Memoria del proyecto (Obsidian vault en memory/)

**Al iniciar una sesión:** leer [[00-index]] y [[estado-actual]] para recuperar contexto.

**Al terminar un trabajo significativo:**
- Actualizar `context/estado-actual.md` (campo `actualizado` + qué cambió).
- Crear un ADR en `decisions/` para cada decisión relevante.
- Registrar aprendizajes en `knowledge/aprendizajes.md`.

**Siempre:** usar wikilinks `[[ ]]` y la skill obsidian-markdown para todas las notas;
mantener las properties (`tipo`, `estado`, `fecha`, `tags`) para que `dashboard.base` funcione.
