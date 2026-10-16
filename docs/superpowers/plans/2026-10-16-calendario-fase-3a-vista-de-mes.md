# Calendario fase 3A (vista de mes y recorte de portada) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Añadir al calendario una vista de mes (conmutador «Agenda / Mes») y un paso de recorte 3:1 de la portada del evento, y recortar la ruta `/tenant/courses/[id]` para dejar margen de presupuesto.

**Architecture:** Solo frontend. Lógica pura en `month.ts` (cuadrícula, rangos, teclado) y `crop.ts` (geometría del recorte); componentes `MonthView` (cargado con `React.lazy`) y `CoverCropper` (dentro del diálogo, que ya es diferido); `CalendarTab` gana el conmutador y lee `?vista=mes`. La consulta de datos es la existente (`useCalendarRange`) con el rango de la cuadrícula.

**Tech Stack:** Next.js 16 / React 19 / next-intl / TanStack Query / Vitest + Testing Library / Tailwind (tokens del proyecto).

**Spec:** `docs/superpowers/specs/2026-10-16-calendario-fase-3-diseno.md`, sección «3A — Vista de mes y recorte de portada» (aprobada el 2026-10-16).

## Global Constraints

- Sin cambios en el backend ni migraciones.
- Semana que empieza en **lunes**; días calculados en la **zona del usuario** (`timezone` que ya recibe `CalendarTab`), nunca la del navegador.
- Hasta **3** entradas por día y «+N más».
- Rango pedido = del lunes anterior o igual al día 1 hasta el domingo posterior o igual al último día del mes, como `[from, to)` en instantes (`startOfDay` en la zona del usuario); ≤ 42 días.
- `?vista=mes` en la URL; por defecto, Agenda; convive con `?evento=` y `?tab=calendar`.
- Móvil (< 640 px, `sm:` de Tailwind): celdas con puntos (hasta 3) en vez de títulos.
- Recorte de portada con proporción fija **3:1**; salida de como mucho **1600 px** de ancho, WebP (JPEG si `toBlob` no da WebP); sin librerías nuevas.
- Presupuesto: `npm run build` termina en «✔ Presupuesto OK»; `/tenant/courses/[id]` ≤ **315 KB** y su excepción en `scripts/check-bundle.mjs` baja a 315.
- `MonthView` se importa con `React.lazy` (no `next/dynamic`), como `LazyEventDialog` en `calendar/lazy.tsx`.
- Textos en `frontend/messages/es.json` y `en.json` (bajo `calendar`), con paridad de claves.
- Commits en español terminados en `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Comandos (en `frontend`, con `export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`): `npx vitest run <ruta>`, `npx tsc --noEmit -p .`, `npm run lint`, `npm run build`.
- Nunca `git stash` a secas; no tocar otros worktrees.

## Review Focus

1. **Zona del usuario distinta del navegador:** un evento a las 00:30 de Tokio cae en el día de Tokio aunque el navegador esté en UTC. → prueba en Task 2 (agrupación) y Task 3 (celda).
2. **Mes que empieza en domingo y febrero de 4 semanas exactas** (febrero de 2027 empieza en lunes y tiene 28 días ⇒ 4 filas; noviembre de 2026 empieza en domingo ⇒ la primera fila empieza el lunes 26 de octubre). → prueba en Task 2.
3. **Cambio de horario de verano dentro del mes** (Madrid, marzo de 2027): el rango y los días no se desplazan una hora. → prueba en Task 2.
4. **Recargar con `?vista=mes&evento=ID`**: abre la vista de mes y el detalle del evento a la vez. → prueba en Task 4.
5. **Imagen más pequeña que la salida** (p. ej. 800×200): el recorte no la agranda por encima de su tamaño real. → prueba en Task 5.

---

### Task 1: Recortar la ruta `/tenant/courses/[id]` a ≤ 315 KB

**Files:**
- Modify: los que el análisis señale (candidatos del backlog: `ForumMarkdown` incluido a la vez en los chunks del muro y del calendario; el panel de métodos de matrícula con `MEMBERSHIP`; la preparación del vídeo)
- Modify: `frontend/scripts/check-bundle.mjs` (`ROUTE_LIMITS_KB['/tenant/courses/[id]']` de 325 a 315 y el comentario de historia)

**Interfaces:** sin interfaces nuevas; ningún comportamiento visible cambia.

- [ ] **Step 1: Medir.** `npm run build` y anotar la línea de `/tenant/courses/[id]` (hoy 323 KB: 256 inicial + 68 lazy). Localizar qué módulos pesan en los chunks de esa ruta: abrir `.next/react-loadable-manifest.json` / `page_client-reference-manifest.js` de la página (las mismas fuentes que lee `scripts/check-bundle.mjs`) y buscar los chunks que contienen `ForumMarkdown`, el panel de métodos y la preparación de vídeo (por ejemplo con `grep -l` sobre `.next/static/chunks`).
- [ ] **Step 2: Recortar** sin cambiar comportamiento, en este orden y midiendo tras cada uno: (a) que `ForumMarkdown` quede en un solo chunk compartido (importarlo desde un único módulo, o diferirlo con `React.lazy` donde solo se usa al abrir un diálogo); (b) diferir el panel de métodos de matrícula con `MEMBERSHIP` si solo lo ve un editor al abrirlo; (c) diferir la preparación del vídeo hasta que se elige un vídeo. Respetar la REGLA de `check-bundle.mjs`: lo que se monta al cargar la página no se puede sacar con `React.lazy` para esquivar el presupuesto.
- [ ] **Step 3: Verificar.** `npx vitest run "src/app/tenant/(app)/courses/[id]"`, `npx tsc --noEmit -p .`, `npm run lint`, `npm run build` con la ruta ≤ 315 KB; bajar la excepción a 315 y volver a correr `npm run build`.
- [ ] **Step 4: Commit**

```bash
git add frontend
git commit -m "perf(curso): recortar /tenant/courses/[id] por debajo de 315 KB y bajar su excepción

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

