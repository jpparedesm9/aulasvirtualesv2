'use client';
import { ArrowDown, ArrowUp, GripVertical } from 'lucide-react';
import { useEffect, useId, useRef, useState, type DragEvent, type KeyboardEvent, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';

export interface SortableLabels {
  handle: (title: string) => string;
  /** Alternativa de un solo clic/toque al arrastre (WCAG 2.2 · 2.5.7). */
  moveUp: (title: string) => string;
  moveDown: (title: string) => string;
  grabbed: (title: string, position: number, total: number) => string;
  moved: (title: string, position: number, total: number) => string;
  dropped: (title: string, position: number, total: number) => string;
  cancelled: (title: string) => string;
  instructions: string;
}

export interface SortableListProps<T extends { id: string }> {
  listId: string;
  /** Solo se aceptan arrastres del mismo grupo (p. ej. «sections» o «items»). */
  group: string;
  items: readonly T[];
  getTitle: (item: T) => string;
  /**
   * `handle`: asa de arrastre (puntero con el ratón, teclado). `moveButtons`: botones «Subir»/«Bajar» de un solo clic o toque,
   * que sustituyen al arrastre en pantallas táctiles (el arrastre nativo HTML5 no es fiable allí). Ambos son `null` si la lista
   * está deshabilitada; `moveButtons` también si solo hay un elemento. El consumidor decide dónde colocarlos.
   */
  renderItem: (item: T, handle: ReactNode, moveButtons: ReactNode) => ReactNode;
  /**
   * `toIndex` es la posición final del elemento en la lista de destino. El consumidor DEBE validar que `itemId` (y, entre listas,
   * su lista de origen) le pertenece: el identificador viaja en la carga del arrastre y puede venir de otra pestaña o de una página ajena.
   * La lista anuncia el movimiento por botón de forma optimista (antes de saber si el padre lo acepta).
   */
  onMove: (itemId: string, toListId: string, toIndex: number) => void;
  labels: SortableLabels;
  ariaLabel: string;
  disabled?: boolean;
  empty?: ReactNode;
  className?: string;
}

export const sortableMime = (group: string) => `application/x-aulas-sortable-${group.toLowerCase()}`;

function reorder<T>(list: readonly T[], from: number, to: number): T[] {
  const next = list.slice();
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved as T);
  return next;
}

function parsePayload(raw: string): { id: string; from: string } | null {
  try {
    const data: unknown = JSON.parse(raw);
    if (data && typeof data === 'object' && typeof (data as { id?: unknown }).id === 'string' && typeof (data as { from?: unknown }).from === 'string') {
      return data as { id: string; from: string };
    }
  } catch {
    // carga ajena o corrupta: se ignora
  }
  return null;
}

/**
 * Lista reordenable accesible, sin dependencias (presupuesto de bundle). Tres vías equivalentes:
 * arrastre nativo con ratón (también entre listas del mismo grupo; en táctil no se dispara, ahí se usan «Subir/Bajar»),
 * teclado en el asa (Espacio/Intro toma y suelta, ↑/↓ mueve con vista previa local, Escape cancela) y botones «Subir/Bajar».
 * `onMove` se llama una sola vez por movimiento; los resultados se anuncian en regiones `aria-live` (asertiva para teclado, educada para botones).
 * Si el asa pierde el foco con un elemento tomado (Tab, clic fuera), el movimiento se cancela.
 * La vista previa del teclado se deriva de `items` en cada render, así que si el padre añade o quita elementos no se pierde ni se duplica ninguno.
 */
