---
tipo: adr
estado: aceptada
fecha: 2026-10-16
tags: [decision, frontend, landing, diseno, conversion]
---

# ADR-0077 — Landing del apex, cuarta pasada: el campus de muestra como protagonista

## Contexto
La portada de `aulasvirtuales.cloud` es donde se captan clientes. La tercera pasada ([[0035-landing-del-apex-y-directorio-publico]] y siguientes) era correcta y honesta, pero tenía la forma genérica de cualquier landing de SaaS: titular + foto de stock, tarjetas de funciones con *checks*, franja oscura de «confianza» con etiquetas en monoespaciada, cuatro tarjetas de precios iguales y una caja índigo de CTA al cierre. La parte realmente distintiva (el campus en miniatura que se arma al escribir el nombre) estaba escondida como una tarjeta pequeña sobre la foto. Además varias secciones dependían de imágenes (`productCatalog`, `step*`, `benefit*`, `ctaTeam`) que nunca llegaron, y la vocabulario de los botones no era uniforme («Crear mi aula» frente a «Crear mi institución»).

## Decisión
- **La demostración es el hero.** `CampusPreview` (`src/components/landing/campus-preview.tsx`) muestra una ventana de navegador con la portada pública tal como quedaría: barra con la dirección real, cabecera con monograma y nombre, portada (la foto de `hero.webp` pasa a ser la portada del campus de muestra, recortada a 3:1) y catálogo con tres cursos. Reacciona al nombre escrito y al color de marca (`data-brand`, ya existente en `tailwind.css`). Ocupa 7/12 del hero en escritorio; en móvil va justo debajo del formulario.
- **Una voz propia para la landing:** titulares en Fraunces (serif óptica ya cargada para los temas) a peso 500; Geist en cuerpo e interfaz; Geist Mono **solo** para direcciones. Sin fuentes nuevas, sin colores nuevos, sin franja oscura.
- **Solo tres cosas con marco:** la vista previa, los planes y las tarjetas del directorio. El resto son secciones abiertas sobre el papel con filetes.
- **Secciones:** franja «Ya enseñan aquí» bajo el hero con las instituciones del directorio (`ProofStrip`; se omite sin directorio o vacío); «Cómo funciona» como línea de tiempo (sí es una secuencia); «Funciones» con tres **fragmentos de interfaz real** (secciones del curso con estados y fecha, métodos de matrícula con totales, árbol de categorías con visibilidad) en vez de listas con *checks*; ficha de confianza abierta (`dl` con filetes); precios con el plan gratuito diferenciado (fondo hundido, botón secundario) y «contactar ventas» como fila, no como tarjeta; **lanzador compacto al cierre** (`QuickStart`, mismo contrato que el del hero vía el hook compartido `useSlugAvailability`); «Entrar a mi aula» como fila sobre el pie (`#entrar` se conserva).
- **Copia veraz y uniforme:** todos los botones dicen «Crear mi aula»; la nota del hero muestra el tramo gratuito real (`heroNoteFree` con `maxUsers` del plan `FREE`) y cae a un texto general sin planes; «sin tarjeta» es cierto porque el registro no pide pago.
- **Fuera:** la sección «captura real del producto» y las ranuras de imagen que nunca se llenaron (`media.ts` queda con `previewCover` y las cuatro fotos por segmento), las etiquetas mono de la franja de confianza, el conmutador de idioma en mayúsculas mono y el CSS `.av-marquee` sin uso.

## Alternativas descartadas
- Mantener el retrato como imagen del hero y agrandar la tarjeta: la foto no dice nada del producto y en móvil empujaba la demostración una pantalla abajo.
- Cambiar las fuentes (una serif con ejes `SOFT`/`WONK`): obligaba a cargar más ejes de Fraunces en todas las páginas; con `opsz` basta.
- Marquee de logos: movimiento sin acción del usuario; una fila estática con enlace al directorio cumple lo mismo.

## Consecuencias
- Ruta `/platform` dentro del presupuesto (el máximo global sigue en 293 KB en `/platform/console/design`). Vitest de la landing y de los mensajes en verde (46 pruebas, con `hero-studio.test.tsx` nuevo: vista previa, color de marca, envío al registro y dirección ocupada); `tsc`, `eslint` y `pnpm build` limpios.
- Las imágenes por segmento (`segColegios`…) siguen siendo opcionales; sin ellas las pestañas van en una columna.
- Pendiente: fotos reales por segmento y un testimonio con permiso (`TESTIMONIAL`), que ya tienen sitio.

Relacionado: [[0035-landing-del-apex-y-directorio-publico]] · [[0060-modelo-de-negocio-dos-modos-de-institucion]] · [[0010-frontend-accesibilidad-presupuesto]]
