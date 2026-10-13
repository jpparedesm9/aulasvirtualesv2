# Aula del estudiante (subproyecto A) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Dar al estudiante un aula a pantalla completa (`/courses/{id}/learn`) con contenido a la izquierda e índice con miniaturas, duración y progreso a la derecha, un botón «Continuar» y una portada en la pestaña Contenido.

**Architecture:** Solo frontend. Se extrae el cuerpo del visor (`ItemBody`) a `ItemContent` y se construyen `ItemThumb`, `OutlinePanel`, `ClassroomView` y `CourseHome` sobre datos que ya existen (`useCourseMaterial('student')`, `useCourseProgress`, `thumbnailUrl`, `durationSeconds`). La lógica de «Continuar», estado y enlaces vive en `lib/material/classroom.ts` (funciones puras). El marco autenticado omite el shell (sidebar y barra) en las rutas `/courses/{id}/learn`.

**Tech Stack:** Next.js 15 (App Router) / React 19 / TanStack Query / Tailwind / next-intl / Vitest + Testing Library.

**Spec:** `docs/superpowers/specs/2026-10-13-aula-del-estudiante-design.md`

## Global Constraints

- Sin cambios de backend, de esquema ni de CSP; sin dependencias nuevas ni scripts externos.
- Ruta `/courses/{id}/learn?item=<id>&t=<s>[&preview=1]`; `?item` desconocido o no visible ⇒ se abre el «Continuar»; `t` inválido ⇒ se ignora.
- Estudiante con `?item=` en la ficha del curso ⇒ redirección en servidor a `/courses/{id}/learn?item=…&t=…`; quien edita conserva su comportamiento.
- Miniatura: `thumbnailUrl` solo si es `https:`; si falta o falla la carga, marcador con icono del tipo y duración; `alt=""` (decorativa); `loading="lazy"`.
- Estado de ítem: hecho / en curso (`position > 0`, sin completar) / pendiente; con `tracked=false` todo es pendiente.
- «Continuar»: primer ítem en curso en orden de lectura; si no, el primero pendiente; si todo está completo, el primero. Sin progreso ⇒ el primero.
- El progreso nunca bloquea: un fallo del GET de progreso deja el aula sin checks ni barra.
- Accesibilidad: landmarks `header`/`main`/`nav`, `aria-current="true"` en el ítem actual, estado en texto (no solo icono), foco al título al cambiar de ítem, teclado completo, `prefers-reduced-motion`.
- Presupuesto de bundle por ruta ≤ 300 KB gzip (`pnpm build` imprime «Presupuesto OK»).
- Texto de interfaz en `frontend/messages/{es,en}.json` (claves en sync).
- Cada commit termina con `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`.
- Node 24 obligatorio: anteponer `$HOME/.nvm/versions/node/v24.14.0/bin` al PATH; comandos desde `frontend/`.

## Deviations from the spec (decided in this plan)

- **Sin pestañas «Resumen/Comentarios»:** el panel de comentarios de vídeo ya vive dentro de `VideoPlayer` (bajo el vídeo S3) y no se puede separar sin refactorizarlo. El aula muestra bajo el contenido un bloque «Resumen» (sección y su resumen). Las pestañas pueden venir después.
- **El visor antiguo se elimina:** `MaterialViewer` e `ItemViewer` quedan sin usos tras A; sus pruebas se migran a `ItemContent`/`ClassroomView` (Task 6) y se borran los archivos.

## Review Focus

- Enlace antiguo `/courses/{id}?item=X&t=90` de un estudiante: debe llegar al aula en el ítem X (Task 6).
- Curso sin ítems publicados o con progreso fallido: estado vacío / aula sin checks, nunca pantalla en blanco (Task 5).
- Docente en «Ver como estudiante»: el aula muestra el banner de vista previa y no envía latidos (Task 5).
- Ítem actual desaparece del material (despublicado): cae al «Continuar», no a un panel vacío (Task 5).
- Miniatura rota (404 del CDN): marcador, sin icono de imagen rota (Task 2).

---

## File Structure

| Archivo | Responsabilidad |
|---|---|
| `frontend/src/lib/material/classroom.ts` | `itemState`, `continueTarget`, `learnHref`, `classroomRedirect` (puras) |
| `…/content/item-thumb.tsx` | miniatura o marcador |
| `…/content/outline-panel.tsx` | índice plegable con estados |
| `…/content/item-content.tsx` | cuerpo del ítem (extraído de `item-viewer.tsx`) |
| `…/content/classroom-view.tsx` | aula (cabecera, contenido, índice, panel móvil) |
| `…/content/course-home.tsx` | portada de Contenido (progreso, Continuar, lista) |
| `…/learn/page.tsx` | ruta del aula (servidor) |
| `frontend/src/components/app/tenant-shell.tsx` | modo foco (sin shell) en `/courses/{id}/learn` |
| `…/[id]/page.tsx`, `content/content-tab.tsx`, `content/lazy.tsx` | redirección y portada |

`…` = `frontend/src/app/tenant/(app)/courses/[id]`.

---

### Task 1: Lógica pura del aula

**Files:**
- Create: `frontend/src/lib/material/classroom.ts`
- Test: `frontend/src/lib/material/classroom.test.ts`

**Interfaces:**
- Consumes: `FlatItem`, `flattenItems` (`lib/material/outline.ts`); `CourseProgress` (`lib/progress/types.ts`).
- Produces:
  - `type ItemState = 'done' | 'inProgress' | 'pending'`
  - `itemState(itemId: string, progress: CourseProgress | undefined): ItemState`
  - `continueTarget(flat: readonly FlatItem[], progress: CourseProgress | undefined): FlatItem | undefined`
  - `learnHref(courseId: string, opts?: { item?: string | null; t?: string | null; preview?: boolean }): string`
  - `classroomRedirect(courseId: string, search: { item?: string; t?: string }, canEdit: boolean): string | null`

- [ ] **Step 1: Write the failing test**

