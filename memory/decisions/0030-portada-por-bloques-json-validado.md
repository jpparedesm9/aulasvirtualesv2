---
tipo: adr
estado: aceptada
fecha: 2026-10-09
tags: [decision, portada, editor, seguridad, frontend, rendimiento, accesibilidad]
---

# ADR-0030: Portada de la institución como bloques de JSON validado

## Contexto
Moodle ofrece una «página principal del sitio» con ajustes y un editor de bloques limitado. Aquí se quería algo más cercano a Wix: que el administrador diseñe sin código la cara pública de su institución, con borrador, vista previa responsive y publicación. Hasta ahora un visitante que entraba al dominio de una institución no veía nada suyo: `proxy.ts` marcaba `/` como ruta protegida y lo redirigía a `/login`. La portada debía **reemplazar al login como puerta de entrada** sin romper la accesibilidad ([[0010-frontend-accesibilidad-presupuesto]]), el tema por tokens ([[0016-temas-tokens]]) ni el presupuesto de 300 KB por ruta. Spec: `docs/superpowers/specs/2026-10-09-portada-editable-y-mantenimiento-diseno.md`; plan: `docs/superpowers/plans/2026-10-09-portada-y-mantenimiento.md`.

## Decisión
**Contenido**
- La portada es un **documento JSON tipado** (`schemaVersion`, lista de bloques con `id`, `type`, `hidden`, `props`) validado **en el servidor** al guardar el borrador y al publicar; el frontend valida con el mismo esquema (zod) solo como ayuda. **Nada de HTML ni CSS del usuario**: todo se pinta con los tokens del tema.
- **12 tipos de bloque**: `hero`, `richText`, `image`, `features`, `featuredCourses`, `announcement`, `faq`, `cta`, `video`, `loginCard`, `footer`, `spacer`. Lista cerrada; máximo 40 bloques, 2.000 caracteres por texto y 200 KB por documento.
- **Textos localizados** `{es, en, …}`: el idioma por defecto de la institución es obligatorio y los demás caen a él.
- **Markdown en subconjunto y con política de «falla cerrado»**: solo enlaces en línea `[t](u)`, negrita, cursiva y listas. El validador rechaza enlaces por referencia, HTML crudo (`<[A-Za-z/!?]`), autoenlaces y destinos con `&` o `\` (una decodificación de entidades podría producir `//host`). El renderizador del frontend soporta solo ese subconjunto, sin enlaces automáticos, y vuelve a comprobar cada `href`.
- **URLs**: solo `https:` o rutas relativas internas; los enlaces externos llevan `rel="noopener noreferrer"`. Los botones aceptan `&`; los destinos de Markdown, no (el frontend usa `safeHref` y `safeMarkdownHref`, a juego con el backend).
- **Imágenes**: referencia a un `assetId` de propósito nuevo `SITE_IMAGE`, **público** (como el logo), subido a S3 con URL prefirmada; el servidor comprueba que sea `SITE_IMAGE`, `READY` y de la misma institución. Texto alternativo obligatorio o marca «decorativa». Solo JPEG/PNG/WebP/AVIF, máx. 5 MB.
- **Vídeo: solo YouTube** (`youtube-nocookie`) en esta entrega.
- **Cursos destacados elegidos por id** (1–12 `courseIds`): hoy el catálogo no tiene «curso público», así que publicar equivale a consentir que se muestren; el endpoint público devuelve solo los elegidos en la portada **publicada** que sigan existiendo y visibles (un curso borrado u oculto se omite sin error).

**Ciclo de vida**
- Tablas `site_home` (borrador, publicado, versiones, `show_to_signed_in`) y `site_home_revision` (migración V14). Flujo borrador → publicar → **20 revisiones** (poda en la misma transacción) → restaurar **al borrador**, no al publicado.
- **Versión optimista**: `PUT …/draft` con `expectedVersion`; otra sesión que guardó antes da `409 VERSION_CONFLICT`.
- **La portada por defecto la dibuja el frontend** cuando no hay nada publicado (héroe con el nombre de la institución y «Ingresar»): las instituciones existentes funcionan al desplegar sin migrar datos.
- **`/` pública con protección BLANDA en el proxy**: ya no redirige a `/login`. Quitar `/` de las rutas protegidas sin más mostraría la portada a quien tiene el access vencido pero un refresh válido (parecería deslogueado). Por eso, sin access válido, con la cookie `av_kind=USER` y sin ser un prefetch, `/` redirige a `/bff/auth/refresh?next=/`; sin `av_kind` es la portada pública. Una sesión de plataforma en un host de institución se trata como visitante.
- **Ajuste «Mostrar la portada a quien ya ingresó»**: con sesión, `/` muestra el panel; si el ajuste está activo y hay portada publicada, esta va encima. Con el ajuste activo y nada publicado, solo el panel (sin héroe por defecto).
- Lectura pública con caché de 60 s en el BFF (etiqueta `site:${host}`, invalidada al publicar con `revalidateTag`), una sola petición con `assets` y `courses` resueltos, y datos en paralelo según [[0029-feedback-de-navegacion-sin-loading-tsx]]. El tipo de bloque `loginCard` solo ofrece «Ingresar» (ver «Consecuencias»).

