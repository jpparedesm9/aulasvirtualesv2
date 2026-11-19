---
name: AulasVirtuales
description: Plataforma de campus virtuales; verde bosque y una nube blanca como marca de la plataforma, sobre un sistema de tokens semánticos que cada institución reescribe con su propio color.
colors:
  forest-600: "#295d38"
  forest-700: "#1f4a2c"
  forest-900: "#14301f"
  forest-950: "#0e2417"
  forest-500: "#3a7d4f"
  forest-200: "#c3dfcb"
  forest-100: "#e1efe5"
  forest-50: "#f1f7f2"
  cloud-white: "#ffffff"
  app-ground: "#f7faf7"
  sunken-ground: "#f0f5f1"
  ink-primary: "#17221b"
  ink-default: "#27322b"
  ink-muted: "#5c685f"
  ink-subtle: "#7c887f"
  border-subtle: "#dfe8e1"
  border-default: "#cbd7ce"
  accent-soft: "#e6f1e9"
  status-success: "#12b76a"
  status-info: "#2e90fa"
  status-warning: "#f79009"
  status-danger: "#f04438"
  status-xp: "#e8a300"
  demo-iris: "#5d54e8"
  demo-sky: "#175cd3"
  demo-coral: "#d63b1f"
typography:
  display:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "clamp(2.25rem, 5vw, 3.4rem)"
    fontWeight: 700
    lineHeight: 1.02
    letterSpacing: "-0.035em"
  headline:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "clamp(1.875rem, 4vw, 3rem)"
    fontWeight: 600
    lineHeight: 1.05
    letterSpacing: "-0.035em"
  title:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "clamp(1.5rem, 3vw, 1.875rem)"
    fontWeight: 600
    lineHeight: 1.25
    letterSpacing: "-0.02em"
  body:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "1rem"
    fontWeight: 400
    lineHeight: 1.625
    letterSpacing: "normal"
  label:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "0.875rem"
    fontWeight: 500
    lineHeight: 1.4
    letterSpacing: "normal"
  mono:
    fontFamily: "Geist Mono, ui-monospace, Menlo, monospace"
    fontSize: "0.875rem"
    fontWeight: 400
    lineHeight: 1.4
rounded:
  sm: "6px"
  md: "10px"
  lg: "14px"
  xl: "20px"
  2xl: "24px"
  full: "9999px"
spacing:
  "4": "8px"
  "5": "12px"
  "6": "16px"
  "8": "24px"
  "9": "32px"
  "10": "40px"
  "12": "72px"
  "13": "96px"
  control-sm: "32px"
  control: "40px"
  control-lg: "48px"
components:
  button-brand-primary:
    backgroundColor: "{colors.forest-600}"
    textColor: "{colors.cloud-white}"
    rounded: "{rounded.lg}"
    height: "{spacing.control-lg}"
    padding: "0 32px"
  button-on-green:
    backgroundColor: "{colors.cloud-white}"
    textColor: "{colors.forest-700}"
    rounded: "{rounded.md}"
    height: "{spacing.control}"
    padding: "0 24px"
  button-on-green-hover:
    backgroundColor: "{colors.forest-50}"
  button-strong:
    backgroundColor: "{colors.forest-900}"
    textColor: "{colors.cloud-white}"
    rounded: "{rounded.lg}"
    height: "{spacing.control-lg}"
    padding: "0 32px"
  form-card:
    backgroundColor: "{colors.cloud-white}"
    textColor: "{colors.ink-default}"
    rounded: "{rounded.2xl}"
    padding: "32px"
  feature-cell-soft:
    backgroundColor: "{colors.accent-soft}"
    rounded: "{rounded.2xl}"
    padding: "36px"
  band-forest:
    backgroundColor: "{colors.forest-600}"
    textColor: "{colors.cloud-white}"
  band-footer:
    backgroundColor: "{colors.forest-900}"
    textColor: "{colors.forest-200}"
---

# Design System: AulasVirtuales

## Overview

**Creative North Star: "El campus bajo una nube"**

El sistema tiene dos capas que no se mezclan. La capa de plataforma es la marca de AulasVirtuales: verde bosque, una nube blanca de formas simples y papel claro con un leve tinte verde. Se ve en la portada pública del apex (cabecera, hero, cierre y pie) y en el logotipo. Debajo hay un sistema de tokens semánticos (`bg-*`, `fg-*`, `accent`, `status-*`) que cada institución reescribe con su propio color mediante la hoja `/theme.css`. Por eso el verde es la marca de la plataforma y no el color de los campus: dentro de un campus manda el acento de esa institución.

