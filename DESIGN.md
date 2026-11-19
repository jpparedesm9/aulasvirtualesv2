---
name: AulasVirtuales
description: Plataforma de campus virtuales; verde bosque y una nube que es solo el logotipo, con la interfaz real como prueba, sobre un sistema de tokens semánticos que cada institución reescribe con su propio color.
colors:
  forest-600: "#295d38"
  forest-700: "#1f4a2c"
  forest-900: "#14301f"
  forest-950: "#0e2417"
  forest-500: "#3a7d4f"
  forest-300: "#93c4a0"
  forest-200: "#c3dfcb"
  forest-100: "#e1efe5"
  forest-50: "#f1f7f2"
  cloud-white: "#ffffff"
  app-ground: "#faf9f5"
  sunken-ground: "#eff4ec"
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
    fontSize: "2.25rem"
    fontWeight: 700
    lineHeight: 1.04
    letterSpacing: "-0.035em"
  headline:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "1.875rem"
    fontWeight: 600
    lineHeight: 1.08
    letterSpacing: "-0.035em"
  title:
    fontFamily: "Geist, ui-sans-serif, system-ui, sans-serif"
    fontSize: "1.25rem"
    fontWeight: 600
    lineHeight: 1.375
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
  "11": "56px"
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
    padding: "20px"
  card:
    backgroundColor: "{colors.cloud-white}"
    textColor: "{colors.ink-default}"
    rounded: "{rounded.xl}"
    padding: "16px"
  panel-sunken:
    backgroundColor: "{colors.sunken-ground}"
    textColor: "{colors.ink-default}"
    rounded: "{rounded.2xl}"
    padding: "32px"
  feature-cell-soft:
    backgroundColor: "{colors.accent-soft}"
    rounded: "{rounded.2xl}"
    padding: "32px"
  band-forest:
    backgroundColor: "{colors.forest-600}"
    textColor: "{colors.cloud-white}"
  band-forest-deep:
    backgroundColor: "{colors.forest-900}"
    textColor: "{colors.cloud-white}"
  band-footer:
    backgroundColor: "{colors.forest-900}"
    textColor: "{colors.forest-200}"
---

# Design System: AulasVirtuales

## Overview

**Creative North Star: "El campus bajo una nube"**

El sistema tiene dos capas que no se mezclan. La capa de plataforma es la marca de AulasVirtuales: verde bosque, un logotipo con una nube blanca y papel cálido con un leve tinte verde. Se ve en la portada pública del apex (cabecera, hero, sección de IA, cierre y pie) y en el logotipo. Debajo hay un sistema de tokens semánticos (`bg-*`, `fg-*`, `accent`, `status-*`) que cada institución reescribe con su propio color mediante la hoja `/theme.css`. Por eso el verde es la marca de la plataforma y no el color de los campus: dentro de un campus manda el acento de esa institución.

La nube es solo el logotipo (`CloudMark` y `AulasLogo`, más `logo-mark.svg` y `logo-lockup.svg`). No hay nubes de fondo, horizontes ni deriva: la portada no lleva adornos. La prueba es el producto: fragmentos de la interfaz real en pequeño (campus de muestra, búsqueda por significado, clase en vivo, desglose de una venta, árbol de categorías, una escena distinta por tipo de institución). La página alterna bandas de verde bosque (cabecera, hero, IA, cierre, pie) con secciones de papel claro, y se ordena con tokens compartidos en `landing/tokens.ts`.

El carácter es sereno, concreto y legible: Geist en un solo registro, interletraje apretado en los titulares, cifras reales en filas alineadas.

**Key Characteristics:**
- Verde bosque `#295d38` como campo de color de plataforma; blanco como único color sobre él.
- La nube existe solo como logotipo; ninguna forma decorativa la repite.
- Producto como prueba: fragmentos de interfaz en lugar de ilustración, fotografía o iconos genéricos.
- Papel cálido (`bg-app`), blanco (`bg-surface`) y salvia (`bg-sunken`) alternan las secciones; la separación es tonal y de reglas de 1 px.
- Tokens semánticos reasignables por tenant; la marca de plataforma usa la escala `forest-*` directa solo en la portada y el logotipo.
- Estructura y escala en un solo archivo (`tokens.ts`): contenedor, ritmo, titulares, superficies.

