'use client';
import { Check, Copy } from 'lucide-react';
import { useEffect, useId, useState } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';

export interface CopyFieldProps { label: string; value: string; copyLabel: string; copiedLabel: string; description?: string; className?: string }

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Valor de solo lectura con botón «Copiar» (URL del webhook, variables del Worker). La copia se anuncia a los lectores de pantalla. */
export function CopyField({ label, value, copyLabel, copiedLabel, description, className }: CopyFieldProps) {
  const id = useId();
  const [copied, setCopied] = useState(false);
  useEffect(() => {
    if (!copied) return undefined;
    const timer = setTimeout(() => setCopied(false), 2000);
    return () => clearTimeout(timer);
  }, [copied]);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  };
  return (
    <div role="group" aria-labelledby={`${id}-label`} className={cn('grid gap-2', className)}>
      <span id={`${id}-label`} className="text-sm font-medium text-fg-primary">{label}</span>
      {description ? <p className="text-sm text-fg-muted">{description}</p> : null}
      <div className="flex flex-wrap items-center gap-4">
        <code className="min-w-0 flex-1 break-all rounded-sm bg-bg-sunken px-4 py-2 text-sm text-fg-primary">{value}</code>
        <Button type="button" variant="secondary" size="sm" onClick={copy} leading={copied ? <Check {...ICON} /> : <Copy {...ICON} />}>
          {copied ? copiedLabel : copyLabel}
        </Button>
      </div>
      <span role="status" className="sr-only">{copied ? copiedLabel : ''}</span>
    </div>
  );
}
