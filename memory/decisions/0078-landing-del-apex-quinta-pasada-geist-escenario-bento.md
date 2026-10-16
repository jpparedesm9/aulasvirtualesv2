---
tipo: adr
estado: aceptada
fecha: 2026-10-16
tags: [decision, frontend, landing, diseno, conversion]
---

# ADR-0078 — Landing del apex, quinta pasada: Geist, escenario de color y bento de funciones

## Contexto
La cuarta pasada ([[0077-landing-del-apex-cuarta-pasada-campus-de-muestra]]) puso el campus de muestra en el hero y quitó lo genérico, pero la portada seguía leyéndose como un *wireframe*: toda la página en gris y blanco sin un solo momento de color, titulares en Fraunces (voz editorial que no encaja con una venta B2B a directivos de colegios y universidades) con el titular del hero a cuatro líneas, «Funciones» en zigzag de tres filas blanco sobre blanco, «Para quién» con la mitad derecha vacía (dependía de fotos por segmento que no existen) y confianza, pasos y FAQ como columnas de solo texto. La auditoría se hizo con la skill `design-taste-frontend` (lectura: landing B2B SaaS para coordinadores y directivos, lenguaje limpio y confiado, producto como protagonista; variancia 6, movimiento 4, densidad 4; modo rediseño‑overhaul visual preservando IA, anclas, contratos y pruebas).

## Decisión
- **Una sola voz tipográfica: Geist.** Titulares en `font-display` a peso 600 con `tracking-tighter` (`H2` exportada desde `landing-page.tsx` y reutilizada por precios), cifras con `tabular-nums`; Fraunces deja de usarse en la landing (sigue cargada para los temas). El titular del hero se acorta a dos líneas («Tu campus virtual, listo esta tarde.») y la entradilla a 19 palabras.
- **El campus de muestra sobre un escenario de color.** `CampusPreview` envuelve la ventana en un panel `bg-accent-soft` redondeado que se tiñe con el color de marca elegido (`data-brand`), con la barra de direcciones al estilo navegador y el selector de color dentro del escenario. Es el único color grande del hero; el formulario queda sin marco a la izquierda (5/12) y el escenario a la derecha (7/12), ambos centrados verticalmente.
- **«Funciones» como bento 7 + 5 + 12** con fondos distintos (acento suave, hundido con filete, inverso oscuro) en lugar del zigzag; cada celda lleva su fragmento de interfaz real (`Fragment`, `CategoryTree` y `CHIP` pasan a `ui-fragment.tsx`, compartido por el servidor y por las pestañas cliente).
- **«Para quién» siempre completo:** sin foto del segmento, el panel muestra la estructura típica de ese tipo de institución como fragmento (árbol de categorías con sus píldoras: cohorte, periodo, área, catálogo público), con claves `seg{X}Tree*` en `es`/`en`. Con foto, la foto.
- **Confianza en una fila de cuatro** con icono (`ShieldCheck`, `DatabaseBackup`, `Globe`, `Languages` de lucide, ya dependencia del proyecto) sobre `bg-bg-surface`; así no repite el patrón «titular a la izquierda, lista a la derecha» del FAQ.
- **Cierre sobre el acento suave** (panel redondeado con el `QuickStart`), franja de prueba acotada a cuatro instituciones en pantallas pequeñas (`max-sm:hidden`), y una sola etiqueta por intención: el buscador de aula dice «Entrar a mi aula» como el menú.
- Sin fuentes ni colores nuevos, sin estilos en línea (CSP), mismas anclas (`#crear`, `#como-funciona`, `#funciones`, `#instituciones`, `#precios`, `#entrar`) y los mismos contratos (`useSlugAvailability`, `/register?name&slug&listed`).

## Enmienda (2026-10-16, misma tarde): la portada del campus de muestra es el arte del tema, no una foto
El retrato de stock recortado a 3:1 (`hero.webp`) quedaba pegado a la cara y no decía nada de la institución. La portada del campus de muestra pasa a ser el **arte de portada real del producto** (`SiteArt`, el mismo SVG que ve una institución que todavía no sube su foto), y cada color de marca de la demostración lleva el motivo de un tema del producto: índigo → cuaderno (`aulas`, recorte centrado), verde → claustro (`campus`, centrado), coral → taller (`sunset`, recorte por abajo) y azul → institucional (`aurora`, por abajo). `SiteArt` gana la prop `align` (`center` | `bottom`) para elegir la franja visible en marcos apaisados. La ranura `previewCover` sigue existiendo: con una foto real vuelve a mostrarla. Se borra `frontend/public/landing/hero.webp`. Ventajas: sin foto ajena ni licencias, la portada cambia con el color (una cosa más que reacciona al clic) y lo que se enseña es literalmente lo que la persona recibe el primer día.

