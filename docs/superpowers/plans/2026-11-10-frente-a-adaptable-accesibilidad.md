# Frente A: diseño adaptable, accesibilidad y respaldo remoto — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Dejar demostrables tres afirmaciones: la plataforma se usa en móvil con un modo de bajo consumo de datos, cumple WCAG 2.1 AA con evidencia publicada, y la copia de la base sale del servidor.

**Architecture:** Casi todo es frontend (Next.js, `frontend/src`). El modo de bajo consumo es una cookie de dispositivo resuelta en el servidor y repartida por un contexto de React; los componentes de medios la consultan. El contraste se valida en el backend (`theming`) sobre los tokens resueltos y se refleja en el editor con la misma función en el navegador. La declaración de accesibilidad es una página pública por institución cuyo contacto sale de un ajuste de plataforma.

**Tech Stack:** Next.js 16 (App Router, BFF), React 19, Tailwind v4, next-intl, Radix, Vitest + vitest-axe, Playwright + @axe-core/playwright · Spring Boot 4, Java 21, Spring Modulith, PostgreSQL 17, Flyway, JUnit + Testcontainers.

**Spec:** `docs/superpowers/specs/2026-11-10-frente-a-adaptable-accesibilidad-diseno.md`

## Global Constraints

- Código, comentarios, nombres de prueba y commits en español, como el resto del repositorio. Commits convencionales (`feat(tema): …`, `fix(a11y): …`).
- Cada texto nuevo de interfaz va en `frontend/messages/es.json` **y** `frontend/messages/en.json`.
- El modo de bajo consumo no toca el backend ni añade migración. Cookie `av_ds`, valores `on` y `off`; sin cookie es automático.
- Umbrales de contraste: 4,5:1 para texto, 3:1 para iconos, foco y componentes. Fórmula de luminancia relativa de WCAG 2.1.
- El contraste bloquea solo un par que pasa a incumplir o que empeora respecto de lo guardado.
- Tablas apiladas solo en vistas de la institución (`frontend/src/app/tenant`). Nada de `frontend/src/app/platform` cambia.
- Sin CI y sin WebKit. Playwright sigue en Chromium.
- Presupuesto de bundle: `pnpm build` corre `scripts/check-bundle.mjs` (300 KB por ruta, con las excepciones que ya lista). Ninguna tarea puede subir una excepción.
- Migraciones: la siguiente es `V44`. Primera línea `-- compat: additive`. `MigrationHeaderTest` tiene que pasar.
- Backend: `cd backend && ./mvnw -B test -Dtest=<Clase>`. Las pruebas `*FlowTest` necesitan Docker (Testcontainers) o un Postgres local con `-Dtest.external-db`.
- Frontend: `cd frontend && pnpm test <ruta>`, `pnpm typecheck`, `pnpm lint`. Las e2e (`pnpm e2e`) necesitan el backend del perfil dev en `:8080`.
- Fuera de alcance: PWA, transcodificación del vídeo S3, subtítulos, consola del superadministrador en móvil, texto alternativo de imágenes del foro, auditoría de la sala de reuniones.

## Review Focus

1. **Cambio de tema base con cambios antiguos.** Una institución con colores propios que no cumplen cambia a otro tema del catálogo en el mismo guardado: los pares se comparan contra lo que tenía, no contra el catálogo. Pasar a un tema limpio se acepta; conservar cambios que sobre la base nueva incumplen por primera vez se rechaza. Prueba en la Tarea 2.
2. **Color guardado que no es `#RRGGBB`.** Un cambio antiguo o un tema editado a mano en la base puede traer un valor ausente o con otro formato: el validador salta ese par y no responde 500. Prueba en la Tarea 2.
3. **Encender el modo con un vídeo ya cargado.** Activar o desactivar el ahorro de datos no desmonta un reproductor que el usuario ya pidió ni corta la reproducción. Prueba en la Tarea 7.
4. **Tabla apilada vacía o con filas clicables.** `TableEmpty` y las filas `interactive` (foco con Tab, Enter abre) se comportan igual en modo apilado. Prueba en la Tarea 10.
5. **Contacto de accesibilidad borrado.** Si el superadministrador vacía el correo, la página responde 404 y el enlace del login desaparece en la siguiente carga, sin servir el valor anterior. Prueba en la Tarea 14.

---

### Task 1: Contraste en el navegador (funciones puras y pares)

**Files:**
- Create: `frontend/src/lib/theme/contrast.ts`
- Create: `frontend/src/lib/theme/fixtures/contrast-cases.json`
- Test: `frontend/src/lib/theme/contrast.test.ts`

**Interfaces:**
- Consumes: `ThemeTokens` de `frontend/src/lib/theme/schema.ts`.
- Produces:
  - `contrastRatio(a: string, b: string): number` (colores `#RRGGBB`; redondeo a 2 decimales).
  - `mixSrgb(a: string, b: string, weightA: number): string` (mezcla lineal por canal en sRGB, como `color-mix(in srgb, a weightA%, b)`).
  - `interface ContrastViolation { path: string; against: string; ratio: number; min: number }` (`path` y `against` son rutas de token, p. ej. `color.fg.muted` y `color.bg.sunken`).
  - `checkContrast(tokens: ThemeTokens): ContrastViolation[]` (como mucho una por par; orden estable por `path` y luego `against`).
  - `violationKey(v: ContrastViolation): string` → `` `${v.path}|${v.against}` ``.

Pares que evalúa `checkContrast` (tabla de la spec §5.1):

| `path` | `against` | `min` |
|---|---|---|
| `color.fg.primary`, `color.fg.default`, `color.fg.muted` | `color.bg.app`, `color.bg.surface`, `color.bg.sunken`, `color.bg.elevated`, `color.bg.sidebar` | 4.5 |
| `color.fg.link`, `color.fg.linkHover` | `color.bg.app`, `color.bg.surface` | 4.5 |
| `color.fg.onBrand` | `color.accent.default`, `color.accent.hover` | 4.5 |
| `color.fg.onStrong` | `color.fill.strong`, `color.fill.strongHover` | 4.5 |
| `color.status.{success,info,warning,danger,xp}` medido como `mixSrgb(status, fg.primary, 55)` | `color.bg.surface` y `color.status.{nombre}Soft` | 4.5 |
| `color.fg.subtle` | `color.bg.app`, `color.bg.surface` | 3 |
| `color.border.focus`, `color.accent.default` | `color.bg.app`, `color.bg.surface` | 3 |

Un par cuyo color falta o no es `#RRGGBB` se salta.

- [ ] **Step 1: Escribir `contrast-cases.json`**

```json
[
  { "a": "#000000", "b": "#ffffff", "ratio": 21 },
  { "a": "#ffffff", "b": "#ffffff", "ratio": 1 },
  { "a": "#767676", "b": "#ffffff", "ratio": 4.54 },
  { "a": "#777777", "b": "#ffffff", "ratio": 4.48 },
  { "a": "#8c8c84", "b": "#ffffff", "ratio": 3.38 },
  { "a": "#12b76a", "b": "#ecfdf3", "ratio": 2.48 }
]
```

Los dos últimos valores salen de ADR-0020. Si el cálculo da otra cifra en el segundo decimal, se corrige el archivo con el valor calculado, no la fórmula.

- [ ] **Step 2: Escribir la prueba que falla**