Si con (a)–(c) no se llega a 315, informar DONE_WITH_CONCERNS con la cifra alcanzada y la lista de lo que queda en la ruta por tamaño; no subir la excepción.

---

### Task 2: Lógica pura de la cuadrícula del mes

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/month.ts`
- Test: `frontend/src/app/tenant/(app)/courses/[id]/calendar/month.test.ts`

**Interfaces:**
- Consumes: `addDays`, `startOfDay`, `dayKey` de `./format`.
- Produces:

```ts
export interface DayCell { date: string /* yyyy-mm-dd */; inMonth: boolean; isToday: boolean }
/** 'yyyy-mm' del día dado. */
export function monthOf(day: string): string;
/** Mes desplazado n meses ('2026-11', -1 → '2026-10'). */
export function shiftMonth(month: string, n: number): string;
/** Semanas (lunes a domingo) que cubren el mes; 4, 5 o 6 filas según haga falta. */
export function monthGrid(month: string, today: string): DayCell[][];
/** [from, to) en instantes ISO: 00:00 del primer día de la cuadrícula y 00:00 del día siguiente al último, en la zona. */
export function gridRange(month: string, zone: string): { from: string; to: string };
/** Agrupa por día local (en la zona) y ordena por instante. */
export function byDay<T>(items: T[], at: (t: T) => string, zone: string): Map<string, T[]>;
/** Día al que se mueve el foco con una tecla de la cuadrícula; null si la tecla no mueve. */
export function moveFocus(day: string, key: string): string | null;
```

Reglas de `moveFocus`: ArrowLeft −1 día, ArrowRight +1, ArrowUp −7, ArrowDown +7, Home lunes de esa semana, End domingo de esa semana, PageUp mismo día del mes anterior (o el último día de ese mes si no existe), PageDown igual hacia delante.

- [ ] **Step 1: Write the failing test**

```ts
import { byDay, gridRange, monthGrid, monthOf, moveFocus, shiftMonth } from './month';