## Colors

Paleta de verde bosque sobre neutros de papel cálido y salvia; el color de cada campus entra solo por el acento.

### Primary
- **Verde bosque de plataforma** (`forest-600`): campo de cabecera, hero y cierre; también el acento por defecto (`--accent`), el enlace (`--fg-link`), la regla superior de los diferenciadores y el punto de los pasos. Texto blanco sobre él.
- **Bosque profundo** (`forest-700`): hover del acento y del enlace; texto del botón blanco sobre el verde y de la selección sobre verde.
- **Bosque noche** (`forest-900`): pie, sección de IA y tarjeta oscura (`bg-inverse`), botón `strong`. `forest-950` es su hover.
- **Bosque medio** (`forest-500`): anillo y borde de foco por defecto.

### Secondary
- **Bosque claro** (`forest-200`, `forest-100`, `forest-300`): texto secundario sobre las bandas verdes (enlaces del pie, entradillas, nota de muestra de la IA). `forest-50` es el hover del botón blanco.

### Neutral
- **Nube** (`cloud-white`): logotipo, texto sobre verde, tarjetas y superficies (`bg-surface`).
- **Blanco cálido** (`app-ground`): fondo de la app y de la portada (`bg-app`). **Salvia** (`sunken-ground`): paneles, zonas hundidas y celdas (`bg-sunken`).
- **Tinta** (`ink-primary`, `ink-default`, `ink-muted`, `ink-subtle`): jerarquía de texto sobre papel.
- **Bordes** (`border-subtle`, `border-default`): reglas y contornos; `accent-soft` tiñe celdas de funciones, chips y el escenario del campus de muestra.
- **Estado** (`status-*`): rellenos y puntos; el texto de estado usa `status-*-fg` (mezcla con la tinta primaria) para llegar a 4,5:1. El estado de la dirección del hero lleva además icono y texto.
- **Colores de demostración** (`demo-iris`, `demo-sky`, `demo-coral`): solo para el selector de color del campus de muestra (`data-brand`), no son marca.

### Named Rules
**The Platform-Not-Tenant Rule.** El verde bosque es la marca de la plataforma. Dentro de un campus el color es el de la institución, vía `--accent`; nunca fijar `forest-*` en componentes de la app, solo en la portada y el logotipo.

**The White-On-Green Rule.** Sobre las bandas de verde bosque el único color es el blanco y sus tintes (`white/10`, `white/15`, `forest-100`, `forest-200`). Los botones sobre ellas son blancos con texto `forest-700` (hover `forest-50`); las tarjetas son blancas (`CARD_ON_GREEN`); la selección de texto se invierte a blanco (`SELECTION_ON_GREEN`). Nunca un segundo acento.

**The Papered Form Rule.** Un campo de formulario no se pinta sobre verde: va dentro de una tarjeta blanca (`CARD_ON_GREEN`) para conservar el contraste.

## Typography

**Display Font:** Geist (con `ui-sans-serif, system-ui, sans-serif`)
**Body Font:** Geist (misma familia)
**Label/Mono Font:** Geist Mono (con `ui-monospace, Menlo, monospace`) para direcciones, dominios y marcas de tiempo; Fraunces (serif) solo en numerales (`ds-numeral`).

**Character:** Una sola familia sans con el peso y el interletraje haciendo la jerarquía; los titulares se aprietan y el cuerpo respira.

