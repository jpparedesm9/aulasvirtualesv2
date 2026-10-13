# Editor de contenido del docente (E) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Compactar el editor del docente (secciones plegables con pliegue recordado, filas con miniatura y un estado, cuotas en un resumen plegado) sin cambiar su lógica de edición.

**Architecture:** Solo frontend. Un hook de pliegue sobre `localStorage`, un `QuotaSummary` plegable, `SectionPanel` con región plegable, `ItemRow` compacta reutilizando `ItemThumb` (de A), y una barra superior dentro de `ContentEditor` que absorbe el interruptor «Ver como estudiante» de `ContentTab`.

**Tech Stack:** Next.js 15, React 19, next-intl (es/en), Tailwind, Vitest + Testing Library.

**Spec:** `docs/superpowers/specs/2026-10-13-editor-del-docente-design.md`

## Global Constraints

- Directorio de trabajo del código: `frontend/src/app/tenant/(app)/courses/[id]/content/` (en adelante `content/`).
- Backend, DTO y `useMaterialActions` **no cambian**.
- Textos en `frontend/messages/es.json` **y** `en.json`, namespace `material` (insertar tras `"previewAsStudent"`, línea ~1270).
- Nada de información solo en color: todo estado/aviso lleva texto.
- `localStorage` siempre dentro de `try/catch`; la UI debe funcionar sin él.
- No tocar la lógica de foco de `ItemRow` (`rememberNeighbour`, `focusRow`, `afterDialog`) ni el atributo `data-item-id` ni la anidación `li` (sección) › `li` (ítem).
- Presupuesto de bundle ≤ 300 KB gzip por ruta (`pnpm build`).
- Node 24: `export PATH="$HOME/.nvm/versions/node/v24.14.0/bin:$PATH"`. Tests: `pnpm vitest run <ruta>` desde `frontend/`.
- Convención de commits: `feat(editor): …`, terminar con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.

## Review Focus

- `localStorage` que lanza o con JSON corrupto/no-array ⇒ todo abierto, sin romper (Task 1).
- Ids de secciones borradas en el almacenamiento no deben acumularse ni plegar secciones nuevas (Task 1).
- Cuota ≥ 80 %/100 % debe verse **en texto con el resumen plegado** (también la de vídeo) (Task 2).
- Eliminar un ítem / cerrar diálogos conserva el foco con la nueva estructura (Task 4; tests existentes).
- Sección plegada con una subida en curso: la subida no se cancela y el contador de borradores sigue correcto (Task 3).
- Curso sin secciones / carga / error siguen mostrando el interruptor «Ver como estudiante» (Task 3 y 5).

## File Structure

- Create `frontend/src/lib/material/collapsed-sections.ts` (+ `.test.ts`): hook de pliegue persistente.
- Create `content/reveal.tsx`: envoltorio que muestra Subir/Bajar solo con hover/foco en dispositivos con puntero.
- Modify `content/quota-summary.tsx`: resumen plegable.
- Modify `content/section-panel.tsx`, `content/content-editor.tsx`, `content/item-row.tsx`, `content/content-tab.tsx`.
- Modify tests: `content-items.test.tsx` (cuotas, fila), `content-editor.test.tsx`, `content-tab.test.tsx`; create `section-panel.test.tsx`, `quota-summary.test.tsx`.
- Modify `frontend/messages/{es,en}.json`.

---

### Task 1: Hook `useCollapsedSections`

**Files:**
- Create: `frontend/src/lib/material/collapsed-sections.ts`
- Test: `frontend/src/lib/material/collapsed-sections.test.ts`

**Interfaces:**
- Produces: `useCollapsedSections(courseId: string, knownIds: readonly string[]): { isOpen(id: string): boolean; toggle(id: string): void; setAll(open: boolean): void; allOpen: boolean }`

- [ ] **Step 1: Write the failing test** (`collapsed-sections.test.ts`)

