'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useEffect, useState } from 'react';
import { BillingFields, maskIdentification, trimProfileData, validateProfileData, type ProfileErrors } from '@/components/billing/billing-fields';
import { Alert, Button, Checkbox, RadioGroup } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { billingProfilesApi } from '@/lib/billing-profiles/api';
import { billingProfilesKey, billingProfilesScopeKey } from '@/lib/billing-profiles/keys';
import { isReadable, type ProfileData, type ProfileListing, type ProfileScope, type ReadableProfile } from '@/lib/billing-profiles/types';
import { ecuadorIdKind } from '@/lib/pagoplux/ecuador-id';
import type { CheckoutError } from '@/lib/pagoplux/hooks';
import type { Payer } from '@/lib/pagoplux/types';

/**
 * `saved`: tarjeta del perfil elegido; `edit`: ese perfil en el formulario (se guarda al pagar); `new`: formulario en blanco o prellenado,
 * con la casilla de guardar (siempre sin marcar) si se puede; `once`: los datos editados de un perfil, solo para este pago (sin `PUT`).
 */
type Mode = 'saved' | 'edit' | 'new' | 'once';
type TextField = Exclude<keyof ProfileData, 'idType'>;
const FIELD_ORDER: readonly (keyof ProfileData)[] = ['idType', 'identification', 'name', 'phone', 'email', 'address'];
/** Datos que el servidor rechazó por su nombre y que no son la identificación (texto «Revisa tu …: no es válido para PagoPlux»). */
type RejectedField = 'name' | 'address' | 'phone' | 'email';

/** Lo que el clic de pago necesita: los datos del pagador y, si guardarlos no salió bien, el aviso que la vista muestra (el pago sigue). */
export interface PreparedPayment { payer: Payer; notice: 'profileNotSaved' | 'profileGone' | null }

const toPayer = (d: ProfileData): Payer => ({ identification: d.identification, name: d.name, phone: d.phone, address: d.address, email: d.email });
const idTypeOf = (identification: string): ProfileData['idType'] => (ecuadorIdKind(identification)?.startsWith('RUC') ? 'RUC' : 'CEDULA');

function fromPrefill(p: Partial<ProfileData> | undefined): ProfileData {
  const identification = p?.identification ?? '';
  return { idType: p?.idType ?? idTypeOf(identification.trim()), identification, name: p?.name ?? '', address: p?.address ?? '', phone: p?.phone ?? '', email: p?.email ?? '' };
}

/**
 * Un 422 de la API de perfiles que nombra un dato (`payer.<campo>`): el mismo validador que el pago, así que tampoco se podría pagar con
 * él. `null` si no es eso (otro fallo: el pago sigue sin guardar). `label`/`consent` no son datos de la persona: no cuentan.
 */
function profileRejection(e: unknown): { errors: ProfileErrors; rejected: RejectedField | null } | null {
  if (!isApiError(e) || e.status !== 422) return null;
  const field = (typeof e.problem?.field === 'string' ? e.problem.field : Object.keys(e.fieldErrors)[0]) ?? '';
  switch (field) {
    case 'payer.identification': return { errors: { identification: 'identification' }, rejected: null };
    case 'payer.idType': return { errors: { identification: 'idTypeMismatch' }, rejected: null };
    case 'payer.name': case 'payer.address': case 'payer.phone': case 'payer.email':
      return { errors: {}, rejected: field.slice('payer.'.length) as RejectedField };
    default: return null;
  }
}

const firstError = (errors: ProfileErrors) => FIELD_ORDER.find((f) => errors[f]) ?? null;

export interface BillingDetailsOptions {
  /** `null`: alta pública sin sesión (sin perfiles). */
  scope: ProfileScope | null;
  /** Lista leída por el servidor de la página; `null` si falló o no aplica: checkout sin perfiles. */
  profiles: ProfileListing | null;
  prefill?: Partial<ProfileData>;
  /** Rechazo del pedido que nombra un dato del pagador (422 al crear): se marca ese campo; con un perfil guardado, se abre en edición. */
  payRejected: CheckoutError | null;
}

/**
 * Estado de «Datos de facturación» (spec §5.3, «En el checkout»): perfil predeterminado, cambiar, editar, añadir o usar otros datos solo
 * esta vez. Los datos solo viven en memoria; guardarlos exige marcar la casilla (consentimiento) y va al servidor cifrado.
 */