describe('month grid', () => {
  it('starts on the Monday before a month that starts on Sunday', () => {
    const g = monthGrid('2026-11', '2026-11-03');
    expect(g[0]![0]).toEqual({ date: '2026-10-26', inMonth: false, isToday: false });
    expect(g.flat().find((d) => d.date === '2026-11-01')).toMatchObject({ inMonth: true });
    expect(g.flat().find((d) => d.isToday)?.date).toBe('2026-11-03');
    expect(g.at(-1)!.at(-1)!.date).toBe('2026-12-06');
    expect(g).toHaveLength(6);
  });

  it('a February that starts on Monday with 28 days is exactly 4 weeks', () => {
    const g = monthGrid('2027-02', '2027-02-10');
    expect(g).toHaveLength(4);
    expect(g[0]![0]!.date).toBe('2027-02-01');
    expect(g[3]![6]!.date).toBe('2027-02-28');
    expect(g.flat().every((d) => d.inMonth)).toBe(true);
  });

  it('shifts months across years', () => {
    expect(shiftMonth('2026-12', 1)).toBe('2027-01');
    expect(shiftMonth('2027-01', -1)).toBe('2026-12');
    expect(monthOf('2026-11-30')).toBe('2026-11');
  });

  it('asks for the grid range in the user zone, also across a DST change', () => {
    expect(gridRange('2026-11', 'America/Guayaquil')).toEqual({ from: '2026-10-26T05:00:00.000Z', to: '2026-12-07T05:00:00.000Z' });
    // marzo de 2027 en Madrid: empieza el lunes 1 (UTC+1) y acaba el domingo 4 de abril (UTC+2)
    expect(gridRange('2027-03', 'Europe/Madrid')).toEqual({ from: '2027-02-28T23:00:00.000Z', to: '2027-04-04T22:00:00.000Z' });
  });

  it('groups by the local day of the zone, not the browser', () => {
    const items = [{ at: '2026-11-02T15:30:00Z' }, { at: '2026-11-02T14:00:00Z' }, { at: '2026-11-03T16:00:00Z' }];
    // 15:30Z = 00:30 del 3 en Tokio
    const g = byDay(items, (i) => i.at, 'Asia/Tokyo');
    expect([...g.keys()]).toEqual(['2026-11-02', '2026-11-03', '2026-11-04']);
    expect(g.get('2026-11-03')!.map((i) => i.at)).toEqual(['2026-11-02T15:30:00Z']);
  });

  it('moves the focus with the keyboard', () => {
    expect(moveFocus('2026-11-03', 'ArrowRight')).toBe('2026-11-04');
    expect(moveFocus('2026-11-03', 'ArrowUp')).toBe('2026-10-27');
    expect(moveFocus('2026-11-04', 'Home')).toBe('2026-11-02');
    expect(moveFocus('2026-11-04', 'End')).toBe('2026-11-08');
    expect(moveFocus('2027-03-31', 'PageUp')).toBe('2027-02-28');
    expect(moveFocus('2027-01-31', 'PageDown')).toBe('2027-02-28');
    expect(moveFocus('2026-11-03', 'a')).toBeNull();
  });
});
```

(Comprobar las fechas con un calendario antes de cambiar una expectativa: 2026-11-01 es domingo; 2027-02-01 es lunes; Madrid pasa a horario de verano el 2027-03-28. Si una expectativa del plan resulta errónea, corregirla con la justificación en el informe, no ajustar el código para que la cumpla.)

- [ ] **Step 2: Run** `npx vitest run "src/app/tenant/(app)/courses/[id]/calendar/month.test.ts"` → FAIL (módulo inexistente).
- [ ] **Step 3: Implement** `month.ts` con aritmética sobre `yyyy-mm-dd` en UTC (como `addDays`) y `startOfDay` para los instantes; día de la semana con `new Date(Date.UTC(y, m - 1, d)).getUTCDay()` (domingo = 0 ⇒ convertir a lunes = 0 … domingo = 6).
- [ ] **Step 4: Run** la prueba → PASS; `npx tsc --noEmit -p .`.
- [ ] **Step 5: Commit**

```bash
git add "frontend/src/app/tenant/(app)/courses/[id]/calendar/month.ts" "frontend/src/app/tenant/(app)/courses/[id]/calendar/month.test.ts"
git commit -m "feat(calendar): cuadrícula del mes, rango en la zona del usuario y teclado

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Componente `MonthView`

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/month-view.tsx`
- Test: `frontend/src/app/tenant/(app)/courses/[id]/calendar/month-view.test.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (claves `calendar.month.*`)

**Interfaces:**
- Consumes: Task 2; `EventCard`, `DeadlineCard` (agenda existente); tipos `EventView`, `Deadline`; `formatTime`, `dayHeading` de `./format`.
- Produces:

