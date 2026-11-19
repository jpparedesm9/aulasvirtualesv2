import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

/**
 * Marco de los fragmentos de interfaz de la landing: una pieza real de la app en pequeño (secciones de un curso, métodos de matrícula,
 * árbol de categorías), no una captura. Es decorativo para el lector de pantalla: el texto de al lado explica lo mismo.
 */
export function Fragment({ title, aside, className, children }: { title: string; aside?: string; className?: string; children: ReactNode }) {
  return (
    <div aria-hidden className={cn('grid grid-cols-[minmax(0,1fr)] gap-4 rounded-xl bg-bg-surface p-6 shadow-md ring-1 ring-inset ring-border-subtle', className)}>
      <div className="flex items-baseline justify-between gap-4 border-b border-border-subtle pb-4">
        <span className="truncate text-sm font-semibold text-fg-primary">{title}</span>
        {aside ? <span className="shrink-0 text-xs text-fg-muted">{aside}</span> : null}
      </div>
      {children}
    </div>
  );
}

/** Píldora de estado de los fragmentos. */
export const CHIP = 'shrink-0 rounded-full px-4 py-1 text-2xs font-medium';

/** Árbol de categorías de tres niveles (raíz, intermedio, hojas) con una píldora en la raíz y otra en el intermedio. */
export function CategoryTree({ root, rootChip, mid, midChip, leaves }: { root: string; rootChip: string; mid: string; midChip: string; leaves: string[] }) {
  return (
    <ul className="grid gap-2 text-sm">
      <li className="flex items-center gap-4 py-2 font-medium text-fg-primary">{root}<span className={cn(CHIP, 'bg-fill-subtle text-fg-muted')}>{rootChip}</span></li>
      <li className="ml-4 border-l border-border-default pl-6">
        <div className="flex items-center gap-4 py-2 text-fg-primary">{mid}<span className={cn(CHIP, 'bg-status-info-soft text-status-info-fg')}>{midChip}</span></div>
        <ul className="ml-4 grid border-l border-border-default pl-6 text-fg-muted">
          {leaves.map((l) => <li key={l} className="py-2">{l}</li>)}
        </ul>
      </li>
    </ul>
  );
}
