---
version: 1
slug: "frontend-src-components-landing-landing-page-tsx"
primary_target: "frontend/src/components/landing/landing-page.tsx"
related_targets: []
---

# Surface brief: landing del apex (aulasvirtuales.cloud)

Mode: Persuade. Visitante: directivo/coordinador de una institución (colegio, instituto, universidad, academia, empresa; LatAm, español primero, inglés completo) que evalúa una plataforma de campus virtual. Acción: escribir el nombre de su institución y crear el campus gratis. Proof: el campus de muestra que se arma con lo que escribe, planes y cupos reales (de `GET /api/public/plans`), fragmentos de interfaz con datos de muestra rotulados. Sin testimonios, logos de clientes ni cifras inventadas; ninguna afirmación de funciones que no existan (sin tutor de IA conversacional, sin certificaciones de seguridad).

Brand pinned by the user (2026-11-19): verde bosque #295d38 y logotipo de nube (la nube solo es el logotipo). Segunda ronda (misma fecha), pedido textual: eliminar las nubes decorativas (fila inferior del hero y nubes gigantes del cierre), hero de dos columnas más limpio y compacto, narrativa Hero → Diferenciadores → Cómo funciona → IA → Funcionalidades → Tipos de institución → Seguridad y control → Precios → FAQ → CTA final, precios comparables, una sola FAQ. Los campus de cada institución conservan su propio color y logo.

## Direction contract

THESIS: software educativo serio sobre un campo de verde bosque con superficies blancas y salvia; el producto (el campus que se arma en vivo, la IA que busca en el contenido, los cupos claros) es la prueba, no la ornamentación. Rechaza la decoración infantil (nubes, confeti) y la repetición de la misma tarjeta o tabla.

OWN-WORLD: verde bosque #295d38 en cabecera, hero, cierre y pie; verde casi negro #14301f para la sección de IA y el pie; blanco cálido #faf9f5 y verde salvia #eff4ec como superficies; texto verde-negro #17221b. Geist (700 en titulares). Tarjetas blancas con sombra suave sobre el verde, regla superior en lugar de cajas en la franja de diferenciadores, filas alineadas en precios. Botón primario verde; blanco con texto verde sobre bandas verdes. Foco blanco sobre verde.

STORY: entiende en un vistazo qué es (campus propio con cursos, matrícula, clases en vivo, vídeo e IA, sin instalar), cree porque ve su campus con su nombre y entiende la IA, la seguridad y el precio sin letra pequeña, y actúa escribiendo el nombre y pulsando «Crear mi campus gratis».

FIRST VIEWPORT: cabecera y hero en el mismo verde; izquierda titular blanco de tres frases, descripción y tarjeta blanca con el alta (nombre, dirección en vivo con estado, botón «Crear mi campus gratis», texto de confianza); derecha ventana de navegador con el campus de muestra (cabecera con marca, «continúa donde lo dejaste» con avance, próxima clase en vivo, comunidad) y selector de color funcional. Borde recto hacia la franja de diferenciadores. En móvil: mensaje y alta primero, vista previa después.

FORM: composición existente (hero partido, tres pasos, funciones en celdas, pestañas por tipo) reordenada y ampliada con las secciones de IA y seguridad; no es una tirada del dado; pinned by user: seed: none (unavailable).

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Unresolved
- `logo-lockup.svg` usa `<text>` con fuente de respaldo (sin Geist Bold local para trazos); la landing usa texto HTML.
- Sin `sitemap.xml`/`robots.txt`: el apex y los campus comparten rutas y esos archivos tendrían que decidir por host.