```ts
import cases from './fixtures/contrast-cases.json';
import catalog from './fixtures/catalog.json';
import { checkContrast, contrastRatio, mixSrgb, violationKey } from './contrast';
import type { ThemeTokens } from './schema';

const aulas = (catalog as { code: string; tokens: ThemeTokens }[]).find((t) => t.code === 'aulas')!.tokens;
const con = (path: string, value: string): ThemeTokens => {
  const [, group, key] = path.split('.') as [string, keyof ThemeTokens['color'], string];
  return { ...aulas, color: { ...aulas.color, [group]: { ...aulas.color[group], [key]: value } } };
};

it.each(cases)('contrastRatio($a, $b) = $ratio', ({ a, b, ratio }) => {
  expect(contrastRatio(a, b)).toBeCloseTo(ratio, 2);
  expect(contrastRatio(b, a)).toBeCloseTo(ratio, 2);
});
it('mixSrgb mezcla por canal', () => {
  expect(mixSrgb('#000000', '#ffffff', 55)).toBe('#737373');
  expect(mixSrgb('#ff0000', '#0000ff', 100)).toBe('#ff0000');
});
it('señala el texto atenuado ilegible con su fondo', () => {
  const v = checkContrast(con('color.fg.muted', '#bbbbbb'));
  expect(v.map(violationKey)).toContain('color.fg.muted|color.bg.surface');
  expect(v.find((x) => x.path === 'color.fg.muted')!.min).toBe(4.5);
});
it('fg.subtle solo exige 3:1', () => {
  expect(checkContrast(con('color.fg.subtle', '#8c8c84')).filter((x) => x.path === 'color.fg.subtle' && x.against === 'color.bg.surface')).toEqual([]);
});
it('mide el texto de estado como mezcla al 55 % con fg.primary', () => {
  const v = checkContrast(con('color.status.warning', '#ffff00'));
  expect(v.some((x) => x.path === 'color.status.warning')).toBe(true);
});
it('salta un color que no es #RRGGBB', () => {
  expect(() => checkContrast(con('color.fg.muted', 'rojo'))).not.toThrow();
  expect(checkContrast(con('color.fg.muted', 'rojo')).some((x) => x.path === 'color.fg.muted')).toBe(false);
});
```

- [ ] **Step 3: Verificar que falla**

Run: `cd frontend && pnpm test src/lib/theme/contrast.test.ts`
Expected: FAIL, no existe `./contrast`.

- [ ] **Step 4: Implementar `contrast.ts`** con las firmas de arriba. La tabla de pares es una constante exportada `CONTRAST_PAIRS` para que la Tarea 4 la reutilice.

- [ ] **Step 5: Verificar que pasa**

Run: `cd frontend && pnpm test src/lib/theme/contrast.test.ts && pnpm typecheck`
Expected: PASS.

- [ ] **Step 6: Commit** `feat(tema): cálculo de contraste WCAG de los tokens`

---

### Task 2: Contraste en el backend (validador y guardado)

**Files:**
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeContrastValidator.java`
- Create: `backend/src/test/resources/theming/contrast-cases.json` (copia exacta del de la Tarea 1)
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/theming/internal/ThemeService.java` (`doUpdate`, líneas 89-101)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeContrastValidatorTest.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeFlowTest.java`
- Test: `frontend/src/lib/theme/contrast.test.ts` (igualdad de los dos JSON)

**Interfaces:**
- Consumes: `JsonMerge.deepMerge(Map, Map)`, `DomainException.withProperty(String, Object)`, `ErrorCode.THEME_INVALID`.
- Produces:
  - `record ThemeContrastValidator.Violation(String path, String against, double ratio, double min)`.
  - `static double ThemeContrastValidator.ratio(String a, String b)` (visible para la prueba; redondeo a 2 decimales).
  - `List<Violation> ThemeContrastValidator.check(Map<String, Object> tokens)`: mismos pares y mismo orden que `checkContrast` de la Tarea 1.
  - `List<Violation> ThemeContrastValidator.introduced(Map<String, Object> before, Map<String, Object> after)`: las de `after` que no estaban en `before` (misma `path` y `against`) o cuya proporción bajó más de 0,005.
  - Respuesta de error: `422`, `code: "THEME_INVALID"`, y la propiedad `errors: [{ "field": "color.fg.muted", "message": "contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)" }]`, una entrada por `path` con su peor par. El mensaje no lleva «:» (el frontend ya vuelca `errors` en errores por campo, `frontend/src/lib/api/problem.ts:19`).

En `doUpdate`: `before` es el tema base guardado fusionado con los cambios guardados (si la institución aún no tiene fila, el tema pedido sin cambios); `after` es el tema pedido fusionado con los cambios pedidos. Si `introduced(before, after)` no está vacío, lanza. La comprobación va después de `validator.validate(u.overrides())`.

- [ ] **Step 1: Pruebas unitarias que fallan** en `ThemeContrastValidatorTest`:

```java
@ParameterizedTest @MethodSource("cases")           // lee theming/contrast-cases.json
void ratioMatchesSharedCases(String a, String b, double ratio) { assertThat(ThemeContrastValidator.ratio(a, b)).isCloseTo(ratio, within(0.005)); }

@Test void flagsMutedTextOnSurface()                 // aulas con color.fg.muted = #bbbbbb
{ assertThat(v.check(tokens)).anyMatch(x -> x.path().equals("color.fg.muted") && x.against().equals("color.bg.surface") && x.min() == 4.5); }

@Test void skipsColorThatIsNotHex()                  // color.fg.muted = "rojo", y otro caso con la clave ausente
{ assertThatCode(() -> v.check(tokens)).doesNotThrowAnyException(); assertThat(v.check(tokens)).noneMatch(x -> x.path().equals("color.fg.muted")); }

@Test void introducedIgnoresWhatAlreadyFailedTheSame()
{ assertThat(v.introduced(failing, failing)).isEmpty(); }

@Test void introducedCatchesAWorsenedPair()          // before fg.muted #999999, after #bbbbbb
{ assertThat(v.introduced(before, after)).extracting(Violation::path).contains("color.fg.muted"); }

@Test void introducedAcceptsAnImprovementThatStillFails()   // before #bbbbbb, after #999999
{ assertThat(v.introduced(before, after)).isEmpty(); }
```

Los tokens de `aulas` se leen de `V7__theme_tokens_v2.sql` a través del repositorio en las pruebas de flujo; en la unitaria se construye un mapa mínimo con los grupos `bg`, `fg`, `border`, `fill`, `accent` y `status`.

- [ ] **Step 2: Verificar que fallan**

Run: `cd backend && ./mvnw -B test -Dtest=ThemeContrastValidatorTest`
Expected: FAIL de compilación, no existe la clase.

- [ ] **Step 3: Implementar `ThemeContrastValidator`** (componente de Spring sin dependencias; `ratio(String, String)` estático y visible para la prueba).

- [ ] **Step 4: Pruebas de flujo que fallan** en `ThemeFlowTest` (mismo estilo que las existentes: `PUT` del tema de la institución):

```java
@Test void rejectsOverrideThatMakesTextUnreadable()
// PUT themeCode=aulas, overrides {color:{fg:{muted:"#bbbbbb"}}} → 422, $.code == "THEME_INVALID", $.errors[0].field == "color.fg.muted"

@Test void logoChangeIsAllowedWhenSavedThemeAlreadyFails()
// fila tenant_theme con overrides {color:{fg:{muted:"#bbbbbb"}}} insertada por SQL (sin pasar por el servicio)
// PUT con los mismos overrides y un logoAssetId nuevo → 200

@Test void worseningAFailingPairIsRejected()
// misma fila; PUT con fg.muted "#dddddd" → 422

@Test void switchingToACleanCatalogThemeIsAllowed()
// misma fila; PUT themeCode=campus, overrides {} → 200

@Test void keepingOverridesThatFailOnlyOnTheNewBaseIsRejected()
// guardado: aulas + fg.onBrand que cumple sobre el acento de aulas; PUT themeCode=<tema cuyo acento lo hace incumplir>, mismos overrides → 422