export function useBillingDetails({ scope, profiles: initial, prefill, payRejected }: BillingDetailsOptions) {
  const qc = useQueryClient();
  const withProfiles = scope !== null && initial !== null;
  const listing = useQuery<ProfileListing>({
    queryKey: billingProfilesScopeKey(scope ?? 'INSTITUTION'), queryFn: () => billingProfilesApi.list(scope!),
    initialData: initial ?? undefined, enabled: withProfiles, staleTime: 10_000,
  });
  const data = withProfiles ? listing.data ?? initial : null;
  // los que el servidor ya no puede leer no se eligen ni se editan aquí (se borran desde «Gestionar»), pero cuentan para el tope: con ellos
  // el servidor rechazaría guardar otro
  const profiles = (data?.profiles ?? []).filter(isReadable);
  const underLimit = !!data?.canSave && (data?.profiles.length ?? 0) < (data?.max ?? 0);
  /** Guardar ya falló en este checkout: no se reintenta en cada clic; se paga con lo tecleado, solo esta vez. */
  const [saveFailed, setSaveFailed] = useState(false);
  const canSaveNew = underLimit && !saveFailed;
  /** Se podría guardar, pero ya hay el máximo de perfiles en el ámbito: sin casilla, con una nota. */
  const atLimit = !!data?.canSave && !underLimit;
  const first = profiles.find((p) => p.isDefault) ?? profiles[0] ?? null;

  const [mode, setMode] = useState<Mode>(first ? 'saved' : 'new');
  const [selectedId, setSelectedId] = useState<string | null>(first?.id ?? null);
  /** El último perfil guardado aquí, hasta que la lista releída lo incluya. */
  const [known, setKnown] = useState<ReadableProfile | null>(null);
  const [values, setValues] = useState<ProfileData>(() => fromPrefill(prefill));
  const [save, setSave] = useState(false);
  const [errors, setErrors] = useState<ProfileErrors>({});
  const [rejected, setRejected] = useState<RejectedField | null>(null);
  const [savedInvalid, setSavedInvalid] = useState(false);
  const [listOpen, setListOpen] = useState(false);
  const [focus, setFocus] = useState<keyof ProfileData | null>(null);

  const selected = profiles.find((p) => p.id === selectedId) ?? (known && known.id === selectedId ? known : null);
  // un perfil que desapareció (borrado desde otra pestaña): se sigue con el formulario
  const current: Mode = (mode === 'saved' || mode === 'edit') && !selected ? 'new' : mode;

  // el pedido rechazó un dato (se marca en el mismo render, abajo): si venía de un perfil guardado, ese perfil se abre en edición
  const payField = payRejected?.kind === 'identification' ? 'identification' : payRejected?.field ?? null;
  // un rechazo nuevo se atiende una sola vez, en el mismo render (sin esperar a un efecto): foco al campo y, desde la tarjeta, edición
  const [seenRejection, setSeenRejection] = useState<CheckoutError | null>(null);
  if (payRejected !== seenRejection) {
    setSeenRejection(payRejected);
    if (payField) {
      if (current === 'saved' && selected) { setValues(selected.data); setMode('edit'); }
      setFocus(payField);
    }
  }

  const reset = (next: Mode) => {
    setErrors({});
    setRejected(null);
    setSavedInvalid(false);
    setListOpen(false);
    setMode(next);
  };

  const actions = {
    choose: (id: string) => { setSelectedId(id); reset('saved'); },
    edit: () => { if (selected) { setValues(selected.data); reset('edit'); setFocus('idType'); } },
    cancelEdit: () => reset('saved'),
    // «Usar otros datos»: formulario en blanco con la casilla SIN marcar (guardar exige marcarla: consentimiento explícito)
    useOther: () => { setValues(fromPrefill(undefined)); setSave(false); reset('new'); setFocus('idType'); },
    // desde la edición: pagar con lo tecleado sin tocar el perfil guardado
    useEditedOnce: () => reset('once'),
    useSaved: () => { if (!selected && first) setSelectedId(first.id); reset('saved'); },
    toggleList: () => setListOpen((v) => !v),
    focused: () => setFocus(null),
    setSave,
    /** Al cambiar la identificación, el tipo sigue al reconocido (un RUC de 13 dígitos no deja «Cédula» elegido por error). */
    change: (next: ProfileData) => setValues((prev) => {
      if (next.identification === prev.identification) return next;
      const kind = ecuadorIdKind(next.identification.trim());
      return kind ? { ...next, idType: kind.startsWith('RUC') ? 'RUC' : 'CEDULA' } : next;
    }),
  };

  const apply = (r: { errors: ProfileErrors; rejected: RejectedField | null }) => {
    setErrors(r.errors);
    setRejected(r.rejected);
    setFocus(r.rejected ?? firstError(r.errors));
  };
  const remember = (p: ReadableProfile) => {
    setKnown(p);
    setSelectedId(p.id);
    setSave(false);
    reset('saved');
    // la lista se relee sin esperar: el pago no se retrasa por ella
    void qc.invalidateQueries({ queryKey: [...billingProfilesKey] });
  };

  /**
   * Valida y, si procede, guarda o actualiza el perfil antes de pagar (spec §5.3). `null` = no se paga (datos que no pasan la validación,
   * del cliente o del servidor, con el error en su campo). Si guardar falla por otra cosa el pago sigue y se avisa, y en este checkout ya
   * no se reintenta (los clics siguientes pagan con lo tecleado, solo esta vez); si el perfil editado ya no existe (404), se paga con los
   * datos de la pantalla solo esta vez. Tras guardar se paga con los datos tal como los guardó el servidor (normalizados): son los mismos
   * que mandará el clic siguiente desde la tarjeta, así cerrar y reabrir el Paybox reabre el mismo pedido en lugar de crear otro.
   */
  const prepare = async (): Promise<PreparedPayment | null> => {
    setErrors({});
    setRejected(null);
    if (current === 'saved' && selected) {
      const found = validateProfileData(selected.data);
      if (firstError(found)) {
        // perfil que ya no pasa la validación (reglas nuevas, dato antiguo): se abre en edición con el error, en lugar de fallar al pagar
        setValues(selected.data);
        reset('edit');
        setSavedInvalid(true);
        apply({ errors: found, rejected: null });
        return null;
      }
      return { payer: toPayer(selected.data), notice: null };
    }
    const typed = trimProfileData(values);
    const found = validateProfileData(typed);
    if (firstError(found)) { apply({ errors: found, rejected: null }); return null; }
    const payer = toPayer(typed);
    if (current === 'edit' && selected && !saveFailed) {
      try {
        // la etiqueta se conserva; sin `isDefault` el predeterminado no se toca
        const saved = await billingProfilesApi.update(selected.id, { ...typed, label: selected.label });
        remember(saved);
        return { payer: toPayer(saved.data), notice: null };
      } catch (e) {
        if (isApiError(e) && e.status === 404) { reset('once'); return { payer, notice: 'profileGone' }; }
        const r = profileRejection(e);
        if (r) { apply(r); return null; }
        setSaveFailed(true);
        reset('once');
        return { payer, notice: 'profileNotSaved' };
      }
    }
    if (current === 'new' && save && canSaveNew && scope) {
      try {
        const saved = await billingProfilesApi.create({ ...typed, scope, consent: true });
        remember(saved);
        return { payer: toPayer(saved.data), notice: null };
      } catch (e) {
        const r = profileRejection(e);
        if (r) { apply(r); return null; }
        setSaveFailed(true);
        return { payer, notice: 'profileNotSaved' };
      }
    }
    return { payer, notice: null };
  };

  // lo que rechazó el pedido manda mientras dure ese error (el hook lo quita al volver a enviar)
  const shownErrors: ProfileErrors = payField === 'identification' ? { ...errors, identification: 'identification' } : errors;
  const shownRejected = payField && payField !== 'identification' ? payField : rejected;
  return { scope, mode: current, profiles, selected, values, save, canSaveNew, atLimit, saveFailed, errors: shownErrors, rejected: shownRejected, savedInvalid, listOpen, focus, actions, prepare };
}

