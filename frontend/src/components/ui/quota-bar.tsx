import { AlertTriangle, OctagonAlert } from 'lucide-react';
import { cn } from '@/lib/utils/cn';

export interface QuotaBarProps {
  value: number;
  max: number;
  label: string;
  /** Uso en texto legible («1,2 GB de 5 GB»); se anuncia como `aria-valuetext`. */
  valueText: string;
  /** Texto de estado de advertencia/crítico («Casi lleno»); obligatorio para no depender solo del color (WCAG 1.4.1). Solo se muestra fuera del tono `ok`; se ignora si `hideStatus` está activo (el aviso lo da quien lo oculta). */
  statusText: string;
  /** Fracción (0–1) a partir de la cual se avisa; 0,8 por defecto. */
  warningAt?: number;
  /** Oculta el texto de estado cuando el llamador ya lo muestra en otro lugar (evita duplicarlo en el DOM). */
  hideStatus?: boolean;
  className?: string;
}

/** Uso frente a límite (spec §7: avisos al 80 % y al 100 %). */
export function quotaTone(value: number, max: number, warningAt = 0.8): 'ok' | 'warning' | 'danger' {
  if (max <= 0) return 'danger';
  const ratio = value / max;
  return ratio >= 1 ? 'danger' : ratio >= warningAt ? 'warning' : 'ok';
}

const BAR = { ok: 'bg-accent', warning: 'bg-status-warning', danger: 'bg-status-danger' } as const;
const TEXT = { ok: 'text-fg-muted', warning: 'text-status-warning-fg', danger: 'text-status-danger-fg' } as const;

export function QuotaBar({ value, max, label, valueText, statusText, warningAt = 0.8, hideStatus = false, className }: QuotaBarProps) {
  const tone = quotaTone(Number.isFinite(value) ? value : 0, max, warningAt);
  const safeValue = Number.isFinite(value) ? Math.max(0, value) : 0;
  const pct = max > 0 ? Math.min(100, Math.max(0, (safeValue / max) * 100)) : 100;
  const Icon = tone === 'danger' ? OctagonAlert : AlertTriangle;
  return (
    <div className={cn('grid gap-3', className)} data-tone={tone}>
      <div className="flex flex-wrap items-baseline justify-between gap-4 text-sm">
        <span className="font-medium text-fg-primary">{label}</span>
        <span className={cn('tabular-nums', TEXT[tone])}>{valueText}</span>
      </div>
      <div role="meter" aria-label={label} aria-valuemin={0} aria-valuemax={max > 0 ? max : 1} aria-valuenow={max > 0 ? Math.min(safeValue, max) : 0} aria-valuetext={valueText}
        className="h-1.5 overflow-hidden rounded-full bg-fill-subtle-hover">
        <div className={cn('h-full rounded-full transition-[width] duration-300 ease-out motion-reduce:transition-none', BAR[tone])} style={{ width: `${pct}%` }} />
      </div>
      {tone !== 'ok' && !hideStatus ? (
        <p className={cn('flex items-center gap-2 text-xs font-medium', TEXT[tone])}>
          <Icon aria-hidden strokeWidth={1.75} className="size-icon-sm shrink-0" />
          {statusText}
        </p>
      ) : null}
    </div>
  );
}
