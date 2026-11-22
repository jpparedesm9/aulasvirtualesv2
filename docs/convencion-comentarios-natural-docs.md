# Convención de comentarios (Natural Docs)

Guía oficial: <https://www.naturaldocs.org/reference/>. Aquí va lo mínimo para escribir comentarios coherentes en Java y TypeScript. Los comentarios van **en español**, como el resto del proyecto.

## Regla de oro

Un comentario es de Natural Docs cuando su **primera línea es `Palabra clave: Título`**. Va justo encima del elemento que documenta y nunca comparte línea con código. Se explica el **porqué** (contrato, invariantes, decisiones, efectos laterales), no lo que el código ya dice.

## Palabras clave que usamos

| Palabra clave | Se usa en |
|---|---|
| `File:` | Archivo TS con varias piezas (utilidades, `proxy.ts`) |
| `Class:` / `Interface:` / `Enum:` / `Type:` | Clases, registros, interfaces, enums y tipos |
| `Function:` | Métodos, funciones, hooks, componentes |
| `Constant:` / `Variable:` | Constantes y variables exportadas con significado |
| `Constants:` + lista | Grupo de constantes relacionadas |
| `Group:` | Agrupa miembros dentro de un archivo largo |

## Secciones dentro del texto

- Encabezados: línea con mayúscula inicial terminada en `:` tras una línea en blanco (`Parameters:`, `Returns:`, `Throws:`, `About:`, `See Also:`).
- Parámetros: lista de definición `nombre - descripción` bajo `Parameters:`.
- Listas con `-`. Negrita `*texto*`. Un párrafo nuevo se separa con línea en blanco.
- Código de ejemplo: línea `--- Code` (o `--- Java`, `--- TypeScript`) y se cierra con una línea `---`.

## Java

- Bloque `/** ... */`. **No** se usan etiquetas Javadoc (`@param`, `@return`, `@throws`): con ellas el comentario se lee como Javadoc y no como Natural Docs. Su lugar lo ocupan `Parameters:`, `Returns:` y `Throws:`.
- En línea se conservan `{@link X}` y `{@code x}` (leen bien en el IDE). No se escriben `<Nombre>` en Java: Javadoc los trata como HTML.

```java
/**
 * Class: TenantContext
 *
 * Institución activa del hilo actual (ThreadLocal) ...
 */
public final class TenantContext {

    /**
     * Function: runAs
     *
     * Ejecuta la acción con otra institución y restaura la anterior al terminar.
     *
     * Parameters:
     *
     *    tenantId - Institución con la que corre la acción; null limpia el contexto.
     *    action   - Trabajo a ejecutar.
     *
     * Returns:
     *
     *    Lo que devuelva la acción.
     */
    public static <T> T runAs(UUID tenantId, Supplier<T> action) { ... }
}
```

## TypeScript / TSX

- Bloque `/** ... */` con `Palabra clave: Título` en la primera línea. Los enlaces `<Nombre>` sí funcionan.
- Archivos con varias funciones: `File:` al inicio.

```ts
/**
 * Function: safeNext
 *
 * Valida el parámetro `next` de un inicio de sesión para evitar redirecciones abiertas.
 *
 * Parameters:
 *
 *    raw - Valor crudo de la URL.
 *
 * Returns:
 *
 *    Una ruta interna segura o `/`.
 */
```

## Qué documentar primero

1. **Contratos entre módulos**: la API pública de cada módulo (paquete raíz, sin `internal`).
2. **Seguridad y multi-institución**: contexto de institución, permisos, CSP, CSRF, sesión.
3. **Dinero**: PagoPlux, PayPal, facturación, liquidación.
4. **Servicios con reglas de negocio** que no se deducen leyendo la firma.

No se comentan getters, registros triviales ni código que se explica solo.

## Reglas al comentar

- Solo comentarios: nada de cambiar comportamiento, nombres ni formato del código.
- No inventar: todo lo que se afirma se comprueba en el código. Si algo no queda claro, se omite.
- Se conserva el contenido útil de los comentarios existentes (referencias a specs, fechas, hallazgos); se reestructura, no se borra.
- Un comentario desactualizado es peor que ninguno: al cambiar el código se cambia el comentario.