### Hierarchy
- **Display / H1** (700, `text-4xl` → `sm:text-5xl`, 1.04, `tracking-tighter`): titular del hero, blanco sobre verde.
- **Headline / H2** (600, `text-3xl` → `sm:text-4xl` → `lg:text-[2.75rem]`, 1.08, balanceado): titular de cada sección.
- **Title / H3** (600, `text-xl` → `sm:text-2xl`, snug, `tracking-tight`): titular de bloque, de plan y de diferenciador; el tiempo de cada paso usa 600 a `text-2xl`; el precio de un plan, 600 a `text-4xl` con cifras tabulares.
- **Lead** (`text-lg`, relajado, `fg-muted`, `text-pretty`): entradilla de la sección o del hero (44 ch en el hero).
- **Body** (400, `text-base`, relajado, `text-pretty`): párrafos a 40 a 64 ch (`max-w-[40ch]`, `max-w-[64ch]`); texto de apoyo en `text-sm`.
- **Label** (500, 0.875rem): botones, enlaces de navegación, etiquetas de campo; chips a 11 px (`text-2xs`, 500) en `CHIP`.

### Named Rules
**The Tight Voice Rule.** Todo titular en Geist con `tracking-tighter` o `tracking-tight`; ninguno en una cara de sistema distinta ni en serif (Fraunces queda para numerales).

## Layout

Contenedor `max-w-7xl` con `px-6 / sm:px-9 / lg:px-10` (`WRAP`). Ritmo vertical: `SECTION` = `py-12 lg:py-13` (72 y 96 px) y `SECTION_TIGHT` = `py-11 lg:py-12` (56 y 72 px). La escala de espaciado no es la de Tailwind: las claves enteras son px (1=2, 4=8, 6=16, 8=24, 9=32, 11=56, 12=72, 13=96); `gap-2` son 4 px.

Mobile first. Orden de la página: Hero → Diferenciadores → Cómo funciona → IA → Funciones → Tipos de institución → Seguridad → Precios → Preguntas frecuentes → Directorio → Entrar a mi aula → Cierre → Pie. El hero es una rejilla de 12 columnas (6 + 6): titular y tarjeta de alta a la izquierda, campus de muestra a la derecha; bajo `lg` se apilan con el mensaje y el formulario primero. Funciones son cinco grupos en 7 + 5 y 5 + 7 con una celda de 12 al final; IA es 5 + 7; precios, cuatro tarjetas en `xl` (dos en `md`).

Controles de 32, 40 y 48 px (`control-sm|control|control-lg`). Los enlaces internos hacen scroll suave salvo con movimiento reducido; las secciones llevan `scroll-mt-16` por la cabecera fija de 64 px.

### Named Rules
**The Contained Mockup Rule.** Toda celda de rejilla que contenga una maqueta usa `grid-cols-[minmax(0,1fr)]` (y `min-w-0` en el hijo), para que la maqueta no ensanche la columna a 320 px.

**The Aligned Quota Rule.** Los cupos se muestran en filas agrupadas (IA, reuniones y vídeo, ventas y dominio), en el mismo orden en todos los planes, con etiqueta a la izquierda y valor tabular a la derecha; el bloque de precio reserva la altura del estado más largo para que filas y botones queden alineados entre planes.

## Elevation & Depth

Híbrido, con predominio tonal. La profundidad entre secciones viene del cambio de fondo (`bg-app`, `bg-surface`, `bg-sunken`, bandas verdes) y de reglas de 1 px; las sombras se reservan para lo que flota o se separa del campo.

### Shadow Vocabulary
- **Tarjeta sobre verde** (`shadow-xl`: `0 28px 64px rgba(15,15,12,.12), 0 8px 20px rgba(15,15,12,.05)` + `ring-1 ring-black/5`): tarjeta de alta del hero, ventana del campus de muestra y las dos piezas de la sección de IA.
- **Fragmento** (`shadow-md`: `0 6px 16px rgba(15,15,12,.06), 0 2px 4px rgba(15,15,12,.04)` + anillo interior `border-subtle`): fragmentos de interfaz sobre papel.
- **Tarjeta de plan** (`shadow-sm`: `0 2px 6px rgba(15,15,12,.05), 0 1px 2px rgba(15,15,12,.04)`): planes de pago.
- **Reposo** (`shadow-xs`: `0 1px 2px rgba(15,15,12,.04)`): `CARD`.
- **Foco** (`--shadow-focus`: `0 0 0 4px rgba(41,93,56,.22)`): halo del `focus-ring`; el tema lo reasigna.