La portada es de bandas. Cuatro bandas de verde bosque (cabecera fija, hero, cierre, pie) enmarcan secciones de papel claro. El hero termina en un horizonte de nubes blancas enteras cuyas bases planas se apoyan en el borde, con el color de la sección siguiente, de modo que la banda acaba en nubes y no en una raya. Las formas de la interfaz son planas y de color sólido. El único formulario del hero vive en una tarjeta blanca para conservar el contraste sobre el verde.

El carácter es sereno, concreto y legible: Geist en un solo registro, interletraje apretado en los titulares, interfaz real en pequeño (fragmentos de la app) en lugar de ilustración.

**Key Characteristics:**
- Verde bosque `#295d38` como campo de color de plataforma; blanco como único color sobre él.
- Nube de tres círculos y base plana, siempre de un solo color y sin trazo.
- Bandas verdes con papel claro entre ellas; las secciones se alternan con `bg-app`, `bg-surface` y `bg-sunken`, no con sombras.
- Tokens semánticos reasignables por tenant; la marca de plataforma usa la escala `forest-*` directa solo en la portada y el logotipo.
- Sin fotografías ni imágenes raster de marca; el logotipo, las nubes y los fragmentos son código.

## Colors

Paleta de verde bosque sobre neutros de papel con tinte verde; el color de cada campus entra solo por el acento.