@Test void legacyNonHexOverrideDoesNotBreakSaving()
// fila con overrides {color:{fg:{muted:"rojo"}}} por SQL; PUT que solo cambia el logo → la respuesta NO es 500
```

- [ ] **Step 5: Integrar en `ThemeService.doUpdate`** y pasar las pruebas

Run: `cd backend && ./mvnw -B test -Dtest='ThemeContrastValidatorTest,ThemeFlowTest,ThemeOverridesValidatorTest,ModularityTest'`
Expected: PASS.

- [ ] **Step 6: Igualdad de los casos compartidos.** Añadir a `frontend/src/lib/theme/contrast.test.ts`:

```ts
import { readFileSync } from 'node:fs';
it('los casos de contraste del backend son los mismos', () => {
  const back = readFileSync(new URL('../../../../backend/src/test/resources/theming/contrast-cases.json', import.meta.url), 'utf8');
  expect(JSON.parse(back)).toEqual(cases);
});
```

Run: `cd frontend && pnpm test src/lib/theme/contrast.test.ts`
Expected: PASS.

- [ ] **Step 7: Commit** `feat(tema): el guardado rechaza los pares de contraste que empeoran`

---

### Task 3: El catálogo de temas cumple

**Files:**
- Create: `backend/src/main/resources/db/migration/V44__theme_catalog_contrast.sql` (solo si alguna prueba falla)
- Modify: `frontend/src/lib/theme/fixtures/catalog.json` (mismos valores que la migración)
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/theming/internal/ThemeFlowTest.java`
- Test: `frontend/src/lib/theme/contrast.test.ts`

**Interfaces:**
- Consumes: `ThemeContrastValidator.check` (Tarea 2), `checkContrast` (Tarea 1).
- Produces: los cinco temas (`aulas`, `aurora`, `campus`, `slate`, `sunset`) sin violaciones. La Tarea 4 y la 12 lo dan por hecho.

- [ ] **Step 1: Pruebas que pueden fallar**

```java
@Test void everyCatalogThemePassesContrast()
// para cada Theme de themes.findAll(): assertThat(contrast.check(theme.getTokens())).as(theme.getCode()).isEmpty();
```
```ts
it.each((catalog as { code: string; tokens: ThemeTokens }[]).map((t) => [t.code, t.tokens] as const))('el tema %s del catálogo no tiene violaciones', (_code, tokens) => {
  expect(checkContrast(tokens)).toEqual([]);
});
```

- [ ] **Step 2: Ejecutar y anotar las violaciones reales**

Run: `cd frontend && pnpm test src/lib/theme/contrast.test.ts`
Expected: si falla, la salida lista tema, `path`, `against` y proporción. El revisor de la spec calculó cuatro en `aurora` (`fg.muted` sobre `sunken` y `sidebar`, `fg.subtle`); se toma lo que diga la prueba.

- [ ] **Step 3: Corregir solo los tokens que fallan.** Regla: se cambia el token de primer plano (`path`), no el fondo; se conserva el tono y se mueve la luminosidad lo justo para llegar al mínimo más 0,1. `V44__theme_catalog_contrast.sql` empieza con `-- compat: additive` y hace `UPDATE theme SET version = version + 1, tokens = jsonb_set(...)` por cada token. Los mismos valores van a `catalog.json`.

- [ ] **Step 4: Verificar**

Run: `cd backend && ./mvnw -B test -Dtest='ThemeFlowTest,MigrationHeaderTest'` y `cd frontend && pnpm test src/lib/theme`
Expected: PASS (el snapshot de `css.test.ts` se actualiza si cambia un valor: `pnpm test src/lib/theme -u` y revisar el diff).

- [ ] **Step 5: Commit** `fix(tema): los temas del catálogo alcanzan el contraste mínimo`

Si ninguna prueba falla en el paso 2, la tarea termina sin migración y el commit solo añade las dos pruebas.

---

### Task 4: El editor de temas muestra el contraste

**Files:**
- Modify: `frontend/src/app/tenant/(app)/admin/theme/token-fields.tsx`
- Modify: `frontend/src/app/tenant/(app)/admin/theme/theme-editor.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `design`)
- Test: `frontend/src/app/tenant/(app)/admin/theme/token-fields.test.tsx`, `theme-editor.test.tsx`

**Interfaces:**
- Consumes: `checkContrast`, `violationKey`, `ContrastViolation` (Tarea 1); errores por ruta que ya llegan en `ApiError.fieldErrors`.
- Produces: `TokenFields` gana dos props: `contrast: ContrastViolation[]` (las del estado actual) y `savedKeys: ReadonlySet<string>` (claves `violationKey` de lo guardado).

Comportamiento: bajo cada campo de color con violación se muestra la proporción y el mínimo («Contraste 3,2 a 1 con Superficie; mínimo 4,5 a 1»). Si la clave está en `savedKeys` y no ha empeorado, es un aviso (`text-status-warning-fg`); si es nueva, un error (`text-status-danger-fg`, `aria-invalid` en el campo). El grupo con algún error se abre solo. El botón Guardar no se deshabilita: manda el backend.

- [ ] **Step 1: Pruebas que fallan**

```tsx
it('muestra la proporción bajo el campo que incumple', () => {
  render(<TokenFields base={aulas} current={con('color.fg.muted', '#bbbbbb')} onChange={noop} errors={{}} contrast={checkContrast(con('color.fg.muted', '#bbbbbb'))} savedKeys={new Set()} />);
  const field = screen.getByLabelText(/Texto · muted/);
  expect(field).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText(/mínimo 4,5 a 1/)).toBeInTheDocument();
});
it('lo que ya incumplía al cargar es un aviso, no un error', () => {
  const v = checkContrast(con('color.fg.muted', '#bbbbbb'));
  render(<TokenFields … contrast={v} savedKeys={new Set(v.map(violationKey))} />);
  expect(screen.getByLabelText(/Texto · muted/)).not.toHaveAttribute('aria-invalid');
});
it('sin violaciones no hay texto de contraste y axe pasa', async () => { … await expectNoA11yViolations(container); });
```

En `theme-editor.test.tsx`: un 422 con `errors: [{ field: 'color.fg.muted', message: 'contraste 2,1 a 1 sobre bg.surface (mínimo 4,5 a 1)' }, { field: 'color.fg.link', message: '…' }]` pinta **los dos** mensajes y abre la pestaña de tokens.

- [ ] **Step 2: Verificar que fallan**

Run: `cd frontend && pnpm test "src/app/tenant/(app)/admin/theme"`
Expected: FAIL (props desconocidas, textos ausentes).

- [ ] **Step 3: Implementar.** `theme-editor.tsx` calcula `contrast` con `useMemo` sobre `tokens` y `savedKeys` una vez con los tokens iniciales.

- [ ] **Step 4: Verificar**

Run: `cd frontend && pnpm test "src/app/tenant/(app)/admin/theme" && pnpm typecheck && pnpm lint`
Expected: PASS.

- [ ] **Step 5: Commit** `feat(tema): el editor muestra el contraste de cada color`

---

### Task 5: Anillo de foco visible

**Files:**
- Modify: `frontend/src/styles/tailwind.css:146`
- Test: `frontend/src/styles/focus-ring.test.ts` (nuevo)

**Interfaces:**
- Produces: la utilidad `focus-ring` pasa a `outline: 2px solid var(--border-focus); outline-offset: 2px; box-shadow: var(--shadow-focus); border-color: var(--border-focus);`. Los usos (`focus-visible:focus-ring`) no cambian.

- [ ] **Step 1: Prueba que falla**

```ts
import { readFileSync } from 'node:fs';
it('focus-ring usa un contorno sólido con border.focus', () => {
  const css = readFileSync(new URL('./tailwind.css', import.meta.url), 'utf8');
  const rule = /@utility focus-ring \{([^}]*)\}/.exec(css)![1]!;
  expect(rule).toMatch(/outline:\s*2px solid var\(--border-focus\)/);
  expect(rule).toMatch(/outline-offset:\s*2px/);
  expect(rule).not.toMatch(/outline:\s*none/);
});
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/styles/focus-ring.test.ts` → FAIL.
- [ ] **Step 3:** Cambiar la utilidad.
- [ ] **Step 4: Revisión visual.** Con `pnpm dev`, recorrer con Tab la página `/design` y un diálogo. Donde un contenedor con `overflow-hidden` recorte el contorno (tarjetas, filas de tabla, celdas del calendario), usar `outline-offset: -2px` en ese elemento con la clase `focus-visible:-outline-offset-2`. Anotar en el commit qué elementos lo necesitaron.
- [ ] **Step 5:** Run `cd frontend && pnpm test && pnpm build` → PASS (snapshots de componentes sin cambios; presupuesto de bundle intacto).
- [ ] **Step 6: Commit** `fix(a11y): el foco es un contorno sólido que alcanza 3:1`

---

### Task 6: Modo de bajo consumo: núcleo e interruptor

**Files:**
- Create: `frontend/src/lib/data-saver/mode.ts`
- Create: `frontend/src/lib/data-saver/server.ts`
- Create: `frontend/src/components/app/data-saver.tsx` (`'use client'`)
- Create: `frontend/src/components/app/data-saver-control.tsx` (`'use client'`)
- Modify: `frontend/src/app/layout.tsx`, `frontend/src/components/app/providers.tsx`
- Modify: `frontend/src/components/app/user-menu.tsx`, `frontend/src/components/app/app-shell.tsx`
- Modify: `frontend/src/app/tenant/(app)/profile/page.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (espacio `common`, clave `dataSaver`)
- Test: `frontend/src/lib/data-saver/mode.test.ts`, `frontend/src/components/app/data-saver.test.tsx`, `user-menu` y `profile/page.test.tsx`