```ts
import { act, renderHook } from '@testing-library/react';
import { useCollapsedSections } from './collapsed-sections';

const KEY = 'aulas:editor:collapsed:c1';

describe('useCollapsedSections', () => {
  beforeEach(() => window.localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('starts with every section open', () => {
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    expect(result.current.isOpen('a')).toBe(true);
    expect(result.current.allOpen).toBe(true);
  });

  it('toggles a section and remembers it per course', () => {
    const first = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => first.result.current.toggle('a'));
    expect(first.result.current.isOpen('a')).toBe(false);
    expect(JSON.parse(window.localStorage.getItem(KEY) ?? '[]')).toEqual(['a']);
    first.unmount();
    const second = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    expect(second.result.current.isOpen('a')).toBe(false);
    expect(second.result.current.isOpen('b')).toBe(true);
    const other = renderHook(() => useCollapsedSections('c2', ['a']));
    expect(other.result.current.isOpen('a')).toBe(true);
  });

  it('collapses and expands everything', () => {
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => result.current.setAll(false));
    expect(result.current.isOpen('a')).toBe(false);
    expect(result.current.isOpen('b')).toBe(false);
    expect(result.current.allOpen).toBe(false);
    act(() => result.current.setAll(true));
    expect(result.current.allOpen).toBe(true);
    expect(window.localStorage.getItem(KEY)).toBeNull();
  });

  it('drops stale ids when saving', () => {
    window.localStorage.setItem(KEY, JSON.stringify(['gone', 'a']));
    const { result } = renderHook(() => useCollapsedSections('c1', ['a', 'b']));
    act(() => result.current.toggle('b'));
    expect(JSON.parse(window.localStorage.getItem(KEY) ?? '[]').sort()).toEqual(['a', 'b']);
  });

  it('ignores corrupt storage', () => {
    window.localStorage.setItem(KEY, '{not json');
    const { result } = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(result.current.isOpen('a')).toBe(true);
    window.localStorage.setItem(KEY, JSON.stringify({ a: 1 }));
    const again = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(again.result.current.isOpen('a')).toBe(true);
  });

  it('works when storage throws', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('denied'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
    const { result } = renderHook(() => useCollapsedSections('c1', ['a']));
    expect(result.current.isOpen('a')).toBe(true);
    act(() => result.current.toggle('a'));
    expect(result.current.isOpen('a')).toBe(false);
  });
});
```

- [ ] **Step 2: Run to verify it fails**

Run: `cd frontend && pnpm vitest run src/lib/material/collapsed-sections.test.ts`
Expected: FAIL (módulo inexistente).

- [ ] **Step 3: Implement** (`collapsed-sections.ts`)

```ts
'use client';
import { useCallback, useEffect, useState } from 'react';

const storageKey = (courseId: string) => `aulas:editor:collapsed:${courseId}`;

function read(courseId: string): string[] {
  try {
    const raw = window.localStorage.getItem(storageKey(courseId));
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter((v): v is string => typeof v === 'string') : [];
  } catch {
    return [];
  }
}

function write(courseId: string, ids: string[]) {
  try {
    if (ids.length === 0) window.localStorage.removeItem(storageKey(courseId));
    else window.localStorage.setItem(storageKey(courseId), JSON.stringify(ids));
  } catch {
    /* sin almacenamiento: el pliegue vive solo en memoria */
  }
}

/** Secciones plegadas del editor, recordadas por curso y navegador. Todo abierto si no hay (o no se puede leer) almacenamiento. */
export function useCollapsedSections(courseId: string, knownIds: readonly string[]) {
  const [collapsed, setCollapsed] = useState<ReadonlySet<string>>(() => new Set());
  // Se lee tras montar: el servidor no conoce el almacenamiento y la hidratación no debe diferir.
  useEffect(() => { setCollapsed(new Set(read(courseId))); }, [courseId]);

  const commit = useCallback((next: Set<string>) => {
    const kept = [...next].filter((id) => knownIds.includes(id));
    setCollapsed(new Set(kept));
    write(courseId, kept);
  }, [courseId, knownIds]);

  const isOpen = useCallback((id: string) => !collapsed.has(id), [collapsed]);
  const toggle = useCallback((id: string) => {
    const next = new Set(collapsed);
    if (next.has(id)) next.delete(id); else next.add(id);
    commit(next);
  }, [collapsed, commit]);
  const setAll = useCallback((open: boolean) => commit(open ? new Set() : new Set(knownIds)), [commit, knownIds]);
  const allOpen = knownIds.every((id) => !collapsed.has(id));
  return { isOpen, toggle, setAll, allOpen };
}
```