### Named Rules
**The Inverse Focus Rule.** Sobre las bandas verdes el foco es un contorno blanco de 2 px con 2 px de separación (`focus-ring-inverse`); el anillo verde normal no se distingue ahí. Fuera de ellas, `focus-ring`.

## Shapes

Esquinas generosas y consistentes: paneles, celdas y tarjetas sobre verde 24 px (`rounded-2xl`); `CARD`, ventanas, fragmentos y planes 20 px (`rounded-xl`); botones de la portada y campos 14 px (`rounded-lg`); botón blanco de cabecera 10 px; chips en píldora; monogramas pequeños 6 px; selectores de color circulares. Las separaciones internas son reglas de 1 px, y los diferenciadores abren con una regla superior de 2 px en `forest-600`. La nube es la forma de firma y vive solo en el logotipo: tres círculos (r 10,5 / 14,5 / 13) y un rectángulo de base plana en un lienzo de 64×42. El icono de aplicación es un cuadrado de 10/40 de radio en `forest-600` con la nube blanca.

## Components

### Buttons
- **Shape:** 14 px en `lg` (48 px de alto), 10 px en `md` (40 px), 6 px en `sm`.
- **Primary (hero y planes gratuitos):** `bg-accent` con `fg-on-brand`, hover `accent-hover`, escala 0,98 al pulsar; con `loading` mientras abre el registro. Verde bosque por defecto; en un campus, el color de la institución.
- **On-green (cabecera y cierre):** fondo blanco, texto `forest-700`, hover `forest-50`, activo `forest-100`, foco inverso. El cierre es un solo botón que lleva al formulario del hero (no lo repite).
- **Strong:** `fill-strong` (`forest-900` por defecto) con texto blanco; CTA de respaldo de precios.
- **Plan de pago / contacto:** superficie blanca con anillo `border-default`, hover `fill-subtle`.
- **Secondary / Ghost / Danger:** variantes del sistema de la app.

### Cards / Containers
- **CARD / PANEL / CARD_ON_GREEN** (`tokens.ts`): blanca con anillo `border-subtle` y `shadow-xs` (20 px); salvia con anillo (24 px); blanca de 24 px con `shadow-xl` y `ring-black/5` sobre verde.
- **Form card (hero):** `CARD_ON_GREEN` con padding 16 px (20 px desde `sm`).
- **Feature cells:** `accent-soft` o `bg-sunken` con anillo; 24 px, padding 20 a 32 px; cada celda lleva un fragmento distinto.
- **Fragment:** pieza real de la app en pequeño: `bg-surface`, 20 px, `shadow-md`, cabecera con regla inferior; decorativa (`aria-hidden`). Toda sección con datos de ejemplo lo declara con una nota de muestra (`sampleNote`, `aiNote`).
- **Plan card:** blanca, 20 px, precio, facturación (el importe anual facturado y el ahorro salen de los datos), cupos agrupados, botón al pie con `mt-auto`; «ver todos los detalles» añade filas.
- **Panel de definiciones:** `PANEL` con lista de términos (usuario activo, consulta de IA, minuto de reunión) para no esconder condiciones.

### Inputs / Fields
- **Style:** `Input` de la app, 48 px de alto en la portada (`h-control-lg`), 14 px, borde `border-default`, base `text-base`; etiqueta visible y ayuda enlazadas con `aria-describedby`.
- **Focus:** `focus-ring` (contorno 2 px `border-focus`, separación 2 px, halo de 4 px).
- **Estado de la dirección:** región `role="status"` sobre `bg-sunken` con icono (globo, aviso, cargando, correcto, tomado), dirección en mono y texto en `status-*-fg`; el estado no depende solo del color. Al enviar con dirección no válida aparece un `role="alert"` y el foco vuelve al campo. Con red caída, botón de reintento.
- **Selector de color:** grupo de opciones (radiogroup) con flechas, Inicio y Fin; una sola parada de tabulador.