**Interfaces:**
- Produces:
  - `type DataSaverPref = 'auto' | 'on' | 'off'`; `const DATA_SAVER_COOKIE = 'av_ds'`.
  - `resolveDataSaver(cookie: string | undefined, saveData: string | null): { pref: DataSaverPref; active: boolean }`.
  - `getDataSaver(): Promise<{ pref: DataSaverPref; active: boolean }>` (servidor; lee `cookies()` y la cabecera `save-data`).
  - `<DataSaverProvider initial={{ pref, active }}>` y `useDataSaver(): { pref: DataSaverPref; active: boolean; setPref(p: DataSaverPref): void }`. Fuera del proveedor el gancho devuelve `{ pref: 'auto', active: false, setPref: () => {} }` (las pruebas de otros componentes no necesitan envolver).
  - `setPref`: `on`/`off` escriben `av_ds=<valor>; Path=/; Max-Age=31536000; SameSite=Lax` (más `Secure` si la página es https); `auto` borra la cookie; después `router.refresh()`.
  - En el cliente, con `pref === 'auto'`, `navigator.connection?.saveData === true` activa el modo aunque no llegara la cabecera.
  - `<DataSaverControl />`: grupo de tres opciones (automático, activado, desactivado) con el nombre accesible «Ahorro de datos». `<DataSaverBadge />`: marca «Ahorro de datos activo», solo se pinta si `active`.

Textos (`common.dataSaver`): `label` «Ahorro de datos» / «Data saver»; `auto` «Automático» / «Automatic»; `on` «Activado» / «On»; `off` «Desactivado» / «Off»; `help` «No carga vídeos ni imágenes hasta que lo pidas y consulta los avisos con menos frecuencia.» / «Videos and images load only when you ask, and notifications are checked less often.»; `active` «Ahorro de datos activo» / «Data saver on».

- [ ] **Step 1: Prueba que falla** (`mode.test.ts`)

```ts
it.each([
  [undefined, 'on', 'auto', true],
  [undefined, null, 'auto', false],
  [undefined, 'ON', 'auto', true],
  ['on', null, 'on', true],
  ['off', 'on', 'off', false],
  ['basura', 'on', 'auto', true],
  ['ON', null, 'auto', false],
] as const)('resolveDataSaver(%s, %s) → %s/%s', (cookie, header, pref, active) => {
  expect(resolveDataSaver(cookie, header)).toEqual({ pref, active });
});
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/lib/data-saver` → FAIL.
- [ ] **Step 3:** Implementar `mode.ts` y `server.ts`.
- [ ] **Step 4: Prueba del proveedor que falla** (`data-saver.test.tsx`)

```tsx
it('setPref("on") escribe la cookie y refresca', async () => { … expect(document.cookie).toContain('av_ds=on'); expect(refresh).toHaveBeenCalled(); });
it('setPref("auto") borra la cookie', async () => { document.cookie = 'av_ds=off'; … expect(document.cookie).not.toContain('av_ds'); });
it('en automático, navigator.connection.saveData activa el modo', () => { /* stub de navigator.connection */ expect(result.current.active).toBe(true); });
it('fuera del proveedor el modo está inactivo', () => { expect(renderHook(() => useDataSaver()).result.current.active).toBe(false); });
it('el control es un grupo con nombre accesible y axe pasa', async () => { … });
```

- [ ] **Step 5:** Implementar el proveedor y el control; cablear: `app/layout.tsx` llama a `getDataSaver()` y lo pasa a `Providers` (prop nueva `dataSaver`), que monta `DataSaverProvider` por dentro de `NextIntlClientProvider`. `UserMenu` muestra `DataSaverControl` entre el perfil y el separador. `AppShell` añade `DataSaverBadge` al principio de `trailing`. `/profile` añade una sección con el control y el texto `help`.
- [ ] **Step 6:** Run `cd frontend && pnpm test src/lib/data-saver src/components/app "src/app/tenant/(app)/profile" && pnpm typecheck && pnpm lint && pnpm build` → PASS, presupuesto de bundle sin cambios de excepción.
- [ ] **Step 7: Commit** `feat(ahorro-datos): preferencia por dispositivo e interruptor`

---

### Task 7: Modo de bajo consumo: vídeo

**Files:**
- Create: `frontend/src/components/ui/click-to-load.tsx` (y su exportación en `components/ui/index.ts`)
- Modify: `frontend/src/components/ui/native-video.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/video-player.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-content.tsx` (rama de YouTube)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/recordings-panel.tsx`
- Modify: `frontend/src/lib/community/forum-markdown.tsx` (vídeo de YouTube en un tema)
- Modify: `frontend/src/app/tenant/meet/[eventId]/meet-room.tsx`
- Modify: mensajes (`common.dataSaver.loadVideo` «Cargar vídeo» / «Load video»; `meet.dataNotice` «Con el ahorro de datos activo: una reunión consume muchos datos.» / «Data saver is on: a meeting uses a lot of data.»)
- Test: `components/ui/__tests__/click-to-load.test.tsx`, y las pruebas existentes de cada archivo tocado

**Interfaces:**
- Consumes: `useDataSaver()` (Tarea 6).
- Produces:
  - `ClickToLoad({ label, title, meta?, className?, children }: { label: string; title: string; meta?: string; className?: string; children: ReactNode })`. Antes del clic pinta un recuadro del tamaño del contenido con `title`, `meta` y un botón `label`. Tras el clic monta `children` y mueve el foco al contenido. **Una vez cargado, queda cargado** aunque el modo cambie.
  - `NativeVideoProps.preload?: 'metadata' | 'none'` (por defecto `'metadata'`).

Reglas: con el modo activo, todo `VideoFrame` (servicio de vídeo, Bunny, YouTube) va dentro de `ClickToLoad`; `NativeVideo` y el `<video>` de grabaciones reciben `preload="none"`. En `video-player.tsx` la decisión se toma **una vez al montar** (`useState(() => active)`), para que cambiar el interruptor no desmonte un reproductor en marcha.

- [ ] **Step 1: Pruebas que fallan**

```tsx
// click-to-load.test.tsx
it('no monta el contenido hasta el clic', async () => {
  render(<ClickToLoad label="Cargar vídeo" title="Clase 1"><iframe title="x" src="https://example.test" /></ClickToLoad>);
  expect(document.querySelector('iframe')).toBeNull();
  await userEvent.click(screen.getByRole('button', { name: 'Cargar vídeo' }));
  expect(document.querySelector('iframe')).not.toBeNull();
});
it('es accesible antes y después', async () => { … expectNoA11yViolations(container, { iframes: false }) });