```ts
import { describe, expect, it } from 'vitest';
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { CourseProgress } from '@/lib/progress/types';
import { flattenItems } from './outline';
import { classroomRedirect, continueTarget, itemState, learnHref } from './classroom';

const item = (id: string): MaterialItemDto => ({ id, sectionId: 's1', kind: 'LINK', title: id, position: 0, status: 'PUBLISHED', publishAt: null,
  visibleToStudents: true, file: null, link: { url: 'https://example.org' }, video: null });
const section: MaterialSectionDto = { id: 's1', title: 'S', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [item('a'), item('b'), item('c')] };
const flat = flattenItems([section]);
const progress = (items: Array<{ itemId: string; completed: boolean; position: number }>, tracked = true): CourseProgress =>
  ({ tracked, course: { done: 0, total: 3, percent: 0 }, sections: [], items });

describe('itemState', () => {
  it('distingue hecho, en curso y pendiente', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 42 }]);
    expect(itemState('a', p)).toBe('done');
    expect(itemState('b', p)).toBe('inProgress');
    expect(itemState('c', p)).toBe('pending');
  });
  it('sin progreso o sin seguimiento todo es pendiente', () => {
    expect(itemState('a', undefined)).toBe('pending');
    expect(itemState('a', progress([{ itemId: 'a', completed: true, position: 0 }], false))).toBe('pending');
  });
});

describe('continueTarget', () => {
  it('prefiere el primer ítem en curso', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }, { itemId: 'c', completed: false, position: 10 }]);
    expect(continueTarget(flat, p)?.item.id).toBe('c');
  });
  it('si no hay en curso, el primer pendiente', () => {
    const p = progress([{ itemId: 'a', completed: true, position: 0 }]);
    expect(continueTarget(flat, p)?.item.id).toBe('b');
  });
  it('con todo completo vuelve al primero', () => {
    const p = progress(['a', 'b', 'c'].map((id) => ({ itemId: id, completed: true, position: 0 })));
    expect(continueTarget(flat, p)?.item.id).toBe('a');
  });
  it('sin progreso o sin seguimiento, el primero; sin ítems, undefined', () => {
    expect(continueTarget(flat, undefined)?.item.id).toBe('a');
    expect(continueTarget(flat, progress([], false))?.item.id).toBe('a');
    expect(continueTarget([], undefined)).toBeUndefined();
  });
});

describe('learnHref', () => {
  it('codifica el curso y añade solo lo presente', () => {
    expect(learnHref('c 1')).toBe('/courses/c%201/learn');
    expect(learnHref('c1', { item: 'i1', t: '90' })).toBe('/courses/c1/learn?item=i1&t=90');
    expect(learnHref('c1', { item: 'i1', preview: true })).toBe('/courses/c1/learn?item=i1&preview=1');
  });
});

describe('classroomRedirect', () => {
  it('manda al aula al estudiante con ?item', () => {
    expect(classroomRedirect('c1', { item: 'i1', t: '90' }, false)).toBe('/courses/c1/learn?item=i1&t=90');
  });
  it('no redirige a quien edita ni sin ?item', () => {
    expect(classroomRedirect('c1', { item: 'i1' }, true)).toBeNull();
    expect(classroomRedirect('c1', {}, false)).toBeNull();
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && export PATH=$HOME/.nvm/versions/node/v24.14.0/bin:$PATH && pnpm exec vitest run src/lib/material/classroom.test.ts`
Expected: FAIL (`Cannot find module './classroom'`).

- [ ] **Step 3: Write minimal implementation**

```ts
import type { CourseProgress } from '@/lib/progress/types';
import type { FlatItem } from './outline';

export type ItemState = 'done' | 'inProgress' | 'pending';

/** Estado de un ítem para el estudiante; sin seguimiento (docente, sin matrícula) todo es pendiente. */
export function itemState(itemId: string, progress: CourseProgress | undefined): ItemState {
  const p = progress?.tracked ? progress.items.find((i) => i.itemId === itemId) : undefined;
  if (!p) return 'pending';
  if (p.completed) return 'done';
  return p.position > 0 ? 'inProgress' : 'pending';
}

/** Dónde «Continuar»: primer ítem en curso, si no el primer pendiente, si todo está hecho el primero. */
export function continueTarget(flat: readonly FlatItem[], progress: CourseProgress | undefined): FlatItem | undefined {
  if (flat.length === 0) return undefined;
  if (!progress?.tracked) return flat[0];
  return flat.find((f) => itemState(f.item.id, progress) === 'inProgress')
    ?? flat.find((f) => itemState(f.item.id, progress) === 'pending')
    ?? flat[0];
}

export function learnHref(courseId: string, opts: { item?: string | null; t?: string | null; preview?: boolean } = {}): string {
  const q = new URLSearchParams();
  if (opts.item) q.set('item', opts.item);
  if (opts.item && opts.t) q.set('t', opts.t);
  if (opts.preview) q.set('preview', '1');
  const qs = q.toString();
  return `/courses/${encodeURIComponent(courseId)}/learn${qs ? `?${qs}` : ''}`;
}

/** Enlaces antiguos `/courses/{id}?item=…` (p. ej. de una notificación): el estudiante va al aula; quien edita se queda donde estaba. */
export function classroomRedirect(courseId: string, search: { item?: string; t?: string }, canEdit: boolean): string | null {
  if (canEdit || !search.item) return null;
  return learnHref(courseId, { item: search.item, t: search.t });
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd frontend && pnpm exec vitest run src/lib/material/classroom.test.ts && pnpm exec tsc --noEmit`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/lib/material/classroom.ts frontend/src/lib/material/classroom.test.ts
git commit -m "feat(aula): lógica pura de estado, continuar y enlaces del aula"
```

---

### Task 2: `ItemThumb` (miniatura o marcador)

**Files:**
- Create: `frontend/src/app/tenant/(app)/courses/[id]/content/item-thumb.tsx`
- Modify: `frontend/src/app/tenant/(app)/courses/[id]/content/item-meta.tsx` (exportar el mapa de iconos como `KIND_ICONS`)
- Test: `frontend/src/app/tenant/(app)/courses/[id]/content/item-thumb.test.tsx`

**Interfaces:**
- Consumes: `formatDuration`, `KIND_ICONS` (`item-meta.tsx`); `isHttpsUrl` (`@/components/ui/video-frame`).
- Produces: `ItemThumb({ item: MaterialItemDto; className?: string })`.

- [ ] **Step 1: Write the failing test**

```tsx
import type { MaterialItemDto } from '@/lib/api/types';
import { fireEvent, renderWithProviders as render, screen } from '@/test/render';
import { ItemThumb } from './item-thumb';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, link: null, video: null } as const;
const video = (thumbnailUrl: string | null, durationSeconds: number | null): MaterialItemDto => ({ ...base, id: 'v1', kind: 'VIDEO', title: 'Clase',
  video: { videoId: 'mv1', provider: 'BUNNY', externalId: 'x', status: 'READY', durationSeconds, thumbnailUrl, embedUrl: null } });

