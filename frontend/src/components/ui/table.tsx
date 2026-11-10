'use client';

// Cliente: TableRow define un manejador onKeyDown propio; sin esta directiva, usarlo desde una página de servidor
// (p. ej. /admin/roles) falla con «Event handlers cannot be passed to Client Component props».
import type { HTMLAttributes, ReactNode, TdHTMLAttributes, ThHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export function Table({ className, ...p }: HTMLAttributes<HTMLTableElement>) {
  return <div className="w-full overflow-x-auto rounded-xl ring-1 ring-inset ring-border-subtle"><table className={cn('w-full border-collapse text-sm', className)} {...p} /></div>;
}
export function TableHeader({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <thead className={cn('sticky top-0 bg-bg-sunken', className)} {...p} />; }
export function TableBody({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <tbody className={cn('divide-y divide-border-subtle bg-bg-surface', className)} {...p} />; }

/**
 * `interactive`: la fila entera es el objetivo del clic (foco con Tab, Enter/Espacio disparan `onClick`).
 * No usar `interactive` si la fila ya contiene un enlace o botón propio (habría dos controles anidados).
 * `selected` es solo visual (`data-selected`); no emite `aria-selected` porque la tabla no es un grid.
 */
export function TableRow({ className, interactive, selected, onKeyDown, ...p }: HTMLAttributes<HTMLTableRowElement> & { interactive?: boolean; selected?: boolean }) {
  return (
    <tr
      {...p}
      data-interactive={interactive || undefined}
      data-selected={selected || undefined}
      tabIndex={interactive ? 0 : p.tabIndex}
      onKeyDown={(e) => {
        onKeyDown?.(e);
        if (!interactive || e.defaultPrevented || e.target !== e.currentTarget) return;
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); e.currentTarget.click(); }
      }}
      className={cn(interactive && 'cursor-pointer transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring focus-visible:-outline-offset-2', selected && 'bg-accent-soft hover:bg-accent-soft-hover', className)}
    />
  );
}
export function TableHead({ className, ...p }: ThHTMLAttributes<HTMLTableCellElement>) { return <th scope="col" className={cn('ds-overline px-6 py-5 text-left', className)} {...p} />; }
export function TableCell({ className, ...p }: TdHTMLAttributes<HTMLTableCellElement>) { return <td className={cn('px-6 py-5 align-middle text-fg-default', className)} {...p} />; }
export function TableEmpty({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  return <tr><td colSpan={colSpan} className="px-6 py-11 text-center text-sm text-fg-muted">{children}</td></tr>;
}