// video-player.test.tsx (envuelto en <DataSaverProvider initial={{ pref: 'on', active: true }}>)
it('con ahorro de datos el iframe del servicio de vídeo espera al clic', …);
it('con ahorro de datos el vídeo nativo lleva preload="none"', …);
it('activar el modo con el vídeo ya montado no lo desmonta', async () => {
  // render con active:false → hay <video>; rerender con active:true → el MISMO nodo <video> sigue en el DOM
  expect(screen.getByLabelText(/Vídeo:/)).toBe(nodoInicial);
});
it('sin ahorro de datos todo sigue igual: preload="metadata" e iframe inmediato', …);
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/components/ui "src/app/tenant/(app)/courses/[id]/content"` → FAIL.
- [ ] **Step 3:** Implementar `ClickToLoad`, la prop `preload` y los cinco puntos de uso. En `meet-room.tsx`, el aviso `meet.dataNotice` va en la cabecera con `role="status"` solo si `active`.
- [ ] **Step 4:** Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS. La ruta `/tenant/courses/[id]` no puede pasar de 321 KB: `ClickToLoad` es pequeño; si el presupuesto falla, cargarlo con `next/dynamic` solo cuando `active`.
- [ ] **Step 5: Commit** `feat(ahorro-datos): el vídeo no se carga hasta pedirlo`

---

### Task 8: Modo de bajo consumo: imágenes y vistas previas

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-thumb.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-content.tsx` (vista previa de PDF, imagen y genérica)
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/calendar/event-card.tsx`, `event-detail-dialog.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/community/topic-card.tsx`, `community/[topicId]/post-item.tsx`
- Modify: `frontend/src/components/site/blocks/shared.tsx` (`SiteImg`) y quien construye su `BlockContext`
- Modify: mensajes (`common.dataSaver.viewImage` «Ver imagen» / «View image»; `common.dataSaver.view` «Ver» / «View»)
- Test: las pruebas existentes de cada archivo

**Interfaces:**
- Consumes: `useDataSaver()`, `getDataSaver()` (Tarea 6), `ClickToLoad` (Tarea 7).
- Produces: `BlockContext` gana `dataSaver?: boolean`; lo rellena la página que pinta la portada (servidor, con `getDataSaver()`).

Reglas con el modo activo:
- `ItemThumb`: nunca pide la miniatura; pinta el icono del tipo (la rama que ya existe para «sin imagen»). Tampoco llama a `refreshPosters`.
- `event-card.tsx` y `topic-card.tsx`: la imagen decorativa (`alt=""`) no se pinta.
- `event-detail-dialog.tsx` y `post-item.tsx`: `ClickToLoad` con `label` «Ver imagen» y `title` el nombre del archivo o del evento.
- `item-content.tsx`: la vista previa va en `ClickToLoad` con `label` «Ver», `title` el nombre del archivo y `meta` el tamaño (`MaterialFileInfo.sizeBytes`, con el formateador de tamaños que ya usa el archivo). **La URL firmada se pide al pulsar, no al montar**, para que un recuadro abierto mucho rato no use una URL caducada. El audio no cambia (ya usa `preload` nativo).
- `SiteImg`: con `ctx.dataSaver`, devuelve `null` si la imagen es decorativa y un bloque `bg-fill-subtle` con el texto alternativo si no lo es.

- [ ] **Step 1: Pruebas que fallan** (una por archivo, dentro de `<DataSaverProvider initial={{ pref: 'on', active: true }}>`)

```tsx
it('con ahorro de datos la miniatura es el icono y no hay <img>', () => { … expect(container.querySelector('img')).toBeNull(); });
it('con ahorro de datos el adjunto de imagen espera a «Ver imagen»', async () => { … });
it('con ahorro de datos la vista previa del PDF no pide la URL hasta «Ver»', async () => {
  expect(fetchPreview).not.toHaveBeenCalled();
  await userEvent.click(screen.getByRole('button', { name: 'Ver' }));
  expect(fetchPreview).toHaveBeenCalledTimes(1);
});
it('SiteImg con dataSaver no pinta una imagen decorativa', () => { … });
it('sin ahorro de datos nada cambia', () => { /* la aserción actual de cada archivo */ });
```

- [ ] **Step 2:** Run `cd frontend && pnpm test "src/app/tenant/(app)/courses/[id]" src/components/site` → FAIL.
- [ ] **Step 3:** Implementar.
- [ ] **Step 4:** Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `feat(ahorro-datos): imágenes y vistas previas bajo demanda`

---

### Task 9: Modo de bajo consumo: precarga de enlaces y sondeos

**Files:**
- Create: `frontend/src/components/ui/app-link.tsx`
- Create: `frontend/src/lib/data-saver/poll.ts`
- Modify: `frontend/src/components/ui/link.tsx` (usa `AppLink`)
- Modify (cambiar `import NextLink from 'next/link'` por `AppLink`): `components/ui/course-card.tsx`, `components/ui/breadcrumbs.tsx`, `components/app/top-nav.tsx`, `components/app/user-menu.tsx`, `components/app/brand.tsx`, `components/app/nav-item.tsx`, y bajo `app/tenant/(app)`: `admin/cohorts/cohorts-view.tsx`, `admin/users/users-table.tsx`, `courses/[id]/assignments/[itemId]/submissions-panel.tsx`, `courses/[id]/content/outline-panel.tsx`, `courses/[id]/units/[sectionId]/units-rail.tsx`, `courses/[id]/units/unit-card.tsx`, `courses/[id]/community/topic-card.tsx`, `courses/[id]/community/search/search-view.tsx`, `courses/[id]/community/activities/[itemId]/activity-header.tsx`, `courses/[id]/community/moderation/reports-view.tsx`
- Modify: `frontend/eslint.config.mjs`
- Modify: `frontend/src/lib/notifications/use-unread-count.ts`, `frontend/src/lib/calendar/hooks.ts`
- Test: `components/ui/__tests__/app-link.test.tsx`, `lib/data-saver/poll.test.ts`, la prueba de `use-unread-count`

**Interfaces:**
- Consumes: `useDataSaver()`.
- Produces:
  - `AppLink`: mismo tipo de props y `ref` que `next/link`. Con el modo activo fuerza `prefetch={false}`; si no, respeta la prop.
  - `const DATA_SAVER_POLL_FACTOR = 5`; `pollInterval(ms: number, active: boolean): number`.
  - Regla de ESLint `no-restricted-imports` para `next/link` en `src/app/tenant/**` y `src/components/**`, con `src/components/ui/app-link.tsx` como única excepción. `src/lib/nav/link-pending.tsx` importa `useLinkStatus`, no el componente, y queda fuera de la regla. `src/app/platform/**` no se toca.

Sondeos que se alargan: avisos (`POLL_MS`, 60 s → 300 s) y grabaciones (`RECORDINGS_POLL_MS`, 30 s → 150 s). No se tocan los que esperan una acción del propio usuario (`billing-view.tsx`, `unirse/retorno/return-view.tsx`, `lib/material/upload-task.ts`) ni los temporizadores que no hacen peticiones (`calendar-tab.tsx`, `unit-view.tsx`, `maintenance-form.tsx`, `video-knowledge-panel.tsx`).

- [ ] **Step 1: Pruebas que fallan**

```ts
it('pollInterval multiplica por 5 con el modo activo', () => { expect(pollInterval(60_000, true)).toBe(300_000); expect(pollInterval(60_000, false)).toBe(60_000); });
```
```tsx
it('AppLink desactiva la precarga con ahorro de datos', () => { /* espía de next/link: recibe prefetch === false */ });
it('AppLink respeta prefetch sin ahorro de datos', () => { /* prefetch indefinido se pasa tal cual; prefetch={false} sigue false */ });
// use-unread-count.test.ts, con temporizadores falsos y el proveedor activo:
it('con ahorro de datos no vuelve a pedir a los 60 s y sí a los 300 s', () => { … });
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/lib/data-saver src/components/ui src/lib/notifications` → FAIL.
- [ ] **Step 3:** Implementar, sustituir las importaciones y añadir la regla de ESLint.
- [ ] **Step 4:** Run `cd frontend && pnpm lint && pnpm typecheck && pnpm test && pnpm build` → PASS; `pnpm lint` no deja ninguna importación directa de `next/link` en las carpetas vigiladas.
- [ ] **Step 5: Commit** `feat(ahorro-datos): sin precarga de enlaces y sondeos más espaciados`

---

### Task 10: Tabla apilada (componente)

**Files:**
- Modify: `frontend/src/components/ui/table.tsx`
- Modify: `frontend/src/styles/tailwind.css` (reglas del modo apilado)
- Modify: mensajes (`common.showMore` «Ver más» / «Show more»; `common.showLess` «Ver menos» / «Show less», si no existen ya)
- Test: `frontend/src/components/ui/__tests__/table.test.tsx`

**Interfaces:**
- Produces:
  - `Table` gana `stack?: boolean`. Con `stack`, por debajo de `sm` (40 rem) cada fila es una tarjeta y cada celda un par «etiqueta: valor»; el encabezado se oculta a la vista y sigue para lectores de pantalla. Por encima de `sm` no cambia nada.
  - Con `stack`, los elementos declaran su rol de forma explícita (`table`, `rowgroup`, `row`, `columnheader`, `cell`), porque `display` distinto de tabla quita la semántica en algunos navegadores. Los hijos leen `stack` de un contexto interno.
  - `TableCell` gana `label?: string` (texto de su columna; se pinta antes del valor en modo apilado), `primary?: boolean` (identifica la fila: va primero, en negrita y sin etiqueta) y `detail?: boolean` (oculta en modo apilado hasta desplegar la fila).
  - `TableRowToggle({ moreLabel, lessLabel }: { moreLabel: string; lessLabel: string })`: celda con un botón (`aria-expanded`) que despliega las celdas `detail` de su fila. Solo es visible en modo apilado y por debajo de `sm`.

- [ ] **Step 1: Pruebas que fallan**

```tsx
const tabla = (
  <Table stack>
    <TableHeader><TableRow><TableHead>Nombre</TableHead><TableHead>Correo</TableHead><TableHead>Rol</TableHead></TableRow></TableHeader>
    <TableBody>
      <TableRow interactive onClick={abrir}>
        <TableCell primary>Ana</TableCell><TableCell label="Correo">ana@x.test</TableCell><TableCell label="Rol" detail>Docente</TableCell>
        <TableRowToggle moreLabel="Ver más" lessLabel="Ver menos" />
      </TableRow>
    </TableBody>
  </Table>
);
it('declara los roles de tabla', () => { render(tabla); expect(screen.getByRole('table')).toBeInTheDocument(); expect(screen.getAllByRole('columnheader')).toHaveLength(3); expect(screen.getByRole('cell', { name: /ana@x\.test/ })).toHaveAttribute('data-label', 'Correo'); });
it('el botón despliega las celdas de detalle', async () => { … expect(boton).toHaveAttribute('aria-expanded', 'false'); await userEvent.click(boton); expect(boton).toHaveAttribute('aria-expanded', 'true'); expect(screen.getByRole('row', { name: /Ana/ })).toHaveAttribute('data-expanded', 'true'); });
it('una fila interactiva sigue abriendo con Enter y el botón no la dispara', async () => { fila.focus(); await userEvent.keyboard('{Enter}'); expect(abrir).toHaveBeenCalledTimes(1); await userEvent.click(boton); expect(abrir).toHaveBeenCalledTimes(1); });
it('TableEmpty ocupa la tarjeta entera en modo apilado', () => { /* <Table stack> con solo <TableEmpty colSpan={3}>: role="cell", sin data-label */ });
it('sin stack no añade roles ni atributos', () => { /* la tabla de hoy: sin role explícito ni data-stack */ });
it('axe pasa con y sin stack', async () => { … });
```

- [ ] **Step 2:** Run `cd frontend && pnpm test src/components/ui/__tests__/table.test.tsx` → FAIL.
- [ ] **Step 3:** Implementar. Las reglas CSS van en `tailwind.css` bajo `@media (width < 40rem)` y solo para `table[data-stack]`.
- [ ] **Step 4:** Run `cd frontend && pnpm test src/components/ui && pnpm typecheck && pnpm lint` → PASS.
- [ ] **Step 5: Commit** `feat(ui): modo apilado de la tabla para pantallas estrechas`

---

### Task 11: Tablas apiladas en las vistas de la institución

**Files (todas bajo `frontend/src/app/tenant/(app)`):**
- Modify: `admin/backups/backups-view.tsx`, `admin/backups/job-detail-dialog.tsx`, `admin/billing/billing-view.tsx`, `admin/categories/categories-view.tsx`, `admin/cohorts/cohorts-view.tsx`, `admin/cohorts/[id]/cohort-detail.tsx`, `admin/income/income-view.tsx`, `admin/roles/page.tsx`, `admin/users/users-table.tsx`, `admin/withdrawals/withdrawals-view.tsx`, `courses/[id]/assignments/[itemId]/submissions-panel.tsx`, `courses/[id]/community/activities/[itemId]/participation/participation-view.tsx`, `courses/[id]/import-dialog.tsx`, `courses/[id]/participants-panel.tsx`
- Test: la prueba que ya tiene cada vista

**Interfaces:**
- Consumes: `Table stack`, `TableCell label | primary | detail`, `TableRowToggle` (Tarea 10).

Reglas por vista: `<Table stack>`; cada `TableCell` lleva `label` con **el mismo texto traducido** que su `TableHead`; la celda que identifica la fila (nombre de usuario, de cohorte, de categoría, fecha del respaldo, estudiante) lleva `primary`; la columna de acciones va sin `label`. En `income-view.tsx` y `participation-view.tsx` (9 columnas) quedan a la vista la celda `primary` y las dos siguientes; el resto lleva `detail` y la fila añade `TableRowToggle`.

- [ ] **Step 1: Prueba que falla, la misma en cada archivo de prueba**

```tsx
it('cada celda de datos lleva la etiqueta de su columna', () => {
  renderVista();
  const cabeceras = screen.getAllByRole('columnheader').map((h) => h.textContent);
  for (const celda of screen.getAllByRole('cell')) {
    const etiqueta = celda.getAttribute('data-label');
    if (etiqueta !== null) expect(cabeceras).toContain(etiqueta);
  }
  expect(screen.getAllByRole('cell').some((c) => c.hasAttribute('data-primary'))).toBe(true);
});
```

- [ ] **Step 2:** Run `cd frontend && pnpm test "src/app/tenant/(app)"` → FAIL en las 14.
- [ ] **Step 3:** Aplicar las reglas vista por vista.
- [ ] **Step 4:** Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `feat(móvil): las tablas de la institución se apilan en pantallas estrechas`

---

### Task 12: Suite móvil, reflow a 320 px y WCAG 2.1 en axe

**Files:**
- Modify: `frontend/playwright.config.ts`
- Modify: `frontend/e2e/a11y.ts`
- Create: `frontend/e2e/mobile-reflow.spec.ts`
- Create: `frontend/e2e/data-saver.spec.ts`
- Modify: `frontend/e2e/courses-flows.spec.ts:222-233`, `frontend/e2e/material-flows.spec.ts:162-178` (sus dos pruebas a 375 px pasan a `mobile-reflow.spec.ts`)
- Modify: `Makefile`, `docs/deploy.md`

**Interfaces:**
- Consumes: `test`, `login`, `Tenant`, `registerTenant` de `e2e/fixtures.ts`; todo lo anterior del plan.
- Produces:
  - `expectAccessible(page)` evalúa `['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']`.
  - `expectNoHorizontalOverflow(page): Promise<void>` en `e2e/a11y.ts`: `document.documentElement.scrollWidth <= document.documentElement.clientWidth`.
  - Proyecto `mobile` en Playwright (`devices['Pixel 7']`, mismo `launchOptions` que `chromium`), con `testMatch: /(mobile-reflow|data-saver)\.spec\.ts$/`. El proyecto `chromium` ignora esas dos specs.
  - Objetivo `make e2e-mobile` → `cd frontend && pnpm e2e --project=mobile`.

`mobile-reflow.spec.ts` fija el ancho en 320×640 y, para cada ruta, comprueba `expectNoHorizontalOverflow` y `expectAccessible`. Rutas: `/login`, `/`, `/courses`, la ficha de un curso en cada pestaña, una página de unidad, el aula (`/courses/{id}/learn`), una tarea y su panel de entregas, el calendario en agenda y con `?vista=mes`, `/profile`, y de administración `/admin/users`, `/admin/cohorts`, `/admin/categories`, `/admin/backups`, `/admin/billing`, `/admin/income`, `/admin/theme`, `/admin/site`. El curso, la unidad y la tarea se crean con los ayudantes que ya usan `courses-flows.spec.ts` y `material-flows.spec.ts`.

`data-saver.spec.ts` (spec §3.5): con la cookie `av_ds=on`, visita `/courses`, la ficha del curso y un ítem de vídeo de YouTube, y antes de cualquier clic comprueba que no hay ningún `iframe[src]` de reproductor ni ninguna petición de tipo `image` o `media` a orígenes que no sean el propio (el logotipo de la institución se excluye por su URL). Repite sin la cookie y registra las dos sumas de bytes con `test.info().annotations`. Una tercera prueba envía `Save-Data: on` sin cookie y comprueba que se ve «Ahorro de datos activo».

- [ ] **Step 1:** Añadir las dos etiquetas a `expectAccessible` y correr la suite actual.

Run: `cd frontend && pnpm e2e --project=chromium`
Expected: pasa, o lista violaciones nuevas de WCAG 2.1. Cada violación se corrige en el componente que la causa (con su prueba de componente) antes de seguir.

- [ ] **Step 2:** Añadir el proyecto `mobile`, `expectNoHorizontalOverflow` y las dos specs.
- [ ] **Step 3:** Run `cd frontend && pnpm e2e --project=mobile`. Expected: FAIL en las rutas que desbordan.
- [ ] **Step 4:** Corregir cada desborde en su componente. Es obligatorio para todas las rutas salvo `/admin/site` y `/admin/theme`: si su arreglo no es pequeño, van a una constante `REFLOW_EXCLUIDAS` de la spec con un comentario que diga por qué, y se anotan para la declaración de la Tarea 14.
- [ ] **Step 5:** Run `cd frontend && pnpm e2e` → PASS en `chromium`, `video-service` y `mobile`.
- [ ] **Step 6:** `Makefile`: objetivo `e2e-mobile` con su texto de ayuda `##`. `docs/deploy.md`: subsección nueva al final de «0. Requisitos de producción», «Comprobaciones antes de etiquetar una versión», que pide `make check` y `make e2e-mobile` y explica que sustituyen al CI.
- [ ] **Step 7:** Anotar en `memory/knowledge/aprendizajes.md` las dos sumas de bytes de `data-saver.spec.ts`.
- [ ] **Step 8: Commit** `test(móvil): proyecto móvil, reflow a 320 px y WCAG 2.1 en axe`

