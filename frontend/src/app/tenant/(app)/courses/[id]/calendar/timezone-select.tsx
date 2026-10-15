'use client';
import { useMemo } from 'react';
import { Select } from '@/components/ui';
import { zoneOptions } from '@/lib/i18n/timezone';

// La lista vive en lib/i18n (también la usa el perfil); se reexporta para quien ya la importaba de aquí.
export { FIXED_ZONES, zoneOptions } from '@/lib/i18n/timezone';

export interface TimezoneSelectProps {
  id: string;
  value: string;
  onValueChange: (zone: string) => void;
  /** La zona del usuario: va la primera de la lista. */
  userZone: string;
  disabled?: boolean;
  'aria-describedby'?: string;
  'aria-invalid'?: boolean;
  'aria-required'?: boolean;
}

/** Selector de zona horaria IANA (las etiquetas son los propios identificadores, «America/Guayaquil»). */
export function TimezoneSelect({ id, value, onValueChange, userZone, disabled, ...aria }: TimezoneSelectProps) {
  const options = useMemo(() => zoneOptions([userZone, value]).map((zone) => ({ value: zone, label: zone })), [userZone, value]);
  return <Select id={id} value={value} onValueChange={onValueChange} options={options} disabled={disabled} {...aria} />;
}