describe('ItemThumb', () => {
  it('muestra la miniatura https y la duración', () => {
    const { container } = render(<ItemThumb item={video('https://i.ytimg.com/vi/x/hqdefault.jpg', 75)} />);
    const img = container.querySelector('img')!;
    expect(img).toHaveAttribute('src', 'https://i.ytimg.com/vi/x/hqdefault.jpg');
    expect(img).toHaveAttribute('alt', '');
    expect(img).toHaveAttribute('loading', 'lazy');
    expect(screen.getByText('1:15')).toBeInTheDocument();
  });

  it('sin URL usa el marcador con la duración', () => {
    const { container } = render(<ItemThumb item={video(null, 600)} />);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('10:00')).toBeInTheDocument();
  });

  it('una URL no https no se pinta', () => {
    const { container } = render(<ItemThumb item={video('http://insecure.example/x.jpg', null)} />);
    expect(container.querySelector('img')).toBeNull();
  });

  it('si la imagen falla cae al marcador', () => {
    const { container } = render(<ItemThumb item={video('https://i.ytimg.com/vi/x/hqdefault.jpg', 90)} />);
    fireEvent.error(container.querySelector('img')!);
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('1:30')).toBeInTheDocument();
  });

  it('archivos y enlaces solo llevan icono, sin duración', () => {
    const file: MaterialItemDto = { ...base, id: 'f1', kind: 'FILE', title: 'Guía', file: { assetId: 'a', filename: 'g.pdf', contentType: 'application/pdf', sizeBytes: 10 } };
    const { container } = render(<ItemThumb item={file} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('');
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && pnpm exec vitest run item-thumb`
Expected: FAIL (`Cannot find module './item-thumb'`).

- [ ] **Step 3: Write minimal implementation**

En `item-meta.tsx` cambiar `const ICONS = …` por `export const KIND_ICONS = …` y usarlo en `KindIcon` (`const Icon = KIND_ICONS[kind];`).

`item-thumb.tsx`:

```tsx
'use client';
import { useState } from 'react';
import type { MaterialItemDto } from '@/lib/api/types';
import { isHttpsUrl } from '@/components/ui/video-frame';
import { cn } from '@/lib/utils/cn';
import { formatDuration, KIND_ICONS } from './item-meta';

/**
 * Miniatura 16:9 del ítem: la del vídeo (YouTube/Bunny) si es https y carga; si no, un marcador con el icono del tipo.
 * Decorativa (`alt=""`): el título está en la fila. La duración solo aplica a vídeos con duración conocida.
 */
export function ItemThumb({ item, className }: { item: MaterialItemDto; className?: string }) {
  const [failed, setFailed] = useState(false);
  const url = item.video?.thumbnailUrl ?? null;
  const showImage = !!url && !failed && isHttpsUrl(url);
  const Icon = KIND_ICONS[item.kind];
  const duration = item.video?.durationSeconds ? formatDuration(item.video.durationSeconds) : null;
  return (
    <span className={cn('relative inline-flex aspect-video w-24 shrink-0 items-center justify-center overflow-hidden rounded-md bg-fill-subtle text-fg-muted', className)}>
      {showImage
        ? <img src={url} alt="" loading="lazy" onError={() => setFailed(true)} className="size-full object-cover" />
        : <Icon aria-hidden strokeWidth={1.75} className="size-icon" />}
      {duration ? <span className="absolute bottom-0.5 right-0.5 rounded bg-black/70 px-1 text-[0.6875rem] tabular-nums text-white">{duration}</span> : null}
    </span>
  );
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `cd frontend && pnpm exec vitest run item-thumb && pnpm exec tsc --noEmit && pnpm exec eslint "src/app/tenant/(app)/courses/[id]/content/item-thumb.tsx" "src/app/tenant/(app)/courses/[id]/content/item-meta.tsx"`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add frontend/src/app/tenant
git commit -m "feat(aula): miniatura de ítem con marcador y duración"
```

---

### Task 3: `OutlinePanel` (índice)

**Files:**
- Create: `…/content/outline-panel.tsx`
- Modify: `frontend/messages/es.json`, `frontend/messages/en.json` (`material.stateDone`, `stateInProgress`, `statePending`, `sectionProgress`)
- Test: `…/content/outline-panel.test.tsx`

**Interfaces:**
- Consumes: `itemState` (Task 1), `ItemThumb` (Task 2), `itemMeta` (`item-meta.tsx`), `CourseProgress`.
- Produces: `OutlinePanel({ sections: readonly MaterialSectionDto[]; progress?: CourseProgress; currentId?: string | null; onSelect: (itemId: string) => void })`.

- [ ] **Step 1: Write the failing test**

```tsx
import type { MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { CourseProgress } from '@/lib/progress/types';
import { renderWithProviders as render, screen, userEvent, within } from '@/test/render';
import { OutlinePanel } from './outline-panel';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string, sectionId: string): MaterialItemDto => ({ ...base, id, sectionId, kind: 'LINK', title, link: { url: 'https://example.org' } });
const sections: MaterialSectionDto[] = [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Intro', 's1'), link('b', 'Lectura', 's1')] },
  { id: 's2', title: 'Unidad 2', summary: '', position: 1, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('c', 'Práctica', 's2')] },
];
const progress: CourseProgress = { tracked: true, course: { done: 1, total: 3, percent: 33 },
  sections: [{ sectionId: 's1', counts: { done: 1, total: 2, percent: 50 } }, { sectionId: 's2', counts: { done: 0, total: 1, percent: 0 } }],
  items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 30 }] };

describe('OutlinePanel', () => {
  it('abre la sección del ítem actual y marca aria-current', () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="c" onSelect={() => {}} />);
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('button', { name: /Unidad 1/ })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByRole('button', { name: /Práctica/ })).toHaveAttribute('aria-current', 'true');
  });

  it('muestra hechos/total por sección y el estado en texto', () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    expect(screen.getByText('1/2')).toBeInTheDocument();
    const list = screen.getByRole('list', { name: /Unidad 1/ });
    expect(within(list).getByText('Completado')).toBeInTheDocument();
    expect(within(list).getByText('En curso')).toBeInTheDocument();
  });

  it('seleccionar un ítem llama a onSelect con su id', async () => {
    const onSelect = vi.fn();
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={onSelect} />);
    await userEvent.click(screen.getByRole('button', { name: /Lectura/ }));
    expect(onSelect).toHaveBeenCalledWith('b');
  });

  it('se puede plegar y desplegar una sección', async () => {
    render(<OutlinePanel sections={sections} progress={progress} currentId="a" onSelect={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: /Unidad 2/ }));
    expect(screen.getByRole('button', { name: /Unidad 2/ })).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByRole('button', { name: /Práctica/ })).toBeInTheDocument();
  });

  it('sin progreso no muestra contadores ni estados', () => {
    render(<OutlinePanel sections={sections} currentId="a" onSelect={() => {}} />);
    expect(screen.queryByText('1/2')).toBeNull();
    expect(screen.queryByText('Completado')).toBeNull();
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && pnpm exec vitest run outline-panel`
Expected: FAIL.

- [ ] **Step 3: Write minimal implementation**

`messages` (dentro de `"material"`): es → `"stateDone": "Completado", "stateInProgress": "En curso", "statePending": "Pendiente", "sectionProgress": "{done}/{total}"`; en → `"Completed", "In progress", "Not started", "{done}/{total}"`.

`outline-panel.tsx`:

```tsx
'use client';
import { Check, ChevronDown, CircleDot } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import type { MaterialSectionDto } from '@/lib/api/types';
import { itemState } from '@/lib/material/classroom';
import type { CourseProgress } from '@/lib/progress/types';
import { cn } from '@/lib/utils/cn';
import { itemMeta } from './item-meta';
import { ItemThumb } from './item-thumb';

export interface OutlinePanelProps {
  sections: readonly MaterialSectionDto[];
  progress?: CourseProgress;
  currentId?: string | null;
  onSelect: (itemId: string) => void;
}

/** Índice del curso: secciones plegables (la del ítem actual abierta), filas con miniatura, duración y estado en texto. */
export function OutlinePanel({ sections, progress, currentId, onSelect }: OutlinePanelProps) {
  const t = useTranslations('material');
  const base = useId();
  const [manual, setManual] = useState<Record<string, boolean>>({});
  const defaultOpen = sections.find((s) => s.items.some((i) => i.id === currentId))?.id ?? sections[0]?.id;
  const isOpen = (id: string) => manual[id] ?? id === defaultOpen;
  return (
    <div className="grid gap-3">
      {sections.map((s) => {
        const open = isOpen(s.id);
        const counts = progress?.tracked ? progress.sections.find((x) => x.sectionId === s.id)?.counts : undefined;
        const listId = `${base}-${s.id}`;
        return (
          <section key={s.id}>
            <h3>
              <button type="button" aria-expanded={open} aria-controls={listId} onClick={() => setManual((m) => ({ ...m, [s.id]: !open }))}
                className="flex w-full items-center gap-3 rounded-md px-2 py-2 text-left text-sm font-semibold text-fg-primary focus-visible:focus-ring">
                <ChevronDown aria-hidden strokeWidth={1.75} className={cn('size-icon shrink-0 text-fg-muted transition-transform duration-200 motion-reduce:transition-none', open ? 'rotate-0' : '-rotate-90')} />
                <span className="min-w-0 flex-1 truncate">{s.title}</span>
                {counts ? <span className="shrink-0 text-xs font-normal tabular-nums text-fg-muted">{t('sectionProgress', { done: counts.done, total: counts.total })}</span> : null}
              </button>
            </h3>
            <ul id={listId} aria-label={s.title} hidden={!open} className="grid gap-1">
              {s.items.map((item) => {
                const state = itemState(item.id, progress);
                const current = item.id === currentId;
                return (
                  <li key={item.id}>
                    <button type="button" aria-current={current ? 'true' : undefined} onClick={() => onSelect(item.id)}
                      className={cn('flex w-full items-center gap-3 rounded-lg px-2 py-2 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring', current && 'bg-fill-subtle')}>
                      <ItemThumb item={item} />
                      <span className="grid min-w-0 flex-1 gap-0.5">
                        <span className="truncate text-sm font-medium text-fg-primary">{item.title}</span>
                        <span className="truncate text-xs text-fg-muted">{itemMeta(item)}</span>
                      </span>
                      {progress?.tracked ? (
                        <span className="inline-flex shrink-0 items-center gap-1 text-xs text-fg-muted">
                          {state === 'done' ? <Check aria-hidden strokeWidth={2} className="size-4 text-status-success-fg" /> : state === 'inProgress' ? <CircleDot aria-hidden strokeWidth={2} className="size-4 text-fg-link" /> : null}
                          <span className="sr-only">{t(state === 'done' ? 'stateDone' : state === 'inProgress' ? 'stateInProgress' : 'statePending')}</span>
                        </span>
                      ) : null}
                    </button>
                  </li>
                );
              })}
            </ul>
          </section>
        );
      })}
    </div>
  );
}
```

> El texto de estado queda en `sr-only` (el icono es decorativo); `getByText('Completado')` lo encuentra aunque no sea visible.

- [ ] **Step 4: Run test to verify it passes**

Run: `cd frontend && pnpm exec vitest run outline-panel && pnpm exec tsc --noEmit && pnpm exec eslint "src/app/tenant/(app)/courses/[id]/content/outline-panel.tsx"`
Expected: PASS. Si el selector `getByRole('button', { name: /Unidad 1/ })` colisiona con el `aria-label` del `ul`, ajustar al rol `button` (el `ul` es `list`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(aula): índice plegable con miniaturas y estado de progreso"
```

---

### Task 4: Extraer `ItemContent` del visor

**Files:**
- Create: `…/content/item-content.tsx`
- Modify: `…/content/item-viewer.tsx` (consume `ItemContent`); los tests existentes de `item-viewer*`/`material-viewer*` siguen en verde sin cambios de comportamiento
- Test: `…/content/item-content.test.tsx` (nuevo, mínimo)

**Interfaces:**
- Produces: `ItemContent({ courseId: string; item: MaterialItemDto; initialTime?: number })` (exactamente el `ItemBody` actual, exportado, con `FileBody` y los helpers que usa).

- [ ] **Step 1: Write the failing test**

```tsx
import type { MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen } from '@/test/render';
import { ItemContent } from './item-content';

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;

describe('ItemContent', () => {
  it('un enlace http(s) ofrece abrirlo en otra pestaña', () => {
    const item: MaterialItemDto = { ...base, id: 'l1', kind: 'LINK', title: 'Álgebra', link: { url: 'https://example.org/algebra' } };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.getByRole('link', { name: /Abrir enlace/i })).toHaveAttribute('href', 'https://example.org/algebra');
  });

  it('un enlace con esquema peligroso no se renderiza', () => {
    const item: MaterialItemDto = { ...base, id: 'l2', kind: 'LINK', title: 'X', link: { url: 'javascript:alert(1)' } };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.queryByRole('link')).toBeNull();
  });

  it('una actividad de foro lleva a su espacio', () => {
    const item: MaterialItemDto = { ...base, id: 'fo1', kind: 'FORUM', title: 'Debate', link: null };
    render(<ItemContent courseId="c1" item={item} />);
    expect(screen.getByRole('link')).toHaveAttribute('href', '/courses/c1/community/activities/fo1');
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && pnpm exec vitest run item-content`
Expected: FAIL (`Cannot find module './item-content'`).

- [ ] **Step 3: Implement the extraction**

Mover de `item-viewer.tsx` a `item-content.tsx`, **sin cambiar su comportamiento**: las constantes `YOUTUBE_EMBED_ORIGIN`, `isYouTubeEmbed`, `SIGNED_URL_STALE_MS`, `SIGNED_URL_GC_MS`, `REFETCH_GUARD_MS`, `ICON`, la función `ItemBody` (renombrada y exportada `ItemContent`) y `FileBody` con sus imports. En `item-viewer.tsx` dejar `ItemViewer` importando `ItemContent` y renderizándolo donde estaba `ItemBody`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd frontend && pnpm exec vitest run content && pnpm exec tsc --noEmit && pnpm exec eslint "src/app/tenant/(app)/courses/[id]/content"`
Expected: PASS (los tests existentes del visor y del reproductor no cambian).

- [ ] **Step 5: Commit**

```bash
git add frontend/src
git commit -m "refactor(aula): extraer ItemContent del visor"
```

---

### Task 5: `ClassroomView`, ruta `learn` y modo foco

**Files:**
- Create: `…/content/classroom-view.tsx`, `…/learn/page.tsx`
- Modify: `frontend/src/components/app/tenant-shell.tsx` (modo foco), `frontend/messages/{es,en}.json` (`classroomBack`, `classroomIndex`, `classroomContinue`, `classroomProgress`, `classroomPreview`, `classroomSummary`)
- Test: `…/content/classroom-view.test.tsx`

**Interfaces:**
- Consumes: `useCourseMaterial`, `useCourseProgress`, `flattenItems`, `continueTarget`, `learnHref`, `OutlinePanel`, `ItemContent`, `ProgressBar`, `Sheet`.
- Produces: `ClassroomView({ courseId: string; courseTitle: string })` (lee `item`, `t` y `preview` de `useSearchParams`).

- [ ] **Step 1: Write the failing test**

```tsx
import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent, waitFor } from '@/test/render';
import { ClassroomView } from './classroom-view';

const nav = vi.hoisted(() => ({ query: '' }));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1/learn',
  useSearchParams: () => new URLSearchParams(nav.query),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string, position: number): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, position, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: 'Lo esencial.', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero', 0), link('b', 'Segundo', 1), link('c', 'Tercero', 2)] },
] };
const progress = (over: object = {}) => ({ tracked: true, course: { done: 1, total: 3, percent: 33 },
  sections: [{ sectionId: 's1', counts: { done: 1, total: 3, percent: 33 } }],
  items: [{ itemId: 'a', completed: true, position: 0 }, { itemId: 'b', completed: false, position: 20 }], ...over });