---

### Task 13: Pendientes de teclado y lector de pantalla

**Files:**
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/classroom-view.tsx`, `frontend/src/app/tenant/meet/[eventId]/meet-room.tsx` (enlace de salto)
- Modify: `frontend/src/styles/tailwind.css` y los 12 archivos que usan `h-control-sm`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/units/unit-card.tsx`
- Modify: `frontend/src/components/ui/sortable-list.tsx:218-224`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/community/activities/[itemId]/participation/participation-view.tsx:51,118`
- Modify: `frontend/src/components/ui/alert-dialog.tsx` y los diálogos que pasan opciones de radio como descripción
- Modify: el componente del calendario que pinta la caja de fecha (mes abreviado sobre el número del día) y su esqueleto de carga
- Test: la prueba de componente de cada archivo

**Interfaces:**
- Produces: `AlertDialog` gana `body?: ReactNode`, que se pinta entre la descripción y los botones y **no** entra en `aria-describedby`.

Arreglos, cada uno con su aserción:

1. **Enlace de salto.** En el aula y en `/meet`, primer elemento enfocable: `<a href="#main">` con el mismo texto (`nav.skipToContent`) y las mismas clases que el de `components/app/app-shell.tsx:46-48`. En `meet-room.tsx`, `<main>` gana `id="main"` y `tabIndex={-1}`. Aserción: el primer `Tab` enfoca un enlace con `href="#main"`.
2. **Texto ampliado.** Todo `h-control-sm` pasa a `min-h-control-sm`. Aserción: ningún archivo de `src` contiene `h-control-sm` sin el prefijo `min-`.
3. **Tarjeta de unidad.** El enlace lleva `aria-labelledby` con los `id` (`useId`) del antetítulo y del título. Aserción: `getByRole('link', { name: 'Unidad 1 Introducción' })`.
4. **`SortableList`.** Se quita `aria-disabled:pointer-events-none`; el botón deshabilitado sigue enfocable y `onClick` no hace nada si está `aria-disabled`. Aserción: un clic en «Subir» de la primera fila no llama a `onMove` y el botón conserva su `title`.
5. **Informe de participación.** Los dos «—» pasan a `<span aria-hidden>—</span><span className="sr-only">{texto}</span>`. Aserción: `getByText(t('noDate'))` existe y ningún `span` lleva `aria-label`.
6. **`AlertDialog`.** Los usos que meten un `RadioGroup` en `description` lo pasan a `body`. Aserción: el `aria-describedby` del diálogo no apunta a un nodo que contenga radios.
7. **Calendario.** La caja de fecha se envuelve en `<time dateTime>`; las partes visibles llevan `aria-hidden` y un `sr-only` da la fecha completa con `dayHeading` de las utilidades del calendario. El esqueleto de carga lleva `role="status"` y un nombre accesible. Aserción: `getByText('lunes, 3 de noviembre')` (con la configuración regional de la prueba) y `getByRole('status')` durante la carga.

- [ ] **Step 1:** Escribir las siete aserciones en sus archivos de prueba; cada archivo tocado termina con `expectNoA11yViolations`.
- [ ] **Step 2:** Run `cd frontend && pnpm test` → FAIL en las siete.
- [ ] **Step 3:** Implementar los siete arreglos.
- [ ] **Step 4:** Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS.
- [ ] **Step 5: Commit** `fix(a11y): enlace de salto en el aula y la sala, y pendientes de lector de pantalla`

---

### Task 14: Declaración de accesibilidad

**Files:**
- Modify: `backend/src/main/java/cloud/aulasvirtuales/lms/settings/SettingKeys.java`, `settings/internal/SettingRegistry.java`
- Create: `backend/src/main/java/cloud/aulasvirtuales/lms/site/internal/web/AccessibilityController.java`
- Test: `backend/src/test/java/cloud/aulasvirtuales/lms/site/internal/web/AccessibilityControllerTest.java`
- Create: `frontend/src/app/platform/console/settings/accessibility/page.tsx` y su formulario (calcados de `console/settings/mail`), más la entrada en el menú de ajustes de la consola
- Create: `frontend/src/lib/accessibility/statement.ts`
- Create: `frontend/src/app/tenant/accesibilidad/page.tsx`
- Modify: `frontend/src/app/tenant/login/page.tsx` (pie)
- Modify: mensajes (espacio nuevo `accessibility`; `platform` para la página de la consola)
- Test: `frontend/src/app/tenant/accesibilidad/page.test.tsx`, la prueba de `login/page.tsx`

**Interfaces:**
- Produces (backend):
  - `SettingKeys.ACCESSIBILITY_CONTACT_EMAIL = "accessibility.contact_email"`, registrado como no secreto y validado como dirección de correo.
  - `GET /api/public/accessibility` → `{ "contactEmail": string | null }`, con `Cache-Control: no-store`. Lee `PlatformSettings.fresh()`.
  - `GET /api/platform/settings/accessibility` y `PUT` (cuerpo `{ "contactEmail": string }`, vacío borra la clave), con `@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")` y auditoría, igual que `mail/internal/web/PlatformMailController.java`.