```ts
export interface MonthViewProps {
  month: string;                         // 'yyyy-mm'
  onMonthChange: (month: string) => void;
  today: string;                         // 'yyyy-mm-dd' en la zona del usuario
  timezone: string;
  events: EventView[];
  deadlines: Deadline[];
  loading: boolean;
  now: number;
  showCourseName: boolean;
  onOpenEvent: (id: string) => void;
}
export function MonthView(props: MonthViewProps): JSX.Element;
```

Comportamiento (de la spec):
- Cabecera: «‹» (mes anterior), título del mes en el idioma del usuario (`Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric', timeZone: 'UTC' })` sobre el día 1 del mes), «›» (siguiente), «Hoy» (vuelve al mes de `today` y selecciona `today`).
- Cuadrícula `role="grid"` con fila de cabecera `role="columnheader"` (lun … dom en el idioma del usuario) y celdas `role="gridcell"`; cada celda: número del día, hasta 3 entradas (eventos con `formatTime` + título como botones que llaman `onOpenEvent`; entregas como texto con la marca «Entrega»), «+N más» si hay más (botón que selecciona el día). Nombre accesible de la celda: `dayHeading` + «, N eventos» (`calendar.month.count` con plural ICU). Días fuera del mes atenuados; hoy marcado con `aria-current="date"`.
- Selección: clic o Intro sobre un día lo selecciona; debajo de la cuadrícula aparece la lista de ese día (encabezado `dayHeading` + las mismas `EventCard` / `DeadlineCard` de la agenda, o «Sin eventos este día»). Al cambiar de mes se quita la selección salvo con «Hoy».
- Teclado: foco itinerante (`tabIndex` 0 solo en el día enfocado, −1 en el resto) y `moveFocus`; si el foco sale del mes visible, `onMonthChange` al mes nuevo y el foco sigue en el día.
- Móvil: por debajo de `sm`, las entradas se pintan como puntos (hasta 3, `aria-hidden`) y el número; el nombre accesible sigue diciendo cuántos eventos.
- `loading`: esqueleto de la cuadrícula (sin cambiar de tamaño).