### Primary
- **Verde bosque de plataforma** (`forest-600`, #295d38): campo de cabecera, hero y cierre; también el acento por defecto (`--accent`), el enlace (`--fg-link`) y el tema `leaf` de la demostración. Texto blanco sobre él.
- **Bosque profundo** (`forest-700`, #1f4a2c): hover del acento y del enlace; texto del botón blanco sobre el verde.
- **Bosque noche** (`forest-900`, #14301f): pie, tarjeta ancha oscura de funciones (`bg-inverse`) y botón `strong`. `forest-950` (#0e2417) es su hover.
- **Bosque medio** (`forest-500`, #3a7d4f): anillo y borde de foco por defecto.

### Secondary
- **Bosque claro** (`forest-200`, #c3dfcb / `forest-100`, #e1efe5): texto secundario sobre las bandas verdes (enlaces del pie, entradillas). `forest-50` (#f1f7f2) es el hover del botón blanco.

### Neutral
- **Nube** (`cloud-white`, #ffffff): logotipo, texto sobre verde, tarjetas de formulario y superficies.
- **Papel verdoso** (`app-ground`, #f7faf7): fondo de la app; `sunken-ground` (#f0f5f1) para zonas hundidas y el cierre previo.
- **Tinta** (`ink-primary` #17221b, `ink-default` #27322b, `ink-muted` #5c685f, `ink-subtle` #7c887f): jerarquía de texto sobre papel.
- **Bordes** (`border-subtle` #dfe8e1, `border-default` #cbd7ce): reglas y contornos; `accent-soft` (#e6f1e9) tiñe celdas y el escenario del campus de muestra.
- **Estado** (`status-*`): éxito #12b76a, info #2e90fa, aviso #f79009, peligro #f04438, XP #e8a300. Son rellenos y puntos; el texto de estado usa `status-*-fg` (mezcla al 55 % con la tinta primaria) para llegar a 4,5:1.
- **Colores de demostración** (`demo-iris` #5d54e8, `demo-sky` #175cd3, `demo-coral` #d63b1f): solo para el selector de color del campus de muestra (`data-brand`), no son marca.

### Named Rules
**The Platform-Not-Tenant Rule.** El verde bosque es la marca de la plataforma. Dentro de un campus el color es el de la institución, vía `--accent`; nunca fijar `forest-*` en componentes de la app, solo en la portada y el logotipo.

**The White-On-Green Rule.** Sobre las bandas de verde bosque el único color es el blanco y sus tintes (`white/10`, `white/15`, `forest-100`, `forest-200`). Los controles sobre ellas son blancos o transparentes con relleno blanco al apuntar; nunca un segundo acento.

**The Papered Form Rule.** Un campo de formulario no se pinta sobre verde: va dentro de una tarjeta blanca (`bg-surface`) para conservar el contraste.

## Typography

**Display Font:** Geist (con `ui-sans-serif, system-ui, sans-serif`)
**Body Font:** Geist (misma familia)
**Label/Mono Font:** Geist Mono (con `ui-monospace, Menlo, monospace`) para direcciones y dominios; Fraunces (serif) solo en numerales (`ds-numeral`).

**Character:** Una sola familia sans con el peso y el interletraje haciendo la jerarquía; los titulares se aprietan (-0.035em) y el cuerpo respira. La base es 15 px en la app.

### Hierarchy
- **Display** (700, `text-4xl` → `sm:text-5xl` → `lg:text-[3.4rem]`, 1.02): titular del hero, blanco sobre verde.
- **Headline** (600, `text-3xl` → `sm:text-4xl` → `lg:text-5xl`, 1.05, balanceado): titular de cada sección (`H2`).
- **Title** (600, `text-2xl` → `sm:text-3xl`, tight): titular de celda de funciones (`H3`); pasos usan 600 a `text-3xl` para el tiempo.
- **Body** (400, 1rem, 1.625, `text-pretty`): máximo de 40 a 64 ch en los párrafos de apoyo (`max-w-[40ch]`, `max-w-[64ch]`); entradilla del hero a 42 ch en `text-lg`.
- **Label** (500, 0.875rem): botones, enlaces de navegación, etiquetas de campo; chips a 11 px (`text-2xs`, 600).
- **Overline** (`ds-overline`, 600, 11 px, 0.08em, mayúsculas) existe en el sistema de la app; la portada no lo usa.

### Named Rules
**The Tight Voice Rule.** Todo titular en Geist con `tracking-tighter` o `tracking-tight`; ninguno en una cara de sistema distinta ni en serif (Fraunces queda para numerales).

## Layout

Contenedor `max-w-7xl` con `px-6 / sm:px-9 / lg:px-10` (`WRAP`). Las secciones usan `py-12` y `lg:py-13` (72 px y 96 px). La escala de espaciado no es la de Tailwind: las claves enteras son px (1=2, 4=8, 6=16, 8=24, 9=32, 12=72, 13=96); `gap-2` son 4 px.

Mobile first. El hero es una rejilla de 12 columnas: titular y tarjeta de alta a la izquierda (5), campus de muestra a la derecha (7); bajo `lg` el campus completo cae debajo del pliegue y el formulario lleva un campus mínimo (monograma, nombre y color). La sección de funciones es 7 + 5 con una celda ancha de 12 debajo. Controles de 32, 40 y 48 px (`control-sm|control|control-lg`). Los enlaces internos hacen scroll suave salvo con movimiento reducido, y las secciones llevan `scroll-mt-16` por la cabecera fija de 64 px.

## Elevation & Depth

Híbrido, con predominio tonal. La profundidad entre secciones viene del cambio de fondo (`bg-app`, `bg-surface`, `bg-sunken`, bandas verdes) y de reglas de 1 px; las sombras se reservan para lo que flota sobre un campo de color.

### Shadow Vocabulary
- **Tarjeta sobre verde** (`shadow-xl`: `0 28px 64px rgba(15,15,12,.12), 0 8px 20px rgba(15,15,12,.05)` + `ring-1 ring-black/5`): tarjeta de alta del hero, tarjeta del cierre, ventana del campus de muestra.
- **Fragmento** (`shadow-md`: `0 6px 16px rgba(15,15,12,.06), 0 2px 4px rgba(15,15,12,.04)` + anillo interior `border-subtle`): fragmentos de interfaz.
- **Reposo** (`shadow-xs`: `0 1px 2px rgba(15,15,12,.04)`): tarjetas de curso de la demostración.
- **Foco** (`--shadow-focus`: `0 0 0 4px rgba(41,93,56,.22)`): halo del `focus-ring`; el tema lo reasigna.

### Named Rules
**The Inverse Focus Rule.** Sobre las bandas verdes el foco es un contorno blanco de 2 px con 2 px de separación (`focus-ring-inverse`); el anillo verde normal no se distingue ahí. Fuera de ellas, `focus-ring`.

**The Flat Cloud Rule.** La nube es sólida, de un color, sin trazo, degradado ni sombra. La transparencia de la nube de fondo va en el SVG entero (`opacity: .1`), nunca por forma, para que los círculos solapados no se vean como piezas.

## Shapes

Esquinas generosas y consistentes: tarjetas y celdas 24 px (`rounded-2xl`), ventanas y fragmentos 20 y 14 px, botones 14 px (lg) o 10 px (md), chips y monogramas pequeños 6 px, píldoras y selectores de color circulares. La nube es la forma de firma: tres círculos (r 10,5 / 14,5 / 13) y un rectángulo de base plana en un lienzo de 64×42; la versión `tight` recorta el lienzo a 64×38,5 para que la base se apoye sin rendija. El icono de aplicación es un cuadrado de 10/40 de radio en `forest-600` con la nube blanca.

## Components

### Buttons
- **Shape:** 14 px en `lg` (48 px de alto), 10 px en `md` (40 px), 6 px en `sm`.
- **Primary (campus y hero):** `bg-accent` con `fg-on-brand`, hover `accent-hover`, escala 0,98 al pulsar. Por defecto es el verde bosque; en un campus es el color de la institución.
- **On-green (cabecera):** fondo blanco, texto `forest-700`, hover `forest-50`, activo `forest-100`, foco inverso. Es el CTA sobre las bandas.
- **Strong:** `fill-strong` (`forest-900` por defecto) con texto blanco; CTA de precios y de respaldo.
- **Secondary / Ghost / Danger:** variantes del sistema de la app (`ring-1` sobre `fill-subtle`, transparente, contorno peligro).

### Cards / Containers
- **Form card:** `bg-surface`, 24 px, `shadow-xl`, `ring-black/5`, padding 24 px (32 px desde `sm`).
- **Feature cells:** `accent-soft`, `bg-sunken` con anillo, o `bg-inverse` (`forest-900`) con texto blanco; 24 px, padding 28 a 36 px.
- **Fragment:** pieza real de la app en pequeño: `bg-surface`, 20 px, `shadow-md`, cabecera con regla inferior; decorativa (`aria-hidden`).

### Inputs / Fields
- **Style:** `Input` de la app, 48 px de alto en la portada (`h-control-lg`), 14 px, borde `border-default`, base `text-base`.
- **Focus:** `focus-ring` (contorno 2 px `border-focus`, separación 2 px, halo de 4 px).
- **Estado de la dirección:** punto de 8 px (neutro, citrus, éxito, peligro, aviso) y texto en `status-*-fg`; tipografía mono para la dirección.

### Navigation
Barra fija de 64 px sobre `forest-600` con `border-white/10`; logotipo blanco, enlaces `forest-100` que pasan a blanco con fondo `white/10`, idioma, «Entrar» y el CTA blanco; bajo `lg` un botón de menú (`white/10`) despliega una lista sobre el mismo verde. Foco inverso en todo.

### Cloud mark, logotipo y horizonte (signature)
- **CloudMark / AulasLogo:** nube en `currentColor` y la palabra «AulasVirtuales» en Geist 700, 17 a 20 px, interletraje `tracking-tighter`; blanco sobre verde (`on-dark`), `forest-600` y `forest-900` sobre claro (`on-light`). El nombre es texto real.
- **CloudHorizon:** hasta 12 nubes enteras de 5 a 10,5 rem al pie de una banda, con el color de la sección siguiente (`bg-app` o `bg-surface`); se reducen a 6 bajo `sm` y a 9 bajo `lg`.
- **CloudField:** una nube blanca al 10 % de opacidad detrás del contenido (hero bajo `lg`, cierre), que deriva 3 rem en 38 a 52 s y se detiene con movimiento reducido.

## Do's and Don'ts

### Do:
- **Do** usar `forest-600` (#295d38) como campo de color de plataforma y blanco como único color sobre él.
- **Do** apoyar la nube con base plana en el borde inferior de la banda y darle el color de la sección que sigue.
- **Do** poner los campos de formulario en una tarjeta blanca de 24 px con `shadow-xl` cuando estén sobre verde.
- **Do** usar `focus-ring-inverse` sobre cualquier control de las bandas verdes y `focus-ring` en el resto.
- **Do** consumir `bg-*`, `fg-*`, `accent` y `status-*` en la app para que el tema de cada institución los reescriba; el texto de estado va en `status-*-fg`.
- **Do** mostrar la interfaz real en fragmentos pequeños en lugar de ilustraciones o imágenes de marca.
- **Do** mantener titulares en Geist con interletraje apretado (-0.02em a -0.035em).

### Don't:
- **Don't** usar `forest-*` directo dentro de las pantallas de un campus: ahí el color es el de la institución.
- **Don't** dibujar la nube con trazo, degradado, sombra ni transparencia por forma; una sola silueta sólida.
- **Don't** poner texto o campos sobre las nubes de fondo: son decorativas y van detrás (`-z-10`, `aria-hidden`).
- **Don't** usar el anillo de foco verde sobre las bandas verdes.
- **Don't** recortar una nube por el borde lateral de su contenedor; van enteras.

## Known drift (recorded, not canonized)

- La geometría de la nube está duplicada en tres archivos: `frontend/src/components/brand/aulas-logo.tsx`, `frontend/public/brand/logo-mark.svg` y `frontend/public/brand/logo-lockup.svg`. El comentario del componente exige mantenerlos a mano.
- `logo-lockup.svg` escribe la palabra con `<text>` y `font-family="Geist, ui-sans-serif, system-ui, sans-serif"`; fuera de la app, donde Geist no esté cargada, cae a la fuente del sistema y cambia el ancho y la forma del nombre. No está convertida a trazados.
- `focus-ring-inverse` fija `#ffffff` y `[data-brand='leaf']` repite los hex de `forest-600` en lugar de referenciar la escala; si el verde cambia hay que editar varios sitios (`:root`, `[data-brand='leaf']`, los dos SVG y el icono).
- En el hero, el botón de alta es el `primary` del tema (verde sobre una tarjeta blanca); el botón blanco sobre verde existe solo en la cabecera.