export type BillingDetails = ReturnType<typeof useBillingDetails>;

export interface BillingSectionProps {
  billing: BillingDetails;
  tenantName: string;
  disabled: boolean;
  /** Con PayPal disponible para este producto: la pista para quien no tiene cédula ni RUC lo elige. */
  onPayWithPayPal: (() => void) | null;
  /**
   * Alta pública de membresía con PayPal configurado (aquí solo se paga con PagoPlux): la pista enlaza a `/unirse`, donde se elige PayPal.
   * Navegación completa (`<a href>`): la CSP de pago no sale de `/pagar`.
   */
  payPalAtJoinHref?: string | null;
}

/** «Datos de facturación» del checkout con PagoPlux. Sin botón propio: el botón de pago de la vista llama a `billing.prepare()`. */
export function BillingSection({ billing, tenantName, disabled, onPayWithPayPal, payPalAtJoinHref = null }: BillingSectionProps) {
  const t = useTranslations('pagar');
  const tp = useTranslations('billingProfiles');
  const { mode, selected, profiles, actions } = billing;
  const messages: Partial<Record<keyof ProfileData, string>> = billing.rejected ? { [billing.rejected]: t(`errors.payerField.${billing.rejected}`) } : {};
  const profileName = (p: ReadableProfile) => p.label ?? p.data.name;
  const hasSaved = profiles.length > 0 || selected !== null;

  // el foco va al campo pendiente cuando ya está en pantalla y habilitado (abrir un perfil en edición lo monta; guardar lo deshabilita)
  useEffect(() => {
    if (!billing.focus || disabled) return;
    const el = document.getElementById(`pagar-${billing.focus}`);
    if (el) { el.focus(); actions.focused(); }
  }, [billing.focus, mode, disabled, actions]);

  return (
    <section aria-labelledby="pagar-billing-title" className="grid gap-6">
      <div className="grid gap-1">
        <h2 id="pagar-billing-title" className="text-sm font-semibold text-fg-primary">{t('billing.title')}</h2>
        <p className="text-xs text-fg-muted">{billing.scope === null || mode === 'once' ? t('billing.onceHelp') : t('billing.help')}</p>
      </div>

      {mode === 'saved' && selected ? (
        <div className="grid gap-5">
          <div className="flex flex-wrap items-start justify-between gap-x-6 gap-y-3 rounded-lg border border-border-subtle p-6 text-sm">
            <div className="grid min-w-0 gap-1">
              <p className="font-medium break-words text-fg-primary">{selected.data.name}</p>
              <p className="text-fg-muted tabular-nums">{tp(`idTypes.${selected.data.idType}`)} {maskIdentification(selected.data.identification)}</p>
              <p className="break-all text-fg-muted">{selected.data.email}</p>
            </div>
            <div className="flex gap-2">
              <Button variant="ghost" size="sm" aria-expanded={billing.listOpen} aria-controls="pagar-profiles" disabled={disabled} onClick={actions.toggleList}>{t('billing.change')}</Button>
              <Button variant="ghost" size="sm" disabled={disabled} onClick={actions.edit}>{t('billing.edit')}</Button>
            </div>
          </div>
          {billing.listOpen ? (
            <div id="pagar-profiles" className="grid gap-5">
              {profiles.length > 1 ? (
                <RadioGroup aria-label={t('billing.savedList')} value={selected.id} onValueChange={actions.choose}
                  options={profiles.map((p) => ({ value: p.id, label: profileName(p), description: `${maskIdentification(p.data.identification)} · ${p.data.email}${p.isDefault ? ` · ${t('billing.default')}` : ''}` }))} />
              ) : null}
              <div className="flex flex-wrap gap-x-4 gap-y-2">
                <Button variant="secondary" size="sm" disabled={disabled} onClick={actions.useOther}>{t('billing.useOther')}</Button>
              </div>
            </div>
          ) : null}
        </div>
      ) : (
        <div className="grid gap-6">
          {billing.savedInvalid ? <Alert tone="warning">{t('billing.savedInvalid')}</Alert> : null}
          <BillingFields idPrefix="pagar" values={billing.values} errors={billing.errors} messages={messages} disabled={disabled} onChange={actions.change} />
          {onPayWithPayPal ? (
            <p className="text-xs text-fg-muted">
              {t('billing.foreign')}{' '}
              <button type="button" disabled={disabled} onClick={onPayWithPayPal} className="font-medium text-fg-link underline-offset-2 hover:underline focus-visible:focus-ring rounded-xs">{t('billing.foreignAction')}</button>
            </p>
          ) : payPalAtJoinHref ? (
            <p className="text-xs text-fg-muted">
              {t('billing.foreign')}{' '}
              <a href={payPalAtJoinHref} className="font-medium text-fg-link underline-offset-2 hover:underline focus-visible:focus-ring rounded-xs">{t('billing.foreignMembershipAction')}</a>
            </p>
          ) : null}
          {mode === 'new' && billing.canSaveNew ? (
            <Checkbox id="pagar-save" checked={billing.save} onCheckedChange={actions.setSave} disabled={disabled} label={t('billing.save')}
              description={billing.scope === 'PERSONAL' ? t('billing.consentPersonal') : t('billing.consentInstitution', { tenant: tenantName })} />
          ) : null}
          {mode === 'new' && billing.atLimit ? (
            <p className="text-xs text-fg-muted">{t(billing.scope === 'PERSONAL' ? 'billing.limitReachedPersonal' : 'billing.limitReachedInstitution')}</p>
          ) : null}
          {mode === 'edit' && !billing.saveFailed ? <p className="text-xs text-fg-muted">{t('billing.editingHelp')}</p> : null}
          {(mode === 'edit' || (mode !== 'saved' && hasSaved)) ? (
            <div className="flex flex-wrap gap-x-4 gap-y-2">
              {mode === 'edit' ? (
                <>
                  <Button variant="secondary" size="sm" disabled={disabled} onClick={actions.useEditedOnce}>{t('billing.useEditedOnce')}</Button>
                  <Button variant="ghost" size="sm" disabled={disabled} onClick={actions.cancelEdit}>{t('billing.cancelEdit')}</Button>
                </>
              ) : <Button variant="secondary" size="sm" disabled={disabled} onClick={actions.useSaved}>{t('billing.useSaved')}</Button>}
            </div>
          ) : null}
        </div>
      )}
    </section>
  );
}
