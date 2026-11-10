'use client';
import { Search } from 'lucide-react';
import { useNavigate } from '@/lib/nav/use-navigate';
import { Dialog as D } from 'radix-ui';
import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { overlayClassName } from './dialog';
import { useFocusReturn } from './focus-return';

export interface CommandItem { id: string; label: string; hint?: ReactNode; href?: string; onSelect?: () => void; group?: string }
export interface CommandPaletteProps { open: boolean; onOpenChange: (open: boolean) => void; items: CommandItem[]; placeholder: string; emptyLabel: string }

/** ⌘K / Ctrl+K alterna la paleta. */
export function useCommandPalette() {
  const [open, setOpen] = useState(false);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); setOpen((o) => !o); } };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);
  return { open, setOpen };
}

export function CommandPalette({ open, onOpenChange, items, placeholder, emptyLabel }: CommandPaletteProps) {
  // La abre un botón ajeno o ⌘K, sin `Trigger`: el foco vuelve a quien la abrió (ver `useFocusReturn`).
  const focusReturn = useFocusReturn();
  return (
    <D.Root open={open} onOpenChange={onOpenChange}>
      <D.Portal>
        <D.Overlay className={overlayClassName} />
        <D.Content aria-describedby={undefined} onCloseAutoFocus={focusReturn.onCloseAutoFocus}
          className="fixed left-1/2 top-[15vh] z-50 w-[calc(100%-2rem)] max-w-xl -translate-x-1/2 overflow-hidden rounded-2xl bg-bg-elevated shadow-xl ring-1 ring-inset ring-border-subtle focus:outline-none">
          {focusReturn.capture}
          <D.Title className="sr-only">{placeholder}</D.Title>
          {/* El contenido de Radix se desmonta al cerrar: la consulta y la opción activa se reinician solas. */}
          <PaletteBody items={items} placeholder={placeholder} emptyLabel={emptyLabel} onClose={() => onOpenChange(false)} />
        </D.Content>
      </D.Portal>
    </D.Root>
  );
}

function PaletteBody({ items, placeholder, emptyLabel, onClose }: Pick<CommandPaletteProps, 'items' | 'placeholder' | 'emptyLabel'> & { onClose: () => void }) {
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const listId = useId();
  const navigate = useNavigate();
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return q ? items.filter((i) => i.label.toLowerCase().includes(q)) : items;
  }, [items, query]);

  const run = (item: CommandItem) => { onClose(); item.onSelect?.(); if (item.href) navigate.push(item.href); };

  // `active` puede quedar fuera de rango si `items` se reduce mientras la paleta está abierta.
  const current = Math.min(active, Math.max(0, filtered.length - 1));
  const listRef = useRef<HTMLUListElement>(null);
  useEffect(() => {
    const el = listRef.current?.querySelector('[aria-selected="true"]');
    (el as HTMLElement | null)?.scrollIntoView?.({ block: 'nearest' });
  }, [current, filtered]);
  const hasOptions = filtered.length > 0;

  return (
    <>
      <div className="flex items-center gap-5 border-b border-border-subtle px-6 focus-within:focus-ring focus-within:-outline-offset-2">
        <Search className="size-icon text-fg-subtle" strokeWidth={1.75} aria-hidden />
        <input role="combobox" aria-expanded={hasOptions} aria-controls={hasOptions ? listId : undefined} aria-activedescendant={filtered[current] ? `${listId}-${filtered[current].id}` : undefined} aria-label={placeholder} aria-autocomplete="list"
          autoFocus value={query} onChange={(e) => { setQuery(e.target.value); setActive(0); }} placeholder={placeholder}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') { e.preventDefault(); setActive(Math.min(current + 1, filtered.length - 1)); }
            if (e.key === 'ArrowUp') { e.preventDefault(); setActive(Math.max(current - 1, 0)); }
            if (e.key === 'Enter' && filtered[current]) { e.preventDefault(); run(filtered[current]); }
          }}
          className="h-control-lg flex-1 bg-transparent text-sm text-fg-primary outline-none placeholder:text-fg-muted" />
        <kbd className="rounded-xs bg-fill-subtle px-1.5 py-0.5 font-mono text-2xs text-fg-muted">esc</kbd>
      </div>
      {hasOptions ? (
        <ul ref={listRef} id={listId} role="listbox" aria-label={placeholder} className="max-h-80 overflow-y-auto p-4">
          {filtered.map((item, i) => (
            <li key={item.id} id={`${listId}-${item.id}`} role="option" aria-selected={i === current} onMouseEnter={() => setActive(i)} onClick={() => run(item)}
              className={cn('flex cursor-pointer items-center justify-between rounded-sm px-5 py-4 text-sm text-fg-default', i === current && 'bg-fill-subtle')}>
              <span className="flex items-center gap-4">{item.group ? <span className="text-xs text-fg-muted">{item.group} ·</span> : null}{item.label}</span>
              {item.hint ? <span className="text-xs text-fg-muted">{item.hint}</span> : null}
            </li>
          ))}
        </ul>
      ) : (
        <p role="status" className="px-5 py-8 text-center text-sm text-fg-muted">{emptyLabel}</p>
      )}
    </>
  );
}