- [ ] **Step 4: Run to verify it passes** — mismo comando. Expected: PASS (6 tests).

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/collapsed-sections.ts frontend/src/lib/material/collapsed-sections.test.ts
git commit -m "feat(editor): hook de secciones plegadas por curso"
```

---

### Task 2: `QuotaSummary` plegable + `Reveal` + mensajes

**Files:**
- Modify: `content/quota-summary.tsx`
- Create: `content/reveal.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json`
- Modify tests: `content/content-items.test.tsx` (2 tests de cuota), create `content/quota-summary.test.tsx`

**Interfaces:**
- Produces: `<QuotaSummary courseId />` (misma firma); `<Reveal>{children}</Reveal>` (envoltorio `span`, solo estilo).
- Produces mensajes `material` usados también en Tasks 3 y 5.

- [ ] **Step 1: Mensajes.** Insertar tras `"previewAsStudent"` en cada archivo:

`es.json`:
```json
  "quotaSummaryFiles": "Espacio usado: archivos {files} %",
  "quotaSummaryBoth": "Espacio usado: archivos {files} % · vídeo {video} %",
  "editorSummary": "{sections, plural, one {# sección} other {# secciones}} · {items, plural, one {# elemento} other {# elementos}}",
  "collapseAll": "Plegar todo",
  "expandAll": "Desplegar todo",
  "sectionToggle": "Mostrar u ocultar «{title}»",
  "sectionSummary": "{items, plural, =0 {Sin elementos} one {# elemento} other {# elementos}}",
  "sectionDrafts": "{count} en borrador",
```
`en.json`:
```json
  "quotaSummaryFiles": "Space used: files {files}%",
  "quotaSummaryBoth": "Space used: files {files}% · video {video}%",
  "editorSummary": "{sections, plural, one {# section} other {# sections}} · {items, plural, one {# item} other {# items}}",
  "collapseAll": "Collapse all",
  "expandAll": "Expand all",
  "sectionToggle": "Show or hide “{title}”",
  "sectionSummary": "{items, plural, =0 {No items} one {# item} other {# items}}",
  "sectionDrafts": "{count} in draft",
```
(Si hay test de paridad de claves es/en, debe seguir verde.)

- [ ] **Step 2: Write failing tests** (`quota-summary.test.tsx`)

```tsx
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { QuotaSummary } from './quota-summary';

const quota = (q: Record<string, number>) =>
  vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json(q));

