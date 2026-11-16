'use client';

// Cliente: TableRow define un manejador onKeyDown propio; sin esta directiva, usarlo desde una página de servidor
// (p. ej. /admin/roles) falla con «Event handlers cannot be passed to Client Component props».
import { createContext, useContext, useId, useState } from 'react';
import type { HTMLAttributes, ReactNode, TdHTMLAttributes, ThHTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

// `stack`: por debajo de `sm` cada fila es una tarjeta (reglas en tailwind.css). Al cambiar `display` algunos navegadores quitan la semántica de
// tabla, así que en ese modo cada elemento declara su rol; sin `stack` el marcado no cambia.
const StackContext = createContext(false);
const RowContext = createContext<{ expanded: boolean; toggle: () => void; /** `id` de la celda que identifica la fila (`primary` o `rowHeader`): describe al botón «Ver más». */ primaryId: string } | null>(null);
const role = (stack: boolean, r: string) => (stack ? r : undefined);

/** `stack`: modo apilado opt-in para pantallas estrechas. Las celdas usan `label`, `primary` y `detail`; el encabezado sigue para lectores de pantalla. */
export function Table({ className, stack, ...p }: HTMLAttributes<HTMLTableElement> & { stack?: boolean }) {
  return (
    // `relative`: los textos `sr-only` (absolutos) de las celdas se quedan dentro del desplazamiento; sin él, una tabla ancha ensancha la
    // página a 320 px (lo mismo que la cuadrícula del libro).
    <div className="relative w-full overflow-x-auto rounded-xl ring-1 ring-inset ring-border-subtle">
      <StackContext.Provider value={!!stack}>
        <table role={role(!!stack, 'table')} data-stack={stack || undefined} className={cn('w-full border-collapse text-sm', className)} {...p} />
      </StackContext.Provider>
    </div>
  );
}
export function TableHeader({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <thead role={role(useContext(StackContext), 'rowgroup')} className={cn('sticky top-0 bg-bg-sunken', className)} {...p} />; }
export function TableBody({ className, ...p }: HTMLAttributes<HTMLTableSectionElement>) { return <tbody role={role(useContext(StackContext), 'rowgroup')} className={cn('divide-y divide-border-subtle bg-bg-surface', className)} {...p} />; }

/**
 * `interactive`: la fila entera es el objetivo del clic (foco con Tab, Enter/Espacio disparan `onClick`).
 * No usar `interactive` si la fila ya contiene un enlace o botón propio (habría dos controles anidados).
 * `selected` es solo visual (`data-selected`); no emite `aria-selected` porque la tabla no es un grid.
 */
export function TableRow({ className, interactive, selected, onKeyDown, ...p }: HTMLAttributes<HTMLTableRowElement> & { interactive?: boolean; selected?: boolean }) {
  const stack = useContext(StackContext);
  const [expanded, setExpanded] = useState(false);
  const primaryId = useId();
  return (
    <RowContext.Provider value={{ expanded, toggle: () => setExpanded((v) => !v), primaryId }}>
    <tr
      role={role(stack, 'row')}
      data-expanded={stack && expanded ? 'true' : undefined}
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
    </RowContext.Provider>
  );
}
export function TableHead({ className, ...p }: ThHTMLAttributes<HTMLTableCellElement>) { return <th scope="col" role={role(useContext(StackContext), 'columnheader')} className={cn('ds-overline px-6 py-5 text-left', className)} {...p} />; }
/** Modo apilado: `label` se pinta antes del valor; `primary` identifica la fila (primero, en negrita, sin etiqueta); `detail` se oculta hasta desplegar la fila; `rowHeader` la pinta como `<th scope="row">`.
 *  Las celdas `detail` quedan ocultas por debajo de `sm` y solo se alcanzan si la misma fila incluye un `TableRowToggle`. */
export function TableCell({ className, label, primary, detail, rowHeader, ...p }: TdHTMLAttributes<HTMLTableCellElement> & { label?: string; primary?: boolean; detail?: boolean; rowHeader?: boolean }) {
  const stack = useContext(StackContext);
  const row = useContext(RowContext);
  const attrs = {
    'data-label': stack ? label : undefined,
    'data-primary': stack && primary ? '' : undefined,
    'data-detail': stack && detail ? '' : undefined,
    id: stack && (primary || rowHeader) ? (p.id ?? row?.primaryId) : p.id,
  };
  // `rowHeader`: encabezado de fila (`<th scope="row">`) para que el lector de pantalla anuncie la fila por su nombre; en modo apilado declara `rowheader`.
  if (rowHeader) return <th scope="row" role={role(stack, 'rowheader')} {...attrs} className={cn('px-6 py-5 text-left align-middle font-medium text-fg-default', className)} {...(p as ThHTMLAttributes<HTMLTableCellElement>)} />;
  return <td role={role(stack, 'cell')} {...attrs} className={cn('px-6 py-5 align-middle text-fg-default', className)} {...p} />;
}
/** Celda con el botón que despliega las celdas `detail` de su fila. Solo se ve en modo apilado y por debajo de `sm`. */
export function TableRowToggle({ moreLabel, lessLabel }: { moreLabel: string; lessLabel: string }) {
  const stack = useContext(StackContext);
  const row = useContext(RowContext);
  if (!stack || !row) return null;
  return (
    <td role="cell" data-toggle="" className="hidden px-6 py-3 sm:hidden">
      <button type="button" aria-expanded={row.expanded} aria-describedby={row.primaryId} onClick={(e) => { e.stopPropagation(); row.toggle(); }} className="text-sm font-medium text-accent hover:text-accent-hover focus-visible:focus-ring rounded-sm">
        {row.expanded ? lessLabel : moreLabel}
      </button>
    </td>
  );
}
export function TableEmpty({ colSpan, children }: { colSpan: number; children: ReactNode }) {
  const stack = useContext(StackContext);
  return <tr role={role(stack, 'row')}><td role={role(stack, 'cell')} data-empty={stack ? '' : undefined} colSpan={colSpan} className="px-6 py-11 text-center text-sm text-fg-muted">{children}</td></tr>;
}
