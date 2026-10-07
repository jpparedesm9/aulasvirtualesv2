'use client';
import { RotateCcw } from 'lucide-react';
import { forwardRef, useState } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { Input, type InputProps } from './input';

export interface ColorFieldProps extends Omit<InputProps, 'value' | 'onChange' | 'type'> { value: string; onChange: (hex: string) => void; onReset?: () => void; resetLabel?: string; pickerLabel?: string }

const HEX = /^#[0-9a-fA-F]{6}$/;

export const ColorField = forwardRef<HTMLInputElement, ColorFieldProps>(function ColorField({ value, onChange, onReset, resetLabel = 'Restablecer', pickerLabel = 'Elegir color', className, invalid, onBlur, ...props }, ref) {
  // El texto se edita como borrador: mientras se escribe `#11` el campo muestra lo tecleado aunque el padre
  // solo acepte hex completos; si el padre cambia `value` (selector, reset) el borrador se resincroniza.
  const [draft, setDraft] = useState(value);
  const [synced, setSynced] = useState(value);
  if (value !== synced) {
    setSynced(value);
    setDraft(value);
  }
  const valid = HEX.test(draft);
  const update = (next: string) => {
    setDraft(next);
    onChange(next);
  };
  return (
    <div className={cn('flex items-center gap-4', className)}>
      <label className="relative size-10 shrink-0 cursor-pointer overflow-hidden rounded-md border border-border-subtle focus-within:focus-ring" style={{ background: valid ? draft : undefined }}>
        <span className="sr-only">{pickerLabel}</span>
        <input type="color" tabIndex={-1} value={valid ? draft : '#000000'} onChange={(e) => update(e.target.value)} className="absolute inset-0 size-full cursor-pointer opacity-0" />
      </label>
      <Input ref={ref} value={draft} onChange={(e) => update(e.target.value.trim())}
        onBlur={(e) => {
          // Un borrador inválido no se queda en pantalla al salir del campo: vuelve al último valor del padre.
          if (!HEX.test(draft)) setDraft(value);
          onBlur?.(e);
        }}
        invalid={invalid ?? !valid} spellCheck={false} maxLength={7} className="font-mono uppercase" {...props} />
      {onReset ? <IconButton label={resetLabel} variant="ghost" onClick={() => { setDraft(value); onReset(); }}><RotateCcw className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
    </div>
  );
});
