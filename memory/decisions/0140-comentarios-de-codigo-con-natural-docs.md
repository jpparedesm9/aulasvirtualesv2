---
tipo: adr
estado: aceptada
fecha: 2026-11-22
tags: [decision, documentacion, codigo, natural-docs, java, typescript]
---

# ADR-0140: Los comentarios del código siguen la convención Natural Docs

## Contexto
El usuario pidió seguir los lineamientos de <https://www.naturaldocs.org> y comentar el código más importante para tener más control de lo que se hace. El proyecto ya tenía Javadoc y comentarios TS abundantes en español, pero sin estructura común (muchos sin `Parameters:`/`Returns:`, otros con HTML o etiquetas `@param`) y varios archivos centrales sin ningún comentario (`TenantContext`, por ejemplo).

## Decisión
- Convención escrita en `docs/convencion-comentarios-natural-docs.md`: primera línea `Class:` / `Function:` / `File:` / `Type:` / `Constant:`, secciones `Parameters:`, `Returns:`, `Throws:`, bloques `--- Code`, todo **en español**.
- **Java:** sin etiquetas `@param`/`@return`/`@throws` (con ellas Natural Docs lee el comentario como Javadoc); se conservan `{@link}` y `{@code}`; nunca `<Nombre>` ni HTML.
- **TypeScript:** `/** */` con enlaces `<Nombre>` permitidos.
- Alcance de esta primera pasada (solo comentarios, comprobado archivo a archivo contra `HEAD` quitando comentarios): ~420 archivos, el contrato público de cada módulo del backend, seguridad y contexto de institución, dinero (PagoPlux, billing, membership, withdrawal), calificación y matrícula, y en el frontend `proxy.ts`, BFF, auth, CSP/CSRF, tenant y los hooks de dominio.
- Qué priorizar en adelante: contratos entre módulos, seguridad/multi-institución, dinero y reglas de negocio que la firma no revela. No se comentan getters ni código autoexplicativo.

## Consecuencias
- Código nuevo: sigue la guía. Un comentario desactualizado es peor que ninguno: se cambia con el código.
- **No se instaló Natural Docs ni se generó HTML**; la convención es de escritura. Generarlo exigiría un `Project.txt` y soporte de lenguaje (sin verificar para Java/TypeScript).
- Quedó sin comentar la mayoría de los internos de menor valor, los `*.test.*` y los DTO espejo (`lib/api/types.ts`).
- Los agentes anotaron hallazgos sospechosos en el código **sin corregirlos** (ver [[estado-actual]]).

Relacionado: [[aprendizajes]].
