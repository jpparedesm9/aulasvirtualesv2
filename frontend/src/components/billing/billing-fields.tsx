'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Field, Input, Select } from '@/components/ui';
import type { IdType, ProfileData } from '@/lib/billing-profiles/types';
import { ecuadorIdKind, matchesIdType } from '@/lib/pagoplux/ecuador-id';

/** `invalid`: el servidor rechazó el dato (no vale para el pago) sin que el cliente pueda decir por qué. */
export type ProfileErrorKey = 'required' | 'tooLong' | 'emailInvalid' | 'identification' | 'idTypeMismatch' | 'invalid';
export type ProfileErrors = Partial<Record<keyof ProfileData, ProfileErrorKey>>;

type TextField = Exclude<keyof ProfileData, 'idType'>;
const TEXT_FIELDS: readonly TextField[] = ['identification', 'name', 'phone', 'address', 'email'];
/** Los mismos topes que `PayerBody` del backend (y que `PayerRules`, que usan los perfiles). */
const MAX: Record<TextField, number> = { identification: 20, name: 100, phone: 20, address: 200, email: 254 };
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const AUTOCOMPLETE: Record<TextField, string> = { identification: 'off', name: 'name', phone: 'tel', address: 'street-address', email: 'email' };
const ID_TYPES: readonly IdType[] = ['CEDULA', 'RUC'];

/** Solo recorta: el backend sanea y vuelve a validar. */
export function trimProfileData(v: ProfileData): ProfileData {
  return { idType: v.idType, identification: v.identification.trim(), name: v.name.trim(), address: v.address.trim(), phone: v.phone.trim(), email: v.email.trim() };
}

/** Recorta antes de validar; mismos topes y reglas que el servidor. Un tipo que no coincide con la identificación se marca en la identificación. */
export function validateProfileData(values: ProfileData): ProfileErrors {
  const v = trimProfileData(values);
  const errors: ProfileErrors = {};
  for (const f of TEXT_FIELDS) {
    if (!v[f]) errors[f] = 'required';
    else if (v[f].length > MAX[f]) errors[f] = 'tooLong';
  }
  if (!errors.identification) {
    if (ecuadorIdKind(v.identification) === null) errors.identification = 'identification';
    else if (!matchesIdType(v.idType, v.identification)) errors.identification = 'idTypeMismatch';
  }
  if (!errors.email && !EMAIL.test(v.email)) errors.email = 'emailInvalid';
  return errors;
}

/** Todo «•» salvo los 4 últimos caracteres. */
export function maskIdentification(id: string): string {
  return id.length <= 4 ? id : '•'.repeat(id.length - 4) + id.slice(-4);
}

export interface BillingFieldsProps {
  /** Prefijo de los ids: cada control es `${idPrefix}-${campo}`. */
  idPrefix: string;
  values: ProfileData;
  errors: ProfileErrors;
  /** Textos de error ya traducidos que sustituyen al de `errors` (p. ej. el campo que rechazó el servidor al crear el pedido). */
  messages?: Partial<Record<keyof ProfileData, string>>;
  disabled?: boolean;
  onChange: (values: ProfileData) => void;
}

/** Formulario compacto de facturación, totalmente controlado y sin botón propio: quien lo usa decide cuándo enviar. */
export function BillingFields({ idPrefix, values, errors, messages, disabled, onChange }: BillingFieldsProps) {
  const t = useTranslations('billingProfiles');
  const tc = useTranslations('common');
  const kind = ecuadorIdKind(values.identification);
  const company = kind === 'RUC_COMPANY' || kind === 'RUC_PUBLIC';
  const error = (f: keyof ProfileData) => messages?.[f] ?? (errors[f] ? t(`errors.${errors[f]}`) : undefined);
  const set = (f: TextField, value: string) => onChange({ ...values, [f]: value });
  const text = (f: TextField, type: 'text' | 'email' | 'tel' = 'text') => (
    <Input id={`${idPrefix}-${f}`} type={type} inputMode={f === 'identification' ? 'numeric' : undefined} autoComplete={AUTOCOMPLETE[f]}
      maxLength={MAX[f] + 10} value={values[f]} disabled={disabled} onChange={(e) => set(f, e.target.value)} />
  );
  const field = (f: TextField, label: string, input: ReactNode, className?: string, help?: string) => (
    <Field htmlFor={`${idPrefix}-${f}`} label={label} error={error(f)} help={help} required requiredLabel={tc('required')} className={className}>{input}</Field>
  );
  // items-start: sin él la rejilla estira cada campo a la altura de la fila y la ayuda o el error de un campo empuja hacia abajo el control
  // del de al lado
  return (
    <div className="grid items-start gap-x-6 gap-y-6 sm:grid-cols-2">
      <Field htmlFor={`${idPrefix}-idType`} label={t('fields.idType')} error={error('idType')} required requiredLabel={tc('required')}>
        <Select id={`${idPrefix}-idType`} value={values.idType} disabled={disabled} onValueChange={(v) => onChange({ ...values, idType: v as IdType })}
          options={ID_TYPES.map((type) => ({ value: type, label: t(`idTypes.${type}`) }))} />
      </Field>
      {field('identification', t('fields.identification'), text('identification'), undefined, t('identificationHelp'))}
      {field('name', company ? t('fields.nameCompany') : t('fields.name'), text('name'), 'sm:col-span-2')}
      {field('phone', t('fields.phone'), text('phone', 'tel'))}
      {field('email', t('fields.email'), text('email', 'email'))}
      {field('address', t('fields.address'), text('address'), 'sm:col-span-2')}
    </div>
  );
}
