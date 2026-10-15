'use client';
import { useMemo } from 'react';
import { Select } from '@/components/ui';

/** Respaldo si el navegador no lista sus zonas (`Intl.supportedValuesOf`): las de América y Europa, y UTC. */
export const FIXED_ZONES: readonly string[] = [
  'America/Anchorage', 'America/Argentina/Buenos_Aires', 'America/Asuncion', 'America/Bogota', 'America/Caracas', 'America/Chicago',
  'America/Costa_Rica', 'America/Denver', 'America/El_Salvador', 'America/Guatemala', 'America/Guayaquil', 'America/Halifax', 'America/Havana',
  'America/La_Paz', 'America/Lima', 'America/Los_Angeles', 'America/Managua', 'America/Mexico_City', 'America/Montevideo', 'America/New_York',
  'America/Panama', 'America/Phoenix', 'America/Puerto_Rico', 'America/Santiago', 'America/Santo_Domingo', 'America/Sao_Paulo',
  'America/St_Johns', 'America/Tegucigalpa', 'America/Toronto', 'America/Vancouver', 'Atlantic/Azores', 'Atlantic/Canary', 'Europe/Amsterdam',
  'Europe/Athens', 'Europe/Belgrade', 'Europe/Berlin', 'Europe/Brussels', 'Europe/Bucharest', 'Europe/Budapest', 'Europe/Dublin',
  'Europe/Helsinki', 'Europe/Istanbul', 'Europe/Kyiv', 'Europe/Lisbon', 'Europe/London', 'Europe/Madrid', 'Europe/Moscow', 'Europe/Oslo',
  'Europe/Paris', 'Europe/Prague', 'Europe/Rome', 'Europe/Stockholm', 'Europe/Vienna', 'Europe/Warsaw', 'Europe/Zurich', 'UTC',
];

/** Zonas del selector: primero las dadas (la del usuario y la elegida), después las del navegador (o las fijas) y siempre UTC, sin repetir. */
export function zoneOptions(first: readonly string[]): string[] {
  const supported = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : FIXED_ZONES;
  return [...new Set([...first.filter(Boolean), ...supported, 'UTC'])];
}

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