### Navigation
Barra fija de 64 px sobre `forest-600` con `border-white/10`; logotipo blanco, enlaces `forest-100` que pasan a blanco con fondo `white/10`, idioma, «Entrar» y el CTA blanco; en pantallas estrechas un botón de menú despliega una lista sobre el mismo verde. Foco inverso en todo.

### Preguntas frecuentes
Un solo acordeón de `<details>` nativos separados por reglas de 1 px; el resumen mide al menos 48 px, con chevron que gira al abrir; la altura se anima en 220 ms donde el navegador lo admite y se anula con movimiento reducido.

### Logotipo (signature)
- **CloudMark / AulasLogo:** nube en `currentColor` y la palabra «AulasVirtuales» en Geist 700, 17 a 20 px, `tracking-tighter`; blanco sobre verde (`on-dark`), `forest-600` y `forest-900` sobre claro (`on-light`). El nombre es texto real. Es la única aparición de la nube.

## Do's and Don'ts

### Do:
- **Do** usar `forest-600` (#295d38) como campo de color de plataforma y blanco como único color sobre él.
- **Do** mostrar el producto como prueba: fragmentos de la interfaz real con datos de muestra, rotulados como tales, en lugar de adornos.
- **Do** poner los campos de formulario en una tarjeta blanca de 24 px con `shadow-xl` cuando estén sobre verde, y botones blancos con texto `forest-700` sobre las bandas.
- **Do** usar `focus-ring-inverse` sobre cualquier control de las bandas verdes y `focus-ring` en el resto.
- **Do** componer con las constantes de `tokens.ts` (`WRAP`, `SECTION`, `H1`-`H3`, `LEAD`, `BODY`, `CARD`, `PANEL`) en lugar de repetir clases.
- **Do** usar `grid-cols-[minmax(0,1fr)]` en las celdas con maquetas y mostrar los cupos en filas agrupadas y alineadas.
- **Do** consumir `bg-*`, `fg-*`, `accent` y `status-*` en la app para que el tema de cada institución los reescriba; el texto de estado va en `status-*-fg`.
- **Do** mantener titulares en Geist con interletraje apretado (-0.02em a -0.035em).

### Don't:
- **Don't** usar `forest-*` directo dentro de las pantallas de un campus: ahí el color es el de la institución.
- **Don't** usar la nube fuera del logotipo (ni de fondo, ni de horizonte, ni animada), ni dibujarla con trazo, degradado o sombra.
- **Don't** usar el anillo de foco verde sobre las bandas verdes.
- **Don't** repetir el formulario del hero en otra sección: el cierre lleva a él con un botón.
- **Don't** presentar una maqueta como captura real ni sin nota de datos de muestra.

## Known drift (recorded, not canonized)

- La geometría de la nube está duplicada en tres archivos: `frontend/src/components/brand/aulas-logo.tsx`, `frontend/public/brand/logo-mark.svg` y `frontend/public/brand/logo-lockup.svg`; hay que mantenerlos a mano.
- `logo-lockup.svg` escribe la palabra con `<text>` y `font-family="Geist, ui-sans-serif, system-ui, sans-serif"`; donde Geist no esté cargada cae a la fuente del sistema y cambia el ancho y la forma del nombre. No está convertida a trazados.
- `focus-ring-inverse` fija `#ffffff` y `[data-brand='leaf']` repite el hex de `forest-600` (y `accent-soft`) en lugar de referenciar la escala; si el verde cambia hay que editar varios sitios.
- `CHIP` está definido dos veces con el mismo valor (`landing/tokens.ts` y `landing/ui-fragment.tsx`).
- Las etiquetas en mayúsculas pequeñas dentro de la maqueta de IA (`tracking-caps`) imitan la interfaz de la app; no son un estilo de rótulo de sección de la portada y no deben usarse como tal.