function mockApi(opts: { material?: CourseMaterialDto; progress?: object | 'error' } = {}) {
  const calls: string[] = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input);
    calls.push(`${init?.method ?? 'GET'} ${url}`);
    if (url.includes('/material?view=student')) return Response.json(opts.material ?? material);
    if (url.endsWith('/progress')) return opts.progress === 'error' ? new Response('{}', { status: 500 }) : Response.json(opts.progress ?? progress());
    if (url.includes('/complete')) return Response.json({ itemId: 'x', completed: true, position: 0 });
    return Response.json({});
  });
  return calls;
}

describe('ClassroomView', () => {
  beforeEach(() => { vi.restoreAllMocks(); nav.query = ''; });

  it('abre en el ítem «Continuar» y muestra el progreso del curso', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('progressbar', { name: /Progreso del curso/ })).toHaveAttribute('aria-valuenow', '33');
  });

  it('?item abre ese ítem y uno desconocido cae a «Continuar»', async () => {
    nav.query = 'item=c';
    mockApi();
    const { unmount } = render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    unmount();
    nav.query = 'item=zzz';
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('cambia de ítem con Siguiente/Anterior sin recargar', async () => {
    mockApi();
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    await screen.findByRole('heading', { name: 'Segundo', level: 2 });
    await userEvent.click(screen.getByRole('button', { name: /Siguiente/ }));
    expect(await screen.findByRole('heading', { name: 'Tercero', level: 2 })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Siguiente/ })).toBeDisabled();
    await userEvent.click(screen.getByRole('button', { name: /Anterior/ }));
    expect(await screen.findByRole('heading', { name: 'Segundo', level: 2 })).toBeInTheDocument();
  });

  it('sin contenido publicado muestra el estado vacío', async () => {
    mockApi({ material: { ...material, sections: [] } });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText('Todavía no hay contenido')).toBeInTheDocument();
  });

  it('si falla el progreso el aula funciona sin barra', async () => {
    mockApi({ progress: 'error' });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByRole('heading', { name: 'Primero', level: 2 })).toBeInTheDocument();
    expect(screen.queryByRole('progressbar')).toBeNull();
  });

  it('la vista previa muestra el banner y no registra nada', async () => {
    nav.query = 'preview=1';
    const calls = mockApi({ progress: progress({ tracked: false, items: [] }) });
    render(<ClassroomView courseId="c1" courseTitle="Curso Inicial" />);
    expect(await screen.findByText(/Vista previa/)).toBeInTheDocument();
    await waitFor(() => expect(calls.some((c) => c.includes('/material?view=student'))).toBe(true));
    expect(calls.filter((c) => c.startsWith('PUT') || c.includes('/complete'))).toEqual([]);
  });
});
```

- [ ] **Step 2: Run test to verify it fails**

Run: `cd frontend && pnpm exec vitest run classroom-view`
Expected: FAIL (`Cannot find module './classroom-view'`).

- [ ] **Step 3: Implement**

`classroom-view.tsx`:

```tsx
'use client';
import { ChevronLeft, ChevronRight, ListVideo } from 'lucide-react';
import { useSearchParams } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, EmptyState, Link, ProgressBar, Sheet, SheetContent, SheetTrigger, Skeleton } from '@/components/ui';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { useCourseProgress } from '@/lib/progress/hooks';
import { parseSecond } from '@/lib/video-comments/time';
import { ItemContent } from './item-content';
import { itemMeta } from './item-meta';
import { OutlinePanel } from './outline-panel';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Aula del estudiante: cabecera mínima, contenido a la izquierda e índice a la derecha (panel inferior en móvil). */
export function ClassroomView({ courseId, courseTitle }: { courseId: string; courseTitle: string }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const params = useSearchParams();
  const preview = params.get('preview') === '1';
  const linkedItem = params.get('item');
  const linkedTime = parseSecond(params.get('t')) ?? undefined;
  const material = useCourseMaterial(courseId, 'student');
  const progress = useCourseProgress(courseId).data;
  const flat = useMemo(() => (material.data ? flattenItems(material.data.sections) : []), [material.data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const [chosen, setChosen] = useState<string | null>(null);
  const [indexOpen, setIndexOpen] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);

  const linkedValid = linkedItem !== null && flat.some((f) => f.item.id === linkedItem);
  const shownId = chosen && flat.some((f) => f.item.id === chosen) ? chosen : linkedValid ? linkedItem : (target?.item.id ?? null);
  const index = flat.findIndex((f) => f.item.id === shownId);
  const entry = index >= 0 ? flat[index]! : undefined;

  const select = (id: string) => {
    setChosen(id);
    setIndexOpen(false);
    window.history.replaceState(null, '', learnHref(courseId, { item: id, preview }));
  };
  useEffect(() => { heading.current?.focus(); }, [entry?.item.id]);

  if (material.isPending) return <div className="grid gap-5 p-6" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="aspect-video w-full" /></div>;
  if (!material.data) {
    return <div className="p-6"><Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void material.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert></div>;
  }

  const outline = <OutlinePanel sections={material.data.sections} progress={progress} currentId={entry?.item.id ?? null} onSelect={select} />;
  return (
    <div className="flex min-h-dvh flex-col bg-bg-app">
      <header className="flex flex-wrap items-center gap-4 border-b border-border-subtle bg-bg-surface px-4 py-3 sm:px-6">
        <Link href={`/courses/${encodeURIComponent(courseId)}`} className="inline-flex items-center gap-2 text-sm text-fg-link hover:underline focus-visible:focus-ring">
          <ChevronLeft {...ICON} className="size-icon" />{t('classroomBack')}
        </Link>
        <h1 className="min-w-0 flex-1 truncate text-base font-semibold tracking-tight text-fg-primary">{courseTitle}</h1>
        {progress?.tracked ? <ProgressBar className="hidden w-48 sm:flex" value={progress.course.percent} label={t('classroomProgress')} showValue /> : null}
        {target && entry?.item.id !== target.item.id ? <Button size="sm" onClick={() => select(target.item.id)}>{t('classroomContinue')}</Button> : null}
      </header>
      {preview ? <p role="status" className="bg-bg-warning px-4 py-2 text-sm text-fg-primary sm:px-6">{t('classroomPreview')}</p> : null}
      {flat.length === 0 || !entry ? (
        <div className="p-6"><EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} /></div>
      ) : (
        <div className="grid min-h-0 flex-1 lg:grid-cols-[minmax(0,2fr)_minmax(18rem,1fr)]">
          <main id="main" tabIndex={-1} className="grid min-w-0 content-start gap-6 p-4 pb-24 outline-none sm:p-6 lg:pb-6">
            <article key={entry.item.id} aria-labelledby="classroom-title" className="grid gap-6">
              <header className="grid gap-1">
                <p className="ds-overline">{entry.section.title}</p>
                <h2 id="classroom-title" ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg-primary focus:outline-none">{entry.item.title}</h2>
                <p className="text-sm text-fg-muted">{itemMeta(entry.item)}</p>
              </header>
              <ItemContent courseId={courseId} item={entry.item} initialTime={entry.item.id === linkedItem ? linkedTime : undefined} />
              {entry.section.summary ? (
                <section aria-label={t('classroomSummary')} className="grid gap-1 border-t border-border-subtle pt-4">
                  <h3 className="text-sm font-semibold text-fg-primary">{entry.section.title}</h3>
                  <p className="whitespace-pre-line text-sm text-fg-muted">{entry.section.summary}</p>
                </section>
              ) : null}
              <nav aria-label={t('viewerNav')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-4">
                <Button variant="secondary" onClick={() => select(flat[index - 1]!.item.id)} disabled={index <= 0} leading={<ChevronLeft {...ICON} />}>{tc('previous')}</Button>
                <span className="text-sm tabular-nums text-fg-muted">{t('viewerPosition', { position: index + 1, total: flat.length })}</span>
                <Button variant="secondary" onClick={() => select(flat[index + 1]!.item.id)} disabled={index >= flat.length - 1} trailing={<ChevronRight {...ICON} />}>{tc('next')}</Button>
              </nav>
            </article>
          </main>
          <nav aria-label={t('classroomIndex')} className="hidden border-l border-border-subtle bg-bg-surface p-4 lg:block lg:max-h-[calc(100dvh-3.5rem)] lg:overflow-y-auto">{outline}</nav>
          <div className="fixed inset-x-0 bottom-0 border-t border-border-subtle bg-bg-surface p-3 lg:hidden">
            <Sheet open={indexOpen} onOpenChange={setIndexOpen}>
              <SheetTrigger asChild><Button variant="secondary" className="w-full" leading={<ListVideo {...ICON} />}>{t('classroomIndex')}</Button></SheetTrigger>
              <SheetContent side="bottom" title={t('classroomIndex')} closeLabel={tc('close')}><div className="p-4">{outline}</div></SheetContent>
            </Sheet>
          </div>
        </div>
      )}
    </div>
  );
}
```

> `tc('previous')`, `tc('next')` y `t('viewerNav')` ya existen (los usa `ItemViewer`). Verificar `tc('close')`; si no existe en `common`, usar la clave de cierre que use el `Sheet` del shell (`closeMenu`) o añadir `common.close` (es «Cerrar» / en «Close»).

`learn/page.tsx`:

```tsx
import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, MyCourse } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { ClassroomView } from '../content/classroom-view';

