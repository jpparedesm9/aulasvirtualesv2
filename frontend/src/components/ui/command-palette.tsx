'use client';
import { Search } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { Dialog as D } from 'radix-ui';
import { useEffect, useId, useMemo, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { overlayClassName } from './dialog';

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
  return (
    <D.Root open={open} onOpenChange={onOpenChange}>
      <D.Portal>
        <D.Overlay className={overlayClassName} />
        <D.Content aria-describedby={undefined} className="fixed left-1/2 top-[15vh] z-50 w-[calc(100%-2rem)] max-w-xl -translate-x-1/2 overflow-hidden rounded-2xl bg-bg-elevated shadow-xl ring-1 ring-inset ring-border-subtle focus:outline-none">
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
  const router = useRouter();
  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return q ? items.filter((i) => i.label.toLowerCase().includes(q)) : items;
  }, [items, query]);

  const run = (item: CommandItem) => { onClose(); item.onSelect?.(); if (item.href) router.push(item.href); };

  return (
    <>
      <div className="flex items-center gap-5 border-b border-border-subtle px-6">
        <Search className="size-icon text-fg-subtle" strokeWidth={1.75} aria-hidden />
        <input role="combobox" aria-expanded aria-controls={listId} aria-activedescendant={filtered[active] ? `${listId}-${filtered[active].id}` : undefined} aria-label={placeholder} aria-autocomplete="list"
          autoFocus value={query} onChange={(e) => { setQuery(e.target.value); setActive(0); }} placeholder={placeholder}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => Math.min(a + 1, filtered.length - 1)); }
            if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => Math.max(a - 1, 0)); }
            if (e.key === 'Enter' && filtered[active]) { e.preventDefault(); run(filtered[active]); }
          }}
          className="h-control-lg flex-1 bg-transparent text-sm text-fg-primary outline-none placeholder:text-fg-subtle" />
        <kbd className="rounded-xs bg-fill-subtle px-1.5 py-0.5 font-mono text-2xs text-fg-subtle">esc</kbd>
      </div>
      <ul id={listId} role="listbox" className="max-h-80 overflow-y-auto p-4">
        {filtered.length === 0 ? <li className="px-5 py-8 text-center text-sm text-fg-muted">{emptyLabel}</li> : null}
        {filtered.map((item, i) => (
          <li key={item.id} id={`${listId}-${item.id}`} role="option" aria-selected={i === active} onMouseEnter={() => setActive(i)} onClick={() => run(item)}
            className={cn('flex cursor-pointer items-center justify-between rounded-sm px-5 py-4 text-sm text-fg-default', i === active && 'bg-fill-subtle')}>
            <span className="flex items-center gap-4">{item.group ? <span className="text-xs text-fg-subtle">{item.group} ·</span> : null}{item.label}</span>
            {item.hint ? <span className="text-xs text-fg-subtle">{item.hint}</span> : null}
          </li>
        ))}
      </ul>
    </>
  );
}