export function SortableList<T extends { id: string }>({ listId, group, items, getTitle, renderItem, onMove, labels, ariaLabel, disabled, empty, className }: SortableListProps<T>) {
  const [grabbed, setGrabbed] = useState<{ id: string; from: number; index: number } | null>(null);
  const [armed, setArmed] = useState<string | null>(null);
  const [dragging, setDragging] = useState<string | null>(null);
  const [dropIndex, setDropIndex] = useState<number | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [politeAnnouncement, setPoliteAnnouncement] = useState('');
  const controls = useRef(new Map<string, HTMLButtonElement>());
  const listRef = useRef<HTMLUListElement>(null);
  const refocus = useRef<{ key: string; at: number } | null>(null);
  // Mientras el propio componente recoloca el asa (flechas, soltar, cancelar) el navegador puede emitir un blur que no es del usuario.
  const internalBlur = useRef(false);
  const hintId = useId();
  const mime = sortableMime(group);
  const total = items.length;

  // El elemento tomado puede desaparecer si el padre actualiza la lista: entonces se muestra la lista tal cual.
  const grabbedAt = grabbed ? items.findIndex((x) => x.id === grabbed.id) : -1;
  const active = grabbed && grabbedAt >= 0 ? { id: grabbed.id, from: grabbedAt, index: Math.min(grabbed.index, total - 1) } : null;
  const activeId = active?.id;
  const activeIndex = active?.index;
  const order = active ? reorder(items, grabbedAt, active.index) : items;

  useEffect(() => {
    if (activeId !== undefined) controls.current.get(`${activeId}:handle`)?.focus();
    internalBlur.current = false;
  }, [activeId, activeIndex]);
  // Al mover con botones el padre recoloca el nodo y el navegador puede soltar el foco: se devuelve al mismo botón, pero solo si
  // el cambio llega enseguida y el foco sigue en la lista o en ninguna parte (no se le roba el foco a quien ya está en otro sitio).
  useEffect(() => {
    const pending = refocus.current;
    refocus.current = null;
    if (!pending || Date.now() - pending.at > 1000) return;
    const focused = document.activeElement;
    if (focused && focused !== document.body && !listRef.current?.contains(focused)) return;
    controls.current.get(pending.key)?.focus();
  }, [items]);

  const setControl = (key: string) => (el: HTMLButtonElement | null) => { if (el) controls.current.set(key, el); else controls.current.delete(key); };

  const onHandleKey = (e: KeyboardEvent<HTMLButtonElement>, item: T, index: number) => {
    const title = getTitle(item);
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      if (!active) {
        internalBlur.current = false;
        setGrabbed({ id: item.id, from: index, index });
        setAnnouncement(labels.grabbed(title, index + 1, total));
      } else {
        internalBlur.current = true;
        setGrabbed(null);
        setAnnouncement(labels.dropped(title, active.index + 1, total));
        if (active.index !== active.from) onMove(active.id, listId, active.index);
      }
      return;
    }
    if (!active) return;
    if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
      e.preventDefault();
      const next = Math.max(0, Math.min(total - 1, active.index + (e.key === 'ArrowUp' ? -1 : 1)));
      if (next !== active.index) {
        internalBlur.current = true;
        setGrabbed({ ...active, index: next });
        setAnnouncement(labels.moved(title, next + 1, total));
      }
    } else if (e.key === 'Escape') {
      e.preventDefault();
      internalBlur.current = true;
      setGrabbed(null);
      setAnnouncement(labels.cancelled(title));
    }
  };
  const onHandleBlur = (item: T) => {
    if (!active || active.id !== item.id || internalBlur.current) return;
    setGrabbed(null);
    setAnnouncement(labels.cancelled(getTitle(item)));
  };

  const step = (item: T, index: number, delta: -1 | 1) => {
    const to = index + delta;
    if (to < 0 || to >= total) return;
    refocus.current = { key: `${item.id}:${delta < 0 ? 'up' : 'down'}`, at: Date.now() };
    setPoliteAnnouncement(labels.moved(getTitle(item), to + 1, total));
    onMove(item.id, listId, to);
  };

  const accepts = (e: DragEvent) => Array.from(e.dataTransfer?.types ?? []).includes(mime);
  const indexAt = (e: DragEvent<HTMLElement>, index: number) => {
    const r = e.currentTarget.getBoundingClientRect();
    return e.clientY < r.top + r.height / 2 ? index : index + 1;
  };
  // Posición de inserción para un soltado en los huecos entre filas o en el área de la lista: tras las filas cuyo centro queda por encima.
  const gapIndex = (e: DragEvent<HTMLElement>) =>
    Array.from(e.currentTarget.children).filter((row) => {
      const r = row.getBoundingClientRect();
      return !(e.clientY < r.top + r.height / 2);
    }).length;
  const onDragOver = (e: DragEvent<HTMLElement>, at: number) => {
    if (disabled || !accepts(e)) return;
    e.preventDefault();
    e.stopPropagation();
    e.dataTransfer.dropEffect = 'move';
    setDropIndex(Math.min(at, total));
  };
  const onDrop = (e: DragEvent<HTMLElement>, at: number) => {
    if (disabled || !accepts(e)) return;
    e.preventDefault();
    e.stopPropagation();
    setDropIndex(null);
    setDragging(null);
    const payload = parsePayload(e.dataTransfer.getData(mime));
    if (!payload) return;
    let to = Math.min(at, total);
    if (payload.from === listId) {
      const current = items.findIndex((x) => x.id === payload.id);
      if (current < 0) return;
      if (current < to) to -= 1;
      if (current === to) return;
    }
    onMove(payload.id, listId, to);
  };

  return (
    <>
      <p id={hintId} className="sr-only">{labels.instructions}</p>
      <ul ref={listRef} aria-label={ariaLabel} className={cn('grid gap-2', className)}
        onDragOver={(e) => onDragOver(e, gapIndex(e))}
        onDrop={(e) => onDrop(e, gapIndex(e))}
        onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDropIndex(null); }}>
        {order.length === 0 && empty ? <li className="list-none">{empty}</li> : null}
        {order.map((item, index) => {
          const title = getTitle(item);
          const isGrabbed = active?.id === item.id;
          const at = items.findIndex((x) => x.id === item.id);
          const handle = disabled ? null : (
            <IconButton ref={setControl(`${item.id}:handle`)}
              label={labels.handle(title)} variant="ghost" size="sm" aria-pressed={isGrabbed} aria-describedby={hintId}
              onKeyDown={(e) => onHandleKey(e, item, at)} onBlur={() => onHandleBlur(item)} onPointerDown={() => setArmed(item.id)} onPointerUp={() => setArmed(null)}
              className="cursor-grab touch-none transition-[color,background-color,scale] duration-100 ease-out active:scale-95 active:cursor-grabbing motion-reduce:active:scale-100">
              <GripVertical aria-hidden strokeWidth={1.75} />
            </IconButton>
          );
          const moveButtons = disabled || total < 2 ? null : (
            <>
              <IconButton ref={setControl(`${item.id}:up`)} label={labels.moveUp(title)} variant="ghost" size="sm"
                aria-disabled={at === 0 || undefined} onClick={() => step(item, at, -1)}
                className="aria-disabled:pointer-events-none aria-disabled:opacity-50">
                <ArrowUp aria-hidden strokeWidth={1.75} />
              </IconButton>
              <IconButton ref={setControl(`${item.id}:down`)} label={labels.moveDown(title)} variant="ghost" size="sm"
                aria-disabled={at === total - 1 || undefined} onClick={() => step(item, at, 1)}
                className="aria-disabled:pointer-events-none aria-disabled:opacity-50">
                <ArrowDown aria-hidden strokeWidth={1.75} />
              </IconButton>
            </>
          );
          return (
            <li key={item.id} data-state={isGrabbed ? 'grabbed' : dragging === item.id ? 'dragging' : 'idle'}
              draggable={!disabled && armed === item.id}
              onDragStart={(e) => {
                // dragstart/dragend burbujean: el de un ítem de una lista anidada no debe arrastrar a este <li> exterior.
                if (e.target !== e.currentTarget) return;
                e.dataTransfer.effectAllowed = 'move';
                e.dataTransfer.setData(mime, JSON.stringify({ id: item.id, from: listId }));
                setDragging(item.id);
              }}
              onDragEnd={(e) => { if (e.target !== e.currentTarget) return; setArmed(null); setDragging(null); setDropIndex(null); }}
              onDragOver={(e) => onDragOver(e, indexAt(e, index))} onDrop={(e) => onDrop(e, indexAt(e, index))}
              className={cn('relative list-none rounded-lg transition-[box-shadow,opacity,scale] duration-150 ease-out motion-reduce:transition-none',
                isGrabbed && 'scale-[1.01] shadow-md ring-2 ring-accent motion-reduce:scale-100', dragging === item.id && 'opacity-50')}>
              {dropIndex === index ? <span aria-hidden className="pointer-events-none absolute inset-x-0 top-0 h-0.5 animate-in rounded-full bg-accent fade-in-0 duration-150 motion-reduce:animate-none" /> : null}
              {renderItem(item, handle, moveButtons)}
              {dropIndex === index + 1 && index === order.length - 1 ? <span aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 h-0.5 animate-in rounded-full bg-accent fade-in-0 duration-150 motion-reduce:animate-none" /> : null}
            </li>
          );
        })}
      </ul>
      <div aria-live="assertive" aria-atomic="true" className="sr-only">{announcement}</div>
      <div aria-live="polite" aria-atomic="true" className="sr-only">{politeAnnouncement}</div>
    </>
  );
}
