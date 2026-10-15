'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useSyncExternalStore, type InputHTMLAttributes, type Ref } from 'react';
import { Button, Field, Input } from '@/components/ui';
import { zoneOptions } from '@/lib/i18n/timezone';

const ZONES_LIST_ID = 'timezone-options';
const noopSubscribe = () => () => {};

/** Zona de este dispositivo, o vacío si el navegador no la da. */
export function deviceZone(): string {
  try { return Intl.DateTimeFormat().resolvedOptions().timeZone ?? ''; } catch { return ''; }
}

export interface TimezoneFieldProps {
  error?: string;
  /** Lo que devuelve `register('timezone')`. */
  input: InputHTMLAttributes<HTMLInputElement> & { ref?: Ref<HTMLInputElement> };
  /** Recibe la zona de este dispositivo para ponerla en el campo. */
  onUseDevice: (zone: string) => void;
}

/**
 * Campo de zona horaria del perfil (el del propio usuario y el del administrador): texto libre con sugerencias IANA y el botón «Usar la
 * de este dispositivo». Las sugerencias se pintan solo tras hidratar: la lista del servidor (Node) y la del navegador no coinciden, y
 * pintarlas en el primer render daría un error de hidratación.
 */
export function TimezoneField({ error, input, onUseDevice }: TimezoneFieldProps) {
  const t = useTranslations('profile');
  const hydrated = useSyncExternalStore(noopSubscribe, () => true, () => false);
  const zones = useMemo(() => (hydrated ? zoneOptions([]) : []), [hydrated]);
  return (
    <div className="grid gap-3">
      <Field htmlFor="timezone" label={t('timezone')} help={t('timezoneHelp')} error={error}>
        <Input id="timezone" autoComplete="off" list={ZONES_LIST_ID} {...input} />
      </Field>
      <datalist id={ZONES_LIST_ID}>{zones.map((z) => <option key={z} value={z} />)}</datalist>
      <div>
        <Button type="button" variant="ghost" size="sm" onClick={() => { const z = deviceZone(); if (z) onUseDevice(z); }}>{t('useDeviceZone')}</Button>
      </div>
    </div>
  );
}
