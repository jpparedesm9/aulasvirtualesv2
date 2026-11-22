## Comentarios del código (estándar permanente)

- **Todo comentario de código se escribe en inglés**, siempre (código nuevo o editado, Javadoc/TSDoc, comentarios en línea y de pruebas). Si tocas un archivo con comentarios en español, tradúcelos.
- Formato Natural Docs (`Class:` / `Function:` / `File:`, `Parameters:` / `Returns:` / `Throws:`, sin `@param` en Java): ver `docs/convencion-comentarios-natural-docs.md` y [[0140-comentarios-de-codigo-con-natural-docs]].
- Lo que no es comentario conserva su idioma: textos de interfaz, mensajes de error, claves i18n, y la memoria Obsidian (en español).

## Memoria del proyecto (Obsidian vault en memory/)

**Al iniciar una sesión:** leer [[00-index]] y [[estado-actual]] para recuperar contexto.

**Al terminar un trabajo significativo:**
- Actualizar `context/estado-actual.md` (campo `actualizado` + qué cambió).
- Crear un ADR en `decisions/` para cada decisión relevante.
- Registrar aprendizajes en `knowledge/aprendizajes.md`.

**Siempre:** usar wikilinks `[[ ]]` y la skill obsidian-markdown para todas las notas;
mantener las properties (`tipo`, `estado`, `fecha`, `tags`) para que `dashboard.base` funcione.