- Produces (frontend):
  - `statement.ts`: `export const STATEMENT = { standard: 'WCAG 2.1 AA', evaluatedOn: '2026-11-10', screenReaders: ['VoiceOver'] as string[], reflowExcluded: [] as string[] }`. La Tarea 15 actualiza estos valores con lo que salga de la revisión manual.
  - Ruta pública `/accesibilidad` en el dominio de la institución (no está en `PROTECTED_TENANT` de `frontend/src/proxy.ts`). Sin contacto configurado llama a `notFound()`.

Contenido de la página (spec §7.2), con el logotipo y el nombre de la institución en un `AuthLayout` de ancho `xl`: norma y estado («parcialmente conforme»); cómo se evaluó (axe en pruebas de componente y de extremo a extremo, revisión manual con los lectores de `STATEMENT.screenReaders`, fecha `evaluatedOn`); excepciones (sala de reuniones de un tercero; contenido que suben docentes y estudiantes; CSS propio de la institución; vídeos fuera del servicio de vídeo sin subtítulos; las rutas de `reflowExcluded` si hay alguna); contacto con enlace `mailto:`; y quién mantiene la plataforma. Un `h1` y un `h2` por sección.

- [ ] **Step 1: Pruebas de backend que fallan**

```java
@Test void publicEndpointReturnsNullWhenUnset()          // GET /api/public/accessibility → 200, $.contactEmail == null, Cache-Control: no-store
@Test void platformAdminSetsAndClearsTheContact()        // PUT {"contactEmail":"accesibilidad@ejemplo.test"} → 200; GET público lo devuelve; PUT {"contactEmail":""} → GET público null
@Test void rejectsSomethingThatIsNotAnEmail()            // PUT {"contactEmail":"no-es-correo"} → 422 VALIDATION
@Test void tenantUserCannotChangeIt()                    // PUT con sesión de institución → 403
```