describe('QuotaSummary', () => {
  beforeEach(() => vi.restoreAllMocks());

  it('shows only the summary until expanded', async () => {
    quota({ fileBytesUsed: 10, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    const toggle = await screen.findByRole('button', { name: 'Espacio usado: archivos 10 %' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('meter')).toBeNull();
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('meter', { name: 'Espacio de archivos de la institución' })).toHaveAttribute('aria-valuetext', '10 B de 100 B');
  });

  it('keeps the warning text visible while collapsed', async () => {
    quota({ fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    expect(await screen.findByText('Queda poco espacio para archivos.')).toBeInTheDocument();
    expect(screen.queryByRole('meter')).toBeNull();
  });

  it('warns about video when only video is full', async () => {
    quota({ fileBytesUsed: 1, fileBytesLimit: 100, maxFileBytes: 50, videoBytesUsed: 100, videoBytesLimit: 100 });
    render(<QuotaSummary courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Espacio usado: archivos 1 % · vídeo 100 %' })).toBeInTheDocument();
    expect(screen.getByText('Se alcanzó la cuota de vídeo de la institución.')).toBeInTheDocument();
    expect(screen.queryByText('Queda poco espacio para archivos.')).toBeNull();
  });

  it('shows each warning once when expanded', async () => {
    quota({ fileBytesUsed: 85, fileBytesLimit: 100, maxFileBytes: 50 });
    render(<QuotaSummary courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));
    expect(screen.getAllByText('Queda poco espacio para archivos.')).toHaveLength(1);
  });

  it('renders nothing without data', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () => Response.json({}, { status: 500 }));
    const { container } = render(<QuotaSummary courseId="c1" />);
    await new Promise((r) => setTimeout(r, 0));
    expect(container).toBeEmptyDOMElement();
  });
});
```

- [ ] **Step 3: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/quota-summary.test.tsx"` → FAIL.

- [ ] **Step 4: Implement** `quota-summary.tsx`

```tsx
'use client';
import { AlertTriangle, ChevronDown, OctagonAlert } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { QuotaBar, quotaTone } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { cn } from '@/lib/utils/cn';
import { formatBytes } from '@/lib/utils/datetime';

const pct = (used: number, limit: number) => (limit > 0 ? Math.round((used / limit) * 100) : 100);

/**
 * Cuota de archivos y de vídeo (spec §6): una línea con el porcentaje y, si aplica, el aviso en texto (spec §7: 80 %/100 %);
 * las barras se despliegan bajo demanda. El aviso nunca depende del pliegue ni solo del color.
 */
export function QuotaSummary({ courseId }: { courseId: string }) {
  const t = useTranslations('material');
  const { data } = useMaterialQuota(courseId);
  const [open, setOpen] = useState(false);
  const panelId = useId();
  if (!data) return null;
  const filesTone = quotaTone(data.fileBytesUsed, data.fileBytesLimit);
  // Un backend sin la cuota de vídeo (o respuestas antiguas) solo muestra la de archivos.
  const videoUsed = typeof data.videoBytesUsed === 'number' ? data.videoBytesUsed : null;
  const videoLimit = typeof data.videoBytesLimit === 'number' ? data.videoBytesLimit : null;
  const hasVideo = videoUsed !== null && videoLimit !== null;
  const videoTone = hasVideo ? quotaTone(videoUsed, videoLimit) : 'ok';
  const files = pct(data.fileBytesUsed, data.fileBytesLimit);
  const warnings = [
    filesTone !== 'ok' ? { tone: filesTone, text: t(filesTone === 'danger' ? 'quotaFull' : 'quotaWarning') } : null,
    videoTone !== 'ok' ? { tone: videoTone, text: t(videoTone === 'danger' ? 'videoQuotaFull' : 'videoQuotaWarning') } : null,
  ].filter((w): w is { tone: 'warning' | 'danger'; text: string } => w !== null);
  return (
    <div className="grid gap-3">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2">
        <button type="button" aria-expanded={open} aria-controls={open ? panelId : undefined} onClick={() => setOpen((o) => !o)}
          className="inline-flex h-control items-center gap-2 rounded-md text-sm text-fg-muted hover:text-fg-primary focus-visible:focus-ring">
          <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon shrink-0 transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
          {hasVideo ? t('quotaSummaryBoth', { files, video: pct(videoUsed, videoLimit) }) : t('quotaSummaryFiles', { files })}
        </button>
        {warnings.map((w) => {
          const Icon = w.tone === 'danger' ? OctagonAlert : AlertTriangle;
          return (
            <p key={w.text} className={cn('flex items-center gap-2 text-xs font-medium', w.tone === 'danger' ? 'text-status-danger-fg' : 'text-status-warning-fg')}>
              <Icon aria-hidden strokeWidth={1.75} className="size-icon-sm shrink-0" />{w.text}
            </p>
          );
        })}
      </div>
      {open ? (
        <div id={panelId} className="grid gap-6 sm:grid-cols-2">
          {/* El aviso en texto ya está en la línea resumen: se oculta el de la barra para no duplicarlo. */}
          <QuotaBar label={t('quotaLabel')} value={data.fileBytesUsed} max={data.fileBytesLimit}
            valueText={t('quotaValue', { used: formatBytes(data.fileBytesUsed), limit: formatBytes(data.fileBytesLimit) })}
            statusText={filesTone === 'danger' ? t('quotaFull') : t('quotaWarning')} className="[&>p]:hidden" />
          {hasVideo ? (
            <QuotaBar label={t('videoQuotaLabel')} value={videoUsed} max={videoLimit}
              valueText={t('quotaValue', { used: formatBytes(videoUsed), limit: formatBytes(videoLimit) })}
              statusText={videoTone === 'danger' ? t('videoQuotaFull') : t('videoQuotaWarning')} className="[&>p]:hidden" />
          ) : null}
        </div>
      ) : null}
    </div>
  );
}
```

- [ ] **Step 5: Crear `reveal.tsx`**

```tsx
import type { ReactNode } from 'react';

/**
 * Subir/Bajar solo con hover o foco dentro en dispositivos con puntero; siempre visibles en táctil.
 * Siguen en el DOM y en el orden de tabulación (WCAG 2.5.7: alternativa de un clic al arrastre).
 * El ancestro debe llevar la clase `group`.
 */
export function Reveal({ children }: { children: ReactNode }) {
  return (
    <span className="inline-flex items-center [@media(hover:hover)]:[&:not(:focus-within)]:opacity-0 [@media(hover:hover)]:group-hover:opacity-100">
      {children}
    </span>
  );
}
```

- [ ] **Step 6: Actualizar tests existentes en `content-items.test.tsx`.**
  - `'warns when the quota is almost full…'` y `'shows no quota warning while there is plenty of space'`: antes de buscar el meter, `await userEvent.click(await screen.findByRole('button', { name: /^Espacio usado/ }));`.
  - `'shows the full-quota message…'` no cambia (el texto está en el resumen).
  - Ejecutar `pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/"` y arreglar solo lo que dependa del plegado de cuotas.

- [ ] **Step 7: Run all content tests; Expected PASS.** (`Reveal` aún sin uso.)

- [ ] **Step 8: Commit**

```bash
git add -A frontend
git commit -m "feat(editor): resumen plegable de cuotas"
```

---

### Task 3: `SectionPanel` plegable + `ContentEditor` con barra superior

**Files:**
- Modify: `content/section-panel.tsx`, `content/content-editor.tsx`
- Test: create `content/section-panel.test.tsx`; extend `content/content-editor.test.tsx`

**Interfaces:**
- Consumes: `useCollapsedSections` (Task 1), mensajes y `Reveal` (Task 2).
- Produces: `SectionPanelProps` gana `open: boolean`, `onOpenChange: (open: boolean) => void`; `ContentEditor` gana `trailing?: ReactNode` (Task 5 lo usa).

- [ ] **Step 1: Write failing tests** (`section-panel.test.tsx`)

```tsx
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { SectionPanel } from './section-panel';

const item = (id: string, status: 'DRAFT' | 'PUBLISHED'): MaterialItemDto => ({
  id, sectionId: 's1', kind: 'LINK', title: id, position: 0, status, publishAt: null, visibleToStudents: status === 'PUBLISHED',
  file: null, link: { url: 'https://example.org' }, video: null,
});
const section: MaterialSectionDto = {
  id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  items: [item('a', 'PUBLISHED'), item('b', 'DRAFT'), item('c', 'DRAFT')],
};

function ui(open: boolean, onOpenChange = vi.fn()) {
  return render(
    <SectionPanel section={section} handle={null} actions={{} as never} onError={() => {}} open={open} onOpenChange={onOpenChange}>
      <p>contenido</p>
    </SectionPanel>,
  );
}

describe('SectionPanel', () => {
  it('summarises items and drafts in text', () => {
    ui(true);
    expect(screen.getByText(/3 elementos/)).toBeInTheDocument();
    expect(screen.getByText(/2 en borrador/)).toBeInTheDocument();
  });

  it('exposes the toggle state and notifies changes', async () => {
    const onOpenChange = vi.fn();
    ui(true, onOpenChange);
    const toggle = screen.getByRole('button', { name: 'Mostrar u ocultar «Unidad 1»' });
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    await userEvent.click(toggle);
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  it('makes the content inert when collapsed', () => {
    ui(false);
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar «Unidad 1»' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText('contenido').closest('[inert]')).not.toBeNull();
  });
});
```

- [ ] **Step 2: Run → FAIL.**

- [ ] **Step 3: Implement `section-panel.tsx`.** Cambios:
  - Props: añadir `open: boolean; onOpenChange: (open: boolean) => void;`.
  - Imports: `ChevronDown`, `useId`, `cn` (`@/lib/utils/cn`), `Reveal` (`./reveal`). `const panelId = useId();`
  - Raíz: `<Card padding="none" className="group">`.
  - Cabecera: `px-4 py-3`, `gap-3`; primer hijo, antes del asa:

```tsx
<button type="button" aria-expanded={open} aria-controls={panelId} aria-label={t('sectionToggle', { title: section.title })}
  onClick={() => onOpenChange(!open)}
  className="inline-flex size-8 shrink-0 items-center justify-center rounded-md text-fg-muted hover:bg-fill-subtle focus-visible:focus-ring">
  <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
</button>
```
  - Tras el `h3` y antes de `StatusBadge`, el resumen en texto:

```tsx
<span className="hidden shrink-0 text-xs text-fg-muted sm:inline">
  {t('sectionSummary', { items: section.items.length })}{draftItems > 0 ? ` · ${t('sectionDrafts', { count: draftItems })}` : ''}
</span>
```
  - `{moveButtons}` → `<Reveal>{moveButtons}</Reveal>` (solo si hay `moveButtons`).
  - Contenido (sustituye a `<div className="px-5 py-4">{children}</div>`):

```tsx
<div id={panelId} role="region" aria-label={section.title} inert={!open}
  className={cn('grid transition-[grid-template-rows] duration-200 ease-out motion-reduce:transition-none', open ? 'grid-rows-[1fr]' : 'grid-rows-[0fr]')}>
  <div className="min-h-0 overflow-hidden"><div className="px-3 py-2">{children}</div></div>
</div>
```

- [ ] **Step 4: `content-editor.tsx`.**
  - Imports: `type ReactNode`, `useCollapsedSections` (`@/lib/material/collapsed-sections`).
  - Firma: `{ courseId, trailing }: { courseId: string; trailing?: ReactNode }`.
  - Tras `useCourseMaterial`: `const fold = useCollapsedSections(courseId, data?.sections.map((s) => s.id) ?? []);` (antes de cualquier `return`).
  - Helper de barra:

```tsx
const bar = (left?: ReactNode) => (
  <div className="flex flex-wrap items-center justify-between gap-3">
    <div className="flex min-w-0 flex-wrap items-center gap-3">{left}</div>
    {trailing ? <div className="flex items-center gap-3">{trailing}</div> : null}
  </div>
);
```
  - Estados carga / error / vacío: envolver el contenido actual en `<div className="grid gap-5">{bar()}…</div>` (el interruptor debe verse en todos).
  - Con datos: `gap-7` → `gap-4`; primero `bar(<>…</>)` con

```tsx
<span className="text-sm text-fg-muted">{t('editorSummary', { sections: data.sections.length, items: data.sections.reduce((n, s) => n + s.items.length, 0) })}</span>
<Button variant="ghost" size="sm" onClick={() => fold.setAll(!fold.allOpen)}>{fold.allOpen ? t('collapseAll') : t('expandAll')}</Button>
```
    luego `QuotaSummary` (solo `canEdit`), el aviso `isError`, la lista (`className="gap-3"`), y en `SectionPanel`: `open={fold.isOpen(section.id)} onOpenChange={() => fold.toggle(section.id)}`.

- [ ] **Step 5: Tests en `content-editor.test.tsx`** (nuevo `describe`; reutiliza `mockApi`, `section`, `render`):

```tsx
describe('ContentEditor — plegado', () => {
  beforeEach(() => { vi.restoreAllMocks(); window.localStorage.clear(); });

  it('collapses all, expands all and remembers the fold', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [section('s1', 'Unidad 1', 0), section('s2', 'Unidad 2', 1)] }, []);
    const view = render(<ContentEditor courseId="c1" />);
    expect(await screen.findByText('2 secciones · 0 elementos')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Plegar todo' }));
    for (const name of ['Mostrar u ocultar «Unidad 1»', 'Mostrar u ocultar «Unidad 2»']) {
      expect(screen.getByRole('button', { name })).toHaveAttribute('aria-expanded', 'false');
    }
    view.unmount();
    render(<ContentEditor courseId="c1" />);
    expect(await screen.findByRole('button', { name: 'Mostrar u ocultar «Unidad 1»' })).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(screen.getByRole('button', { name: 'Desplegar todo' }));
    expect(screen.getByRole('button', { name: 'Mostrar u ocultar «Unidad 1»' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('renders the trailing control in every state', async () => {
    mockApi({ courseId: 'c1', canEdit: true, sections: [] }, []);
    render(<ContentEditor courseId="c1" trailing={<span>extra</span>} />);
    expect(await screen.findByText('extra')).toBeInTheDocument();
    expect(screen.getByText('Este curso aún no tiene contenido')).toBeInTheDocument();
  });
});
```

- [ ] **Step 6: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/content/"` → PASS (corregir regresiones: nombres accesibles de regiones, `Sin elementos`, etc.).

- [ ] **Step 7: Commit** `git add -A frontend && git commit -m "feat(editor): secciones plegables y barra superior"`

---

### Task 4: `ItemRow` compacta con miniatura

**Files:**
- Modify: `content/item-row.tsx`
- Test: extend `content/content-items.test.tsx`

**Interfaces:**
- Consumes: `ItemThumb` (`({ item, className })`, de A), `Reveal` (Task 2).

- [ ] **Step 1: Failing test** (añadir a `content-items.test.tsx`):

```tsx
it('shows a compact row: thumbnail, kind text for screen readers and one status badge', async () => {
  mockApi([]);
  render(<ContentEditor courseId="c1" />);
  const row = (await screen.findByText('Bibliografía')).closest('[data-item-id]') as HTMLElement;
  expect(row).not.toBeNull();
  expect(row.querySelector('.sr-only')).not.toBeNull();
  expect(within(row).getAllByText('Borrador')).toHaveLength(1);
  expect(row.querySelector('.aspect-video')).not.toBeNull();
});
```

- [ ] **Step 2: Run → FAIL** (no hay `.aspect-video`).

- [ ] **Step 3: Implement** en `item-row.tsx`:
  - Quitar `KindIcon` del import de `./item-meta` (conservar `forumHref`, `itemMeta`); añadir `import { ItemThumb } from './item-thumb';` y `import { Reveal } from './reveal';`.
  - Sustituir `<KindIcon kind={item.kind} />` por `<ItemThumb item={item} className="w-16" />`.
  - Raíz: `className="group grid gap-2 rounded-lg px-2 py-2 transition-colors duration-150 hover:bg-fill-subtle"`; fila principal `gap-3`.
  - Sustituir el `<span className="truncate text-xs text-fg-muted">{itemMeta(item)}</span>` por:

```tsx
<span className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 text-xs text-fg-muted">
  <span className="sr-only">{t(`kind${item.kind}`)}. </span>
  <span className="truncate">{itemMeta(item)}</span>
  {!readOnly && interrupted ? <Badge tone="warning" size="sm">{t('videoInterrupted')}</Badge> : !readOnly && hosted && !upload ? <VideoStatusBadge status={hosted.status} /> : null}
  {!readOnly && item.publishWhenReady && hosted?.status !== 'FAILED' ? <Badge tone="accent" size="sm">{t('publishWhenReadyBadge')}</Badge> : null}
  {!readOnly && hiddenBySection ? <Badge tone="warning" size="sm">{t('hiddenBySection')}</Badge> : null}
</span>
```
  - En el bloque `!readOnly` de la derecha **quitar** esos tres badges (la línea `{interrupted ? … }`, `{item.publishWhenReady && …}`, `{hiddenBySection ? … }`); conservar `StatusBadge` (estado primario), `{moveButtons ? <Reveal>{moveButtons}</Reveal> : null}`, el menú y el botón «Ir al foro» (no engorda la fila).
  - **No** tocar `rememberNeighbour`, `focusRow`, `afterDialog` ni `data-item-id`.

- [ ] **Step 4: Run** todos los tests de `content/` → PASS (revisar los de foco al eliminar/mover, subidas y vídeo).

- [ ] **Step 5: Commit** `git add -A frontend && git commit -m "feat(editor): fila de ítem compacta con miniatura"`

---

### Task 5: `ContentTab` entrega el interruptor al editor + cierre

**Files:**
- Modify: `content/content-tab.tsx`
- Test: extend `content/content-tab.test.tsx`
- Create: `memory/decisions/0054-editor-docente-compacto.md`; modify `memory/context/estado-actual.md`, `memory/tasks/backlog.md`
- Check: `frontend/e2e/**`

**Interfaces:**
- Consumes: `ContentEditor` con `trailing` (Task 3).

- [ ] **Step 1: Failing test** (`content-tab.test.tsx`, junto a los del editor):

```tsx
it('keeps a single preview switch, in the editor toolbar, for empty courses too', async () => {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    if (String(input).endsWith('/quota')) return Response.json({ fileBytesUsed: 0, fileBytesLimit: 10, maxFileBytes: 5 });
    return Response.json(material);
  });
  render(<ContentTab courseId="c1" canEdit />);
  expect(await screen.findByText('Este curso aún no tiene contenido')).toBeInTheDocument();
  expect(screen.getAllByRole('switch', { name: 'Ver como estudiante' })).toHaveLength(1);
});
```
(Con el código actual pasa; sirve de regresión del movimiento.)

- [ ] **Step 2: Implement `content-tab.tsx`** (rama del editor, sustituye al `return` final):

```tsx
const previewSwitch = <Switch id="material-preview" checked={preview} onCheckedChange={setPreview} label={t('previewAsStudent')} />;
const switchRow = <div className="flex justify-end">{previewSwitch}</div>;
return (
  <div className="grid gap-5">
    {heading}
    {resolving ? (
      <>
        {switchRow}
        <div role="status" aria-label={tCommon('loading')} aria-busy="true" className="grid gap-5"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
      </>
    ) : preview ? (
      <>
        {switchRow}
        <LazyCourseHome courseId={courseId} preview />
      </>
    ) : <LazyContentEditor courseId={courseId} trailing={previewSwitch} />}
  </div>
);
```

- [ ] **Step 3: Run** `pnpm vitest run "src/app/tenant/(app)/courses/[id]/"` y luego `pnpm vitest run` completo → PASS; `pnpm typecheck` y `pnpm lint` limpios.

- [ ] **Step 4: Bundle.** `pnpm build` → «Presupuesto OK», máximo ≤ 300 KB.

- [ ] **Step 5: E2E selectors.** `grep -rn "meter\|Ver como estudiante\|Espacio de archivos" frontend/e2e` y ajustar lo que dependa de las barras de cuota siempre visibles.

- [ ] **Step 6: Memoria.** ADR 0054 (decisiones de la tabla del spec; límite de arrastre a secciones plegadas; `Reveal`), bullet en `estado-actual.md` (campo `actualizado`) y marcar E hecho en `backlog.md`; wikilinks `[[0053-aula-del-estudiante-ruta-propia]]`.

- [ ] **Step 7: Commit**

```bash
git add -A frontend memory
git commit -m "feat(editor): interruptor de vista previa en la barra del editor"
git commit --allow-empty -m "docs(memoria): editor del docente compacto (E)" || true
```