- [ ] **Step 1: Write the failing tests** (`renderWithProviders` de `@/test/render`, `fixtures.ts` de la carpeta). Una prueba por comportamiento, con aserciones reales (roles y nombres accesibles, `toHaveBeenCalledWith`), nunca comentarios en lugar de aserciones:
  - título del mes, cabeceras de los días y, con 5 eventos el 3 de noviembre, 3 visibles y «+2 más»;
  - clic en una entrada ⇒ `onOpenEvent` con su id;
  - seleccionar un día ⇒ su encabezado y sus tarjetas debajo de la cuadrícula;
  - `timezone="Asia/Tokyo"` con un evento `2026-11-02T15:30:00Z` ⇒ aparece en la celda del 3;
  - foco en el 30 de noviembre + ArrowRight ⇒ `onMonthChange('2026-12')`;
  - «Hoy» ⇒ vuelve al mes de `today` y lo selecciona;
  - hoy con `aria-current="date"` y cada celda con nombre «<día>, N eventos».
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** `month-view.tsx` y los textos (`calendar.month.prev` «Mes anterior», `next` «Mes siguiente», `today` «Hoy», `more` «+{n} más», `count` «{n, plural, =0 {sin eventos} one {# evento} other {# eventos}}», `emptyDay` «Sin eventos este día», `deadline` «Entrega»; y las mismas en inglés).
- [ ] **Step 4: Run** la prueba, `npx tsc --noEmit -p .`, `npm run lint` → PASS y limpios; sin avisos de `act` en la salida.
- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(calendar): vista de mes con cuadrícula accesible, +N más y lista del día

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Conmutador «Agenda / Mes» en `CalendarTab`

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/calendar-tab.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/lazy.tsx` (`LazyMonthView` con `React.lazy` + `Suspense` con esqueleto)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/use-calendar-view.ts` (estado de `?vista=` como `useOpenEvent`)
- Modify: `frontend/src/lib/community/constants.ts` (`VIEW_PARAM = 'vista'`, junto a `EVENT_PARAM`)
- Modify: `frontend/messages/es.json`, `en.json` (`calendar.view.agenda` «Agenda», `calendar.view.month` «Mes», `calendar.view.label` «Vista»)
- Test: `calendar-tab.test.tsx` (ampliar), `use-calendar-view.test.ts`

**Interfaces:**
- Consumes: Tasks 2–3; `useCalendarRange(from, to, courseId)`; `useOpenEvent()`.
- Produces: `useCalendarView(): { view: 'agenda' | 'month'; setView(v: 'agenda' | 'month'): void }` — `setView('month')` hace `replaceState` con `?vista=mes` (no apila historial); `setView('agenda')` quita el parámetro; lee el valor inicial de `useSearchParams`.

Comportamiento:
- Junto a los chips de filtro, un grupo de dos botones de alternancia «Agenda / Mes» (`role="group"` con `aria-label`, `aria-pressed`), con el mismo aspecto que los chips.
- En Mes: estado `month` inicial = mes de `today`; `gridRange(month, timezone)` alimenta `useCalendarRange`; se pasan a `LazyMonthView` los eventos y las entregas (con el filtro «Próximos / Entregas» aplicado igual que en la agenda); `onOpenEvent` = `detail.open`. «Ver anteriores» de la agenda no se muestra en Mes.
- En Agenda: exactamente lo de hoy.
- El diálogo de detalle (`?evento=`) funciona en ambas vistas.

- [ ] **Step 1: Write the failing tests**:
  - el conmutador cambia a Mes, escribe `?vista=mes` y pide el rango de la cuadrícula (aserción sobre la URL del `fetch` con el `from`/`to` de `gridRange`);
  - recargar con `?vista=mes&evento=ID` abre la vista de mes y el diálogo del evento;
  - volver a Agenda quita `vista` de la URL y muestra la lista de siempre;
  - el filtro «Entregas» también filtra la vista de mes.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `npx vitest run "src/app/tenant/(app)/courses/[id]/calendar" "src/app/tenant/(app)/calendar"`, `npx tsc --noEmit -p .`, `npm run lint`, `npm run build` (presupuesto OK; la ruta del curso no sube por `MonthView`, que va en `React.lazy`).
- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(calendar): conmutador Agenda / Mes con ?vista=mes en el curso y en /calendar

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 5: Recorte 3:1 de la portada

**Files:**
- Create: `frontend/src/lib/calendar/crop.ts` (+ `crop.test.ts`)
- Create: `frontend/src/app/tenant/(app)/courses/[id]/calendar/cover-cropper.tsx` (+ `cover-cropper.test.tsx`)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/cover-picker.tsx` (paso de recorte entre elegir y la vista previa)
- Modify: `frontend/messages/es.json`, `en.json` (`calendar.form.crop*`)

**Interfaces:**
- Produces (`crop.ts`):

```ts
export const COVER_ASPECT = 3;          // ancho / alto
export const COVER_MAX_WIDTH = 1600;
export interface Rect { x: number; y: number; width: number; height: number }
/** El mayor rectángulo 3:1 centrado dentro de la imagen (zoom 1). */
export function initialCrop(imgW: number, imgH: number): Rect;
/** Rectángulo con zoom (1–4, más zoom = rectángulo más pequeño) centrado en (cx, cy) y encajado dentro de la imagen. */
export function cropAt(imgW: number, imgH: number, zoom: number, cx: number, cy: number): Rect;
/** Tamaño de salida: ancho = min(rect.width, 1600), alto = ancho / 3, redondeados; nunca mayor que el rectángulo. */
export function outputSize(rect: Rect): { width: number; height: number };
```

- Produces (`cover-cropper.tsx`): `CoverCropper({ file, onDone, onCancel }: { file: File; onDone: (cropped: File, preview: string) => void; onCancel: () => void })` — muestra la imagen con un marco 3:1; arrastrar mueve el centro (puntero, y flechas del teclado con 10 px por pulsación); un `input type="range"` de zoom 1–4 con etiqueta; «Aplicar» dibuja el rectángulo en un `canvas` de `outputSize`, `toBlob('image/webp', 0.9)` (si devuelve `null` o un tipo distinto, `toBlob('image/jpeg', 0.9)`), crea un `File` con el nombre original y la extensión nueva y llama a `onDone` con el archivo y su `data:` (`FileReader.readAsDataURL`: la CSP no admite `blob:` en `img-src`); «Cancelar» llama a `onCancel`.
- `CoverPicker`: al elegir un archivo válido, en vez de leerlo y llamar a `onChange` directamente, muestra `CoverCropper`; `onDone` ⇒ `onChange({ file: cropped, preview })`; `onCancel` ⇒ vuelve a «sin cambios» (no altera `value`).

- [ ] **Step 1: Write the failing tests**

```ts
// crop.test.ts
import { COVER_MAX_WIDTH, cropAt, initialCrop, outputSize } from './crop';
describe('cover crop', () => {
  it('takes the largest centred 3:1 rectangle', () => {
    expect(initialCrop(3000, 2000)).toEqual({ x: 0, y: 500, width: 3000, height: 1000 });
    expect(initialCrop(1200, 200)).toEqual({ x: 300, y: 0, width: 600, height: 200 });
  });
  it('zooms around a point and stays inside the image', () => {
    expect(cropAt(3000, 2000, 2, 1500, 1000)).toEqual({ x: 750, y: 750, width: 1500, height: 500 });
    expect(cropAt(3000, 2000, 2, 0, 0)).toEqual({ x: 0, y: 0, width: 1500, height: 500 });
    expect(cropAt(3000, 2000, 2, 3000, 2000)).toEqual({ x: 1500, y: 1500, width: 1500, height: 500 });
  });
  it('never upscales and caps the output width', () => {
    expect(outputSize({ x: 0, y: 0, width: 3000, height: 1000 })).toEqual({ width: COVER_MAX_WIDTH, height: 533 });
    expect(outputSize({ x: 0, y: 0, width: 600, height: 200 })).toEqual({ width: 600, height: 200 });
  });
});
```

`cover-cropper.test.tsx` (jsdom no dibuja: espiar `HTMLCanvasElement.prototype.getContext` con un `drawImage` simulado y `toBlob` que devuelva un `Blob` WebP; simular la carga de la imagen fijando `naturalWidth`/`naturalHeight` y disparando `load`): «Aplicar» llama a `onDone` con un `File` `image/webp` y nombre `.webp`; con `toBlob` que devuelve `null` para WebP cae a JPEG; el zoom tiene etiqueta y responde al teclado; «Cancelar» llama a `onCancel`. En `cover-picker`: elegir un archivo muestra el recortador, aplicar pone la vista previa, cancelar deja `value` como estaba.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `npx vitest run src/lib/calendar "src/app/tenant/(app)/courses/[id]/calendar"`, `npx tsc --noEmit -p .`, `npm run lint`, `npm run build` (presupuesto OK: el recortador vive en el diálogo diferido).
- [ ] **Step 5: Commit**

```bash
git add frontend
git commit -m "feat(calendar): recorte 3:1 de la portada en el navegador antes de subirla

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 6: Documentación y memoria

**Files:**
- Create: `memory/decisions/0075-calendario-fase-3a-vista-de-mes-y-recorte.md`
- Modify: `memory/decisions/README.md`, `memory/00-index.md`, `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`; `docs/deploy.md` (§28 corto: solo Workers, sin backend ni migración; humo en `testing`: vista de mes con `?vista=mes`, navegación, recorte de una portada)

- [ ] **Step 1:** ADR-0075 (frontmatter `tipo: adr`, `estado: aceptada`, `fecha: 2026-10-16`, `tags: [decision, calendario, frontend, bundle]`) con las decisiones de 3A (incluida la corrección de la spec de 16:9 a 3:1 por la proporción con que se muestra la portada), el recorte de la ruta (cifras antes y después) y las desviaciones que haya; wikilinks a [[0072-calendario-de-eventos-fase-1]], [[0074-calendario-fase-2-eventos-que-se-repiten]], [[backlog]], [[estado-actual]], [[aprendizajes]].
- [ ] **Step 2:** memoria: entradas en el índice de ADR y en `00-index`; viñeta nueva al principio de `estado-actual` (`actualizado`) con lo implementado y la verificación; backlog: marcar la vista de mes y el recorte de la fase 3 y el recorte de la ruta, y añadir los diferidos de las revisiones; un aprendizaje si lo hubo.
- [ ] **Step 3: Commit**

```bash
git add docs/deploy.md memory
git commit -m "docs(calendar): fase 3A (vista de mes y recorte), ADR-0075 y despliegue §28

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