export default async function LearnPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/learn`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const [caps, mine] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que la pestaña Contenido de la ficha: quien no ve contenido vuelve a la ficha.
  if (!caps.canUpdate && roles.length === 0) redirect(`/courses/${enc}`);
  return <ClassroomView courseId={course.id} courseTitle={course.fullName} />;
}
```

`tenant-shell.tsx` (modo foco): tras `useLocaleSeed(initialLocale, me.id);` y antes de construir `nav`, añadir

```tsx
  // Aula del estudiante: pantalla completa, sin sidebar ni barra superior (conserva sesión, idioma y avisos).
  if (/^\/courses\/[^/]+\/learn(\/|$)/.test(pathname)) return <>{children}</>;
```

Textos (es / en): `classroomBack` «Volver al curso» / «Back to course»; `classroomIndex` «Contenido del curso» / «Course content»; `classroomContinue` «Continuar» / «Continue»; `classroomProgress` «Progreso del curso» / «Course progress»; `classroomPreview` «Vista previa: así lo ve un estudiante. No se registra progreso.» / «Preview: this is what students see. Progress is not recorded.»; `classroomSummary` «Resumen de la sección» / «Section summary».

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd frontend && pnpm exec vitest run classroom-view && pnpm exec tsc --noEmit && pnpm exec eslint "src/app/tenant/(app)/courses/[id]" src/components/app/tenant-shell.tsx`
Expected: PASS. Los tests existentes de `tenant-shell` no deben romperse (la condición solo aplica a `/courses/{id}/learn`).

- [ ] **Step 5: Commit**

```bash
git add frontend/src frontend/messages
git commit -m "feat(aula): aula del estudiante a pantalla completa con índice lateral"
```

---

### Task 6: Portada de Contenido, redirección de enlaces y limpieza del visor

**Files:**
- Create: `…/content/course-home.tsx`, `…/content/course-home.test.tsx`
- Modify: `…/content/content-tab.tsx`, `…/content/lazy.tsx`, `…/[id]/page.tsx` (redirección), `…/content/content-tab.test.tsx`
- Delete: `…/content/material-viewer.tsx`, `…/content/material-viewer.test.tsx`, `…/content/item-viewer.tsx` (tras migrar sus pruebas a `ItemContent`/`ClassroomView`)

**Interfaces:**
- Consumes: Tasks 1–5.
- Produces: `CourseHome({ courseId: string; preview?: boolean })`; `LazyCourseHome`.

- [ ] **Step 1: Write the failing tests**

`course-home.test.tsx`:

```tsx
import type { CourseMaterialDto, MaterialItemDto } from '@/lib/api/types';
import { renderWithProviders as render, screen, userEvent } from '@/test/render';
import { CourseHome } from './course-home';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({
  useRouter: () => ({ push, replace: vi.fn(), refresh: vi.fn(), back: vi.fn() }),
  usePathname: () => '/courses/c1',
  useSearchParams: () => new URLSearchParams(''),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const base = { sectionId: 's1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, file: null, video: null } as const;
const link = (id: string, title: string): MaterialItemDto => ({ ...base, id, kind: 'LINK', title, link: { url: 'https://example.org/' + id } });
const material: CourseMaterialDto = { courseId: 'c1', canEdit: false, sections: [
  { id: 's1', title: 'Unidad 1', summary: '', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items: [link('a', 'Primero'), link('b', 'Segundo')] },
] };

function mockApi() {
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/material?view=student')) return Response.json(material);
    if (url.endsWith('/progress')) return Response.json({ tracked: true, course: { done: 1, total: 2, percent: 50 }, sections: [{ sectionId: 's1', counts: { done: 1, total: 2, percent: 50 } }],
      items: [{ itemId: 'a', completed: true, position: 0 }] });
    return Response.json({});
  });
}

describe('CourseHome', () => {
  beforeEach(() => { vi.restoreAllMocks(); push.mockClear(); });

  it('Continuar abre el aula en el primer ítem pendiente', async () => {
    mockApi();
    render(<CourseHome courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'Continuar' }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b');
  });

  it('tocar un ítem de la lista lo abre en el aula', async () => {
    mockApi();
    render(<CourseHome courseId="c1" />);
    await userEvent.click(await screen.findByRole('button', { name: /Primero/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=a');
  });

  it('en vista previa los enlaces conservan preview=1', async () => {
    mockApi();
    render(<CourseHome courseId="c1" preview />);
    await userEvent.click(await screen.findByRole('button', { name: /Segundo/ }));
    expect(push).toHaveBeenCalledWith('/courses/c1/learn?item=b&preview=1');
  });
});
```

La redirección de la ficha ya está cubierta por `classroomRedirect` (Task 1). En `content-tab.test.tsx` ajustar las expectativas: el estudiante ve la portada (`CourseHome`) en lugar del visor, y el docente con «Ver como estudiante» ve la portada con `preview`.

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd frontend && pnpm exec vitest run course-home`
Expected: FAIL.

- [ ] **Step 3: Implement**

`course-home.tsx`:

```tsx
'use client';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Alert, Button, EmptyState, ProgressBar, Skeleton } from '@/components/ui';
import { continueTarget, learnHref } from '@/lib/material/classroom';
import { useCourseMaterial } from '@/lib/material/hooks';
import { flattenItems } from '@/lib/material/outline';
import { useCourseProgress } from '@/lib/progress/hooks';
import { OutlinePanel } from './outline-panel';

/** Portada de Contenido para el estudiante: progreso, «Continuar» y la lista de secciones; cada ítem abre el aula. */
export function CourseHome({ courseId, preview = false }: { courseId: string; preview?: boolean }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const router = useRouter();
  const { data, isPending, refetch } = useCourseMaterial(courseId, 'student');
  const progress = useCourseProgress(courseId).data;
  const flat = useMemo(() => (data ? flattenItems(data.sections) : []), [data]);
  const target = useMemo(() => continueTarget(flat, progress), [flat, progress]);
  const open = (id: string) => router.push(learnHref(courseId, { item: id, preview }));

  if (isPending) return <div className="grid gap-5" aria-busy="true"><Skeleton className="h-control" /><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  if (data.sections.length === 0) return <EmptyState title={t('emptyStudentTitle')} description={t('emptyStudent')} />;
  return (
    <div className="grid gap-6">
      <div className="flex flex-wrap items-center gap-4 rounded-xl border border-border-subtle bg-bg-surface p-4">
        {progress?.tracked ? <ProgressBar className="min-w-40 flex-1" value={progress.course.percent} label={t('classroomProgress')} showValue /> : <span className="flex-1" />}
        {target ? <Button onClick={() => open(target.item.id)}>{t('classroomContinue')}</Button> : null}
      </div>
      <OutlinePanel sections={data.sections} progress={progress} currentId={null} onSelect={open} />
    </div>
  );
}
```

> Con `currentId=null` el panel abre la primera sección; todas son plegables y accesibles.

`lazy.tsx`: añadir `export const LazyCourseHome = dynamic(() => import('./course-home').then((m) => m.CourseHome), { loading: () => <Skeleton … /> })` con el mismo patrón que `LazyMaterialViewer`; quitar `LazyMaterialViewer`.

`content-tab.tsx`: sustituir `<LazyMaterialViewer courseId={courseId} />` por `<LazyCourseHome courseId={courseId} />` y, en la rama de vista previa del docente, por `<LazyCourseHome courseId={courseId} preview />`. El enlace `?item=` para editores: si existe en la vista de estudiante (`linkValid`), abrir directamente `learnHref(courseId, { item, t, preview: true })` con `router.replace`.

`[id]/page.tsx`: aceptar `searchParams` y, tras calcular `caps` y `roles`:

```tsx
import { redirect } from 'next/navigation';          // añadir a la importación existente
import { classroomRedirect } from '@/lib/material/classroom';

const sp = await searchParams;
const target = classroomRedirect(id, { item: typeof sp.item === 'string' ? sp.item : undefined, t: typeof sp.t === 'string' ? sp.t : undefined }, caps.canUpdate);
if (target && roles.length > 0) redirect(target);
```

(`searchParams: Promise<Record<string, string | string[] | undefined>>` en las props de la página.)

Limpieza: migrar a `item-content.test.tsx`/`classroom-view.test.tsx` los casos útiles de `material-viewer.test.tsx` y `item-viewer-progress.test.tsx` (vídeo YouTube/S3, archivo con vista previa, enlace, foro, `?item=&t=` ⇒ posición inicial) apuntando a `ItemContent` o `ClassroomView`; después borrar `material-viewer.tsx`, `material-viewer.test.tsx`, `item-viewer.tsx` y su test si queda vacío. `grep -rn "MaterialViewer\|ItemViewer" frontend/src` debe quedar sin resultados.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd frontend && pnpm exec vitest run && pnpm exec tsc --noEmit && pnpm exec eslint src`
Expected: suite completa en verde.

- [ ] **Step 5: Commit**

```bash
git add -A frontend
git commit -m "feat(aula): portada de Contenido, redirección de enlaces y retirada del visor antiguo"
```

---

### Task 7: Verificación, memoria y despliegue

**Files:**
- Modify: `memory/context/estado-actual.md`, `memory/knowledge/aprendizajes.md`, `memory/00-index.md`, `memory/decisions/README.md`; Create: `memory/decisions/0053-aula-del-estudiante-ruta-propia.md`

- [ ] **Step 1: Verificación completa**

```bash
cd frontend && export PATH=$HOME/.nvm/versions/node/v24.14.0/bin:$PATH
pnpm exec vitest run
pnpm exec tsc --noEmit
pnpm build 2>&1 | tail -6
```

Expected: suite completa en verde; «Presupuesto OK» con la ruta `/tenant/courses/[id]/learn` bajo 300 KB.

- [ ] **Step 2: Verificación manual en el navegador (local o staging)**

Como estudiante: portada con «Continuar» → aula; cambiar de ítem desde el índice y con Siguiente; recargar con `?item=&t=` y comprobar que abre en el segundo indicado; ancho de móvil: el botón «Contenido del curso» abre el panel; teclado (Tab, Enter, Escape). Como docente: «Ver como estudiante» muestra el banner y no genera `PUT …/progress`. Con un enlace antiguo `/courses/{id}?item=…` como estudiante: llega al aula.

- [ ] **Step 3: Memoria y commit**

Registrar el ADR 0053 (ruta propia y modo foco; sin pestañas por ahora; visor antiguo retirado), actualizar `estado-actual.md`, `aprendizajes.md` (CSP de miniaturas Bunny: `MEDIA_CDN_ORIGINS` vacío en producción) y los índices con wikilinks.

```bash
git add memory frontend docs
git commit -m "docs(memoria): aula del estudiante (A)"
```

- [ ] **Step 4: Despliegue (con confirmación del usuario)**

Solo frontend: `pnpm build && pnpm cf:build` con `CLOUDFLARE_ACCOUNT_ID=9f2195939eccc3a8be1a44f6f3427f83`, luego `pnpm cf:deploy:admin` y `pnpm cf:deploy:public`. Humo: abrir el aula como estudiante en producción y repetir el Step 2.

---

## Self-Review

**Spec coverage**

| Requisito del spec | Tarea |
|---|---|
| Ruta propia a pantalla completa con cabecera mínima | 5 (`learn/page.tsx`, modo foco) |
| Layout A (contenido 2/3 + índice 1/3; panel inferior en móvil) | 5 |
| Índice con miniaturas, duración, checks y contadores | 2, 3 |
| Miniatura https, marcador y `onError` | 2 |
| «Continuar» con reglas | 1, 5, 6 |
| Portada de Contenido (progreso + Continuar + lista) | 6 |
| Redirección de `?item=&t=` para estudiantes | 1, 6 |
| «Ver como estudiante» abre el aula en vista previa | 5, 6 |
| `?item` desconocido / `t` inválido | 5 |
| Estados vacío, error y progreso fallido | 5, 6 |
| Accesibilidad (landmarks, `aria-current`, foco, estado en texto) | 3, 5 |
| Retirada del visor antiguo | 6 |
| Presupuesto de bundle y CSP (nota Bunny) | 7 |

**Desviaciones deliberadas del spec:** sin pestañas Resumen/Comentarios (el panel de comentarios ya está dentro de `VideoPlayer`); el visor antiguo se elimina en vez de conservarse tras un flag.

**Riesgos que quedan:** el filtro de paths con paréntesis de `vitest` puede rechazarse en la shell (usar una subcadena del nombre del archivo); el modo foco depende de `usePathname` dentro de `TenantShellContent` (verificar que no rompe los tests existentes del shell); miniaturas de Bunny bloqueadas por la CSP mientras `MEDIA_CDN_ORIGINS` siga vacío (cae al marcador); el estado local `chosen` hace que el ítem cambie de inmediato (y se descarte `t`), y la URL se actualiza con `window.history.replaceState` para que sea compartible y sobreviva a la recarga (en esta versión de Next los `replaceState` nativos sí se sincronizan con `useSearchParams`; corrección posterior a la revisión final).