- [ ] **Step 2:** Run `cd backend && ./mvnw -B test -Dtest=AccessibilityControllerTest` → FAIL.
- [ ] **Step 3:** Implementar clave, registro y controlador. Run `./mvnw -B test -Dtest='AccessibilityControllerTest,ModularityTest'` → PASS.
- [ ] **Step 4: Pruebas de frontend que fallan**

```tsx
it('pinta norma, evaluación, excepciones y el correo como mailto', async () => { /* contacto 'a@b.test' */ expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Accesibilidad'); expect(screen.getByRole('link', { name: 'a@b.test' })).toHaveAttribute('href', 'mailto:a@b.test'); await expectNoA11yViolations(container); });
it('sin contacto responde 404', async () => { await expect(render(await Page())).rejects.toThrow(/NEXT_NOT_FOUND|NEXT_HTTP_ERROR_FALLBACK;404/); });
// login/page.test.tsx
it('el pie enlaza a /accesibilidad solo si hay contacto', async () => { … });
it('al vaciar el contacto el enlace desaparece en la siguiente carga', async () => { /* dos renders con respuestas distintas del mismo fetch simulado: el segundo no usa el valor anterior */ });
```

- [ ] **Step 5:** Run `cd frontend && pnpm test src/app/tenant/accesibilidad src/app/tenant/login` → FAIL.
- [ ] **Step 6:** Implementar la página, el pie del login (la petición a `public/accessibility` va con `cache: 'no-store'`) y la página de la consola.
- [ ] **Step 7:** Run `cd frontend && pnpm test && pnpm typecheck && pnpm lint && pnpm build` → PASS. Añadir `/accesibilidad` a la lista de rutas de `e2e/mobile-reflow.spec.ts` (configurando antes el contacto por la API de plataforma si la spec tiene credenciales `E2E_PLATFORM_*`; si no, se omite con `test.skip` y su motivo).
- [ ] **Step 8: Commit** `feat(accesibilidad): declaración pública por institución con contacto de la plataforma`

---

### Task 15: Revisión manual y cierre de la evidencia

**Files:**
- Create: `docs/accesibilidad/revision-manual.md`
- Modify: `frontend/src/lib/accessibility/statement.ts`
- Modify: `memory/context/estado-actual.md`, `memory/tasks/backlog.md`, `memory/knowledge/aprendizajes.md`

**Interfaces:**
- Consumes: la lista de rutas de `e2e/mobile-reflow.spec.ts` (Tarea 12); `STATEMENT` (Tarea 14).

- [ ] **Step 1:** Escribir `revision-manual.md`: una tabla con una fila por ruta de la Tarea 12 y las columnas «Solo teclado», «VoiceOver», «NVDA», «Hallazgos» y «Fecha». Debajo, qué se comprueba en cada pasada: se llega a todo con Tab en un orden lógico; el foco siempre se ve; ningún control atrapa el foco; los diálogos devuelven el foco al cerrar; cada control tiene nombre; los cambios de estado se anuncian; los encabezados forman un esquema coherente.
- [ ] **Step 2: Pasada de teclado** (la hace quien ejecuta el plan, con el navegador contra `pnpm dev`): recorrer cada ruta y rellenar «Solo teclado». Lo pequeño se corrige con su prueba de componente; lo demás va a `memory/tasks/backlog.md`.
- [ ] **Step 3: Pasada con lector de pantalla (usuario).** Pedir al usuario que recorra la lista con VoiceOver y devuelva los hallazgos. Si no hay máquina con Windows, la columna «NVDA» queda como «no realizada».
- [ ] **Step 4:** Actualizar `STATEMENT`: `evaluatedOn` con la fecha de la última pasada, `screenReaders` con los que de verdad se usaron y `reflowExcluded` con lo que dejó la Tarea 12.
- [ ] **Step 5:** Run `cd frontend && pnpm test src/app/tenant/accesibilidad && pnpm build` → PASS.
- [ ] **Step 6:** Actualizar la memoria del proyecto: estado del frente A, pendientes que salieron de la revisión y aprendizajes.
- [ ] **Step 7: Commit** `docs(accesibilidad): revisión manual y fecha de evaluación`

---

### Task 16: Respaldo fuera del servidor (operador)

No hay código. Lo ejecuta el usuario en el servidor y en Cloudflare, con `docs/deploy.md` §6.12 abierto. Quien ejecuta el plan acompaña y deja el resultado escrito.

**Files:**
- Modify: `memory/knowledge/infra-produccion.md` (sección «Registro»), `memory/tasks/backlog.md` («Acciones pendientes del operador»)

- [ ] **Step 1 (usuario):** `SETTINGS_MASTER_KEY` y la clave privada de `age` guardadas en el gestor de contraseñas.
- [ ] **Step 2 (usuario):** bucket R2 `aulasvirtuales-backups` con Bucket Lock de 35 días, ciclo de vida y un token `Object Read & Write` limitado a ese bucket. Si la cuenta no ofrece Bucket Lock, segundo bucket en otra cuenta.
- [ ] **Step 3 (usuario):** `age` y `rclone` instalados; `/etc/default/aulasvirtuales-backup` con `BACKUP_REMOTE`, `AGE_RECIPIENT` y `AGE_RECIPIENT_CHECK`; `infra/bin/backup.sh manual`.
  Expected: imprime la ruta del volcado cifrado y en el bucket aparecen tres objetos (volcado, manifest y secretos).
- [ ] **Step 4 (usuario):** `infra/bin/restore-check.sh` en verde e `infra/bin/install-cron.sh`.
- [ ] **Step 5 (usuario):** restauración completa en un contenedor desechable, cronometrada.
- [ ] **Step 6:** Anotar en `infra-produccion.md` la fecha, el tamaño del volcado y el tiempo real de restauración; marcar los pendientes del operador en `backlog.md`; quitar de `estado-actual.md` la nota «`BACKUP_REMOTE` sigue vacío».
- [ ] **Step 7: Commit** `docs(memoria): respaldo remoto activo y restauración cronometrada`

---

## Orden y dependencias

- 1 → 2 → 3 → 4 (contraste). 5 es independiente.
- 6 → 7 → 8 y 6 → 9 (bajo consumo). 8 necesita `ClickToLoad` de la 7.
- 10 → 11 (tablas).
- 12 va después de 5, 9 y 11: mide el resultado de todas.
- 13 es independiente. 14 es independiente salvo su último paso, que toca la spec de la 12.
- 15 cierra: necesita 12 y 14. 16 puede hacerse en cualquier momento.