**Arquitectura del editor (`/admin/site`)**
- **Reductor puro** (sin efectos) para el estado del documento, con selección, agregar/mover/duplicar/ocultar/eliminar y deshacer. El deshacer se **agrupa por ráfagas**: una acción `update` lleva una clave de `coalesce` y una marca de tiempo, y las ediciones de la misma clave dentro de 1 s se funden en una entrada (sin esto cada pulsación empujaba un snapshot y un borrado de bloque dejaba de poder deshacerse).
- **Política de autoguardado**: el documento se valida con zod antes de enviar; si es inválido (p. ej. un texto obligatorio vaciado al escribir) **se pausa el guardado** y se avisa «cambios sin guardar: corrige los campos marcados» en vez de provocar un 422. Un solo guardado en vuelo (single-flight). Si un guardado pierde la respuesta, el fallo ambiguo se **resuelve** para que no se convierta en un falso conflicto 409 contra el propio guardado del usuario. Al salir (desmontaje del SPA) hay un guardado con `keepalive`, y una guarda de salida avisa si quedan cambios (`beforeunload`).
- **Bloques con `@container` y marco de dispositivo a escala**: los bloques usan *container queries*, y el marco del dispositivo pinta la página a su ancho nominal (escritorio 75 rem, tableta 48 rem, móvil 24 rem) y la reduce con `transform: scale` al ancho disponible, de modo que la vista previa coincide con el dispositivo. La hoja de propiedades móvil es no modal.
- **Los bloques que no pueden existir válidos sin entrada** (`image`, `featuredCourses`, `video`) exigen una semilla: la paleta lista el tipo solo si hay un diálogo registrado (`SEED_DIALOGS`) que pide antes la imagen, los cursos o la URL de YouTube.
- **Trozos diferidos y regla del presupuesto de bundle**: los diálogos y paneles del editor (historial, plantillas, conflicto, barra de guardado, estado, ajustes) cargan con `React.lazy` mediante `lazyPiece`; solo `LazySiteEditor` usa `next/dynamic`. `scripts/check-bundle.mjs` solo ve los trozos de `next/dynamic`; lo que se monta al cargar la ruta (barra de guardado, estado, interruptor de ajustes) **cuenta como parte de la ruta utilizable** aunque viva en un `React.lazy` que el gate no ve. La regla quedó escrita en la cabecera de `check-bundle.mjs`; se recortó hasta quedar bajo 300 KB (la salida pre-aprobada, subir esa única ruta de admin a 310 KB enmendando el ADR-0010, no hizo falta).

## Consecuencias
- Sin XSS ni CSS roto por contenido de usuario, y la portada hereda tema, contraste y movimiento reducido. A cambio, el diseño tiene los límites del catálogo de bloques: nada de posicionamiento libre.
- La validación fail-closed rechaza prosa legítima como «[nota]: x» o «a<b» en los textos Markdown, y no admite `?a=1&b=2` en enlaces Markdown (los botones sí). Relajable más adelante decodificando entidades en el escáner.
- **`/` de cada institución deja de redirigir a `/login`** y muestra la portada por defecto desde el despliegue: hay que avisar a las instituciones (`docs/deploy.md` §11).
- Una portada publicada es de lectura pública: los cursos elegidos se exponen aunque no haya sesión.
- Costes aceptados durante la ejecución (rulings del libro de ejecución): el bloque `image` puede desplazar el diseño al cargar porque el modelo no guarda dimensiones; `loginCard` no ofrece «Crear cuenta» porque las instituciones no tienen ruta de registro propio (`/register` solo existe en el host de plataforma; `registrationOpen` se acepta y no se usa); el editor no tiene «+» entre bloques (la paleta inserta tras el seleccionado); el bloque de vídeo no admite archivos en S3 (no hay propósito de subida para vídeos de la portada y esos vídeos esquivarían la cuota de vídeo de los cursos); el renderizador acepta `http` solo para asset URLs en hosts de bucle local (`localhost`, `127.0.0.1`, `[::1]`, `*.localhost`) para que el almacenamiento de desarrollo y E2E funcione; el backend sigue exigiendo `https`.
- Una brecha del plan se cerró en marcha: la vista de administración (`GET /api/tenant/site/home`) devuelve un mapa `assets` (assetId → URL pública) y «completar» una imagen devuelve su `url`, para que el editor muestre imágenes del borrador tras recargar.
- Deudas menores en [[backlog]] («Deudas menores de portada y mantenimiento»). Estado y cifras en [[estado-actual]].

## Alternativas descartadas
- **HTML/CSS libre del usuario**: máxima libertad, pero exige un saneador (superficie de XSS), rompe contraste y presupuesto y no garantiza el móvil.
- **Lienzo con posicionamiento por píxeles** (Wix literal): frágil en móvil y de accesibilidad pobre (orden de lectura, foco); los bloques ordenados con propiedades dan la misma agilidad con garantías.
- **Constructor de páginas genérico** (varias páginas y menús): fuera de alcance de esta entrega; la portada es una sola página y lo demás va al backlog.
- **Mostrar siempre todos los cursos visibles** en vez de elegirlos: listar exige `course:browse` y no existe «curso público»; elegir por id convierte la publicación en un consentimiento explícito.

Relacionado: [[0031-modo-mantenimiento-por-institucion]] · [[0016-temas-tokens]] · [[0010-frontend-accesibilidad-presupuesto]] · [[0029-feedback-de-navegacion-sin-loading-tsx]] · [[0024-respaldo-nativo-institucion]] · [[0025-archivos-solo-en-s3-videos-bunny]] · [[decisions/README|ADR]]