## Enmienda 2 (2026-10-16): pasada de detalle con `emil-design-eng`
La portada seguía «pareciendo generada con IA» por detalles, no por la forma. Cambios: (1) el catálogo del campus de muestra deja los rectángulos pastel con círculos (relleno de maqueta) y los estados «Publicado/Programado/Borrador» (son del panel de administración, un visitante nunca los ve) por tarjetas con la forma real de `CourseCard` (portada en degradado `from-accent-soft to-accent`, etiqueta en mayúsculas oculta por debajo de `sm`, título y «N lecciones»; claves `miniTag*`/`miniMeta*`); (2) fuera los tres puntos de navegador de maqueta; (3) temas de la demostración: índigo → institucional (`aurora`), verde → claustro, coral → taller, azul → laboratorio (`slate`), elegidos por cómo recortan a 3:1 (el cuaderno repetía el mismo círculo en portada y miniaturas); (4) el arte entra con un fundido de 250 ms al cambiar de color (`key` + `animate-in`) en vez de cambiar de golpe, y los colores transicionan en 250 ms; (5) `Button` del kit anima también `transform` y se hunde a 0,98 al pulsar (antes el `active:scale` de la landing saltaba porque la transición era solo de colores); misma lista de transición en los botones y píldoras de precios y directorio; (6) curvas con empuje `--ease-out-strong` (0.23, 1, 0.32, 1) y `--ease-in-out-strong` en el tema, usadas en entradas, pulsaciones y animaciones de tw-animate; (7) entrada del hero más corta (400/500 ms, 6–8 px, delays 75/100) con la curva fuerte; (8) el panel de las pestañas entra con un fundido de 200 ms (`key` por segmento); (9) las preguntas frecuentes se despliegan con transición de altura donde el navegador lo soporta (`.av-faq`: `interpolate-size` + `::details-content`); (10) las tarjetas del directorio usan el mismo hover que `CourseCard` (−2 px, 150 ms, sombra `lg`, sin movimiento con movimiento reducido).

## Alternativas descartadas
- Otra foto de stock o generada: cualquier foto en una banda de 3:1 con el nombre encima vuelve a ser un banner genérico y obliga a gestionar derechos; se deja la ranura por si llega una foto propia.
- Mantener Fraunces y solo reordenar: el serif era la principal causa de la sensación «editorial/plantilla» y choca con la interfaz del producto que la propia landing enseña.
- Franja oscura de confianza de página completa: ya se retiró en la cuarta pasada; el único bloque inverso queda dentro del bento (la celda de categorías), que basta como contraste.
- Marquee de instituciones: movimiento sin acción de la persona; la franja estática sigue.

## Consecuencias
- Vitest de `components/landing`, `lib/landing`, `lib/i18n` y `app/platform`: 34 archivos, 246 pruebas en verde (incluida la paridad `es`/`en` y axe en `hero-studio.test.tsx`); `tsc` y `eslint` limpios; `pnpm build` con «✔ Presupuesto OK» (máximo global 293 KB en `/platform/console/design`; `/platform` sin excepción). El build se corrió antes de los tres últimos retoques de clases (confianza en fila, franja acotada, etiqueta del buscador), que no añaden dependencias.
- Verificado en el navegador a 1440 px y 375 px (sin desplazamiento horizontal; el escenario cambia de color al elegir marca y el nombre escrito aparece en la ventana).
- `messages/*.json` se editan línea a línea (ver [[aprendizajes]]): reserializar el JSON produce 1100 líneas de diff falso.
- Pendientes que ya tienen sitio: fotos reales por segmento (`segColegios`…), testimonio con permiso (`TESTIMONIAL`) y el pulido de la landing del [[backlog]].

Relacionado: [[0077-landing-del-apex-cuarta-pasada-campus-de-muestra]] · [[0035-landing-del-apex-y-directorio-publico]] · [[0019-tokens-tema-v2]] · [[0010-frontend-accesibilidad-presupuesto]]
