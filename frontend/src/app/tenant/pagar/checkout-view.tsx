'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Field, Input } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import { Spinner } from '@/components/ui/spinner';
import { safeReturn } from '@/lib/pagoplux/checkout-url';
import { isValidEcuadorId } from '@/lib/pagoplux/ecuador-id';
import { usePagoPluxCheckout, type CheckoutError } from '@/lib/pagoplux/hooks';
import type { Payer, PaymentPurpose } from '@/lib/pagoplux/types';

export interface CheckoutViewProps {
  purpose: PaymentPurpose;
  /** `ref` del propósito (`<plan>:<periodo>`, código del paquete o id de la suscripción de membresía). */
  purposeRef: string;
  /** Ruta interna de regreso; se vuelve a pasar por `safeReturn`. */
  returnTo: string;
  /** Nonce de la CSP del documento (proxy → `tenantRequest()`). */
  nonce: string;
  signedIn: boolean;
  prefill?: Partial<Payer>;
  /** Pedido del parámetro `intent` de la URL (UUID validado en la página): se reanuda su consulta en lugar de mostrar el formulario. */
  resumeIntent?: string;
  pollMs?: number;
  pollTimeoutMs?: number;
  openTimeoutMs?: number;
}

type PayerField = keyof Payer;
type ErrorKey = 'required' | 'tooLong' | 'emailInvalid' | 'identification';
const FIELDS: readonly PayerField[] = ['identification', 'name', 'phone', 'address', 'email'];
/** Los mismos topes que `PayerBody` del backend. */
const MAX: Record<PayerField, number> = { identification: 20, name: 100, phone: 20, address: 200, email: 254 };
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const AUTOCOMPLETE: Record<PayerField, string> = { identification: 'off', name: 'name', phone: 'tel', address: 'street-address', email: 'email' };

/** Solo recorta: el backend sanea la descripción y valida el resto. */
function trimmed(v: Payer): Payer {
  return { identification: v.identification.trim(), name: v.name.trim(), phone: v.phone.trim(), address: v.address.trim(), email: v.email.trim() };
}

function validate(v: Payer): Partial<Record<PayerField, ErrorKey>> {
  const errors: Partial<Record<PayerField, ErrorKey>> = {};
  for (const f of FIELDS) {
    if (!v[f]) errors[f] = 'required';
    else if (v[f].length > MAX[f]) errors[f] = 'tooLong';
  }
  if (!errors.identification && !isValidEcuadorId(v.identification)) errors.identification = 'identification';
  if (!errors.email && !EMAIL.test(v.email)) errors.email = 'emailInvalid';
  return errors;
}

/**
 * Página de pago con PagoPlux (spec §7): datos de facturación → pedido → Paybox. Los datos del pagador solo viven en el estado de este
 * componente (nunca en localStorage/sessionStorage); la URL solo gana el id del pedido (`intent`), para reanudarlo al recargar, y la
 * pestaña solo el `id_transaccion` aún sin reclamar (ver el hook). Éxito, revisión o caducidad los decide el servidor, nunca el callback
 * del Paybox.
 */
export function CheckoutView({ purpose, purposeRef, returnTo, nonce, signedIn, prefill, resumeIntent, pollMs, pollTimeoutMs, openTimeoutMs }: CheckoutViewProps) {
  const t = useTranslations('pagar');
  const tc = useTranslations('common');
  const back = safeReturn(returnTo);
  const { phase, error, notice, manualOpen, submit, open, restart } = usePagoPluxCheckout({ purpose, ref: purposeRef, nonce, signedIn, resumeIntent, pollMs, pollTimeoutMs, openTimeoutMs });
  const [values, setValues] = useState<Payer>({
    identification: prefill?.identification ?? '', name: prefill?.name ?? '', phone: prefill?.phone ?? '', address: prefill?.address ?? '', email: prefill?.email ?? '',
  });
  const [errors, setErrors] = useState<Partial<Record<PayerField, ErrorKey>>>({});
  const resultRef = useRef<HTMLDivElement>(null);
  const focusForm = useRef(false);
  // con el pedido listo (`ready`) el formulario sigue visible: el Paybox se abre solo y el mismo botón lo reabre si se cierra
  const showForm = phase === 'form' || phase === 'loading' || phase === 'ready' || (phase === 'error' && error?.kind !== 'timeout');

  // Al cambiar de fase se desmonta lo que tenía el foco (el formulario, «Empezar de nuevo»): el foco pasa al resultado o al primer campo,
  // en lugar de perderse en <body>. Si sigue en un elemento vivo (p. ej. el modal del Paybox) no se toca.
  useEffect(() => {
    if (showForm) {
      if (focusForm.current) {
        focusForm.current = false;
        document.getElementById(`pagar-${FIELDS[0]}`)?.focus();
      }
      return;
    }
    const active = document.activeElement;
    if (active && active !== document.body && active.isConnected) return;
    resultRef.current?.focus();
  }, [phase, showForm]);

  // un 422 que nombra un dato del pagador: el foco va a ese campo, que la vista marca como inválido
  const rejectedField = error?.kind === 'identification' ? 'identification' : error?.kind === 'invalid' ? error.field : undefined;
  useEffect(() => {
    if (phase === 'error' && rejectedField) document.getElementById(`pagar-${rejectedField}`)?.focus();
  }, [phase, rejectedField]);

  const startAgain = () => {
    focusForm.current = true;
    restart();
  };

  const onSubmit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const payer = trimmed(values);
    const found = validate(payer);
    setErrors(found);
    const first = FIELDS.find((f) => found[f]);
    if (first) {
      document.getElementById(`pagar-${first}`)?.focus();
      return;
    }
    void submit(payer);
  };

  const fieldError = (f: PayerField) => {
    const key = errors[f] ?? (f === 'identification' && error?.kind === 'identification' ? 'identification' : undefined);
    if (key) return t(`errors.${key}`);
    return error?.kind === 'invalid' && error.field === f ? t(`errors.payerField.${error.field}`) : undefined;
  };
  // con el pedido listo, el único error posible es un `onAuthorize` sin `succeeded` (`callback`): se avisa y el formulario sigue igual
  const errorAlert = (phase === 'error' || phase === 'ready') && error ? (
    <Alert tone="danger" action={error.restartable ? (
      <div className="grid gap-4">
        <p>{t('restartHelp')}</p>
        <Button type="button" variant="secondary" size="md" onClick={startAgain}>{t('restart')}</Button>
      </div>
    ) : undefined}>{errorMessage(t, error)}</Alert>
  ) : null;

  return (
    <div className="grid gap-8">
      <Alert tone="info">{t('spanishOnly')}</Alert>
      {showForm ? errorAlert : null}
      {notice ? <Alert tone={notice === 'pendingResumed' ? 'warning' : 'info'}>{t(`notices.${notice}`)}</Alert> : null}

      {showForm ? (
        <form onSubmit={onSubmit} noValidate aria-labelledby="pagar-billing" className="grid gap-7">
          <div className="grid gap-2">
            <h2 id="pagar-billing" className="text-sm font-semibold text-fg-primary">{t('billingTitle')}</h2>
            <p className="text-xs text-fg-muted">{t('billingHelp')}</p>
          </div>
          {FIELDS.map((f) => (
            <Field key={f} htmlFor={`pagar-${f}`} label={t(f)} help={f === 'identification' ? t('identificationHelp') : undefined} error={fieldError(f)} required requiredLabel={tc('required')}>
              <Input id={`pagar-${f}`} type={f === 'email' ? 'email' : f === 'phone' ? 'tel' : 'text'} inputMode={f === 'identification' ? 'numeric' : undefined}
                autoComplete={AUTOCOMPLETE[f]} maxLength={MAX[f] + 10} value={values[f]} disabled={phase === 'loading'}
                onChange={(e) => setValues((v) => ({ ...v, [f]: e.target.value }))} />
            </Field>
          ))}
          <Button type="submit" size="lg" loading={phase === 'loading'} className="w-full">{t('continue')}</Button>
        </form>
      ) : null}
      {/* respaldo: el Paybox no pintó su ventana tras el clic programado; se abre con un clic de la persona */}
      {phase === 'ready' && manualOpen ? (
        <div className="grid gap-5">
          <p className="text-sm text-fg-default">{t('ready')}</p>
          <Button type="button" size="lg" onClick={open} className="w-full">{t('pay')}</Button>
        </div>
      ) : null}

      {phase === 'loading' ? <p className="sr-only" role="status">{t('loading')}</p> : null}
      {showForm ? null : (
        // destino del foco cuando el formulario desaparece: lo que la página dice ahora del pago
        <div ref={resultRef} tabIndex={-1} className="grid gap-8 outline-none">
          {errorAlert}
          {phase === 'resuming' ? (
            <div role="status" className="flex items-start gap-4 text-sm text-fg-default">
              <Spinner className="mt-0.5" />
              <p>{t('resuming')}</p>
            </div>
          ) : null}
          {phase === 'processing' ? (
            <div role="status" className="flex items-start gap-4 text-sm text-fg-default">
              <Spinner className="mt-0.5" />
              <p>{t('processing')}</p>
            </div>
          ) : null}
          {phase === 'paid' ? <Alert tone="success" title={t('paidTitle')}>{t('paid')}</Alert> : null}
          {phase === 'review' ? <Alert tone="warning" title={t('reviewTitle')}>{t('review')}</Alert> : null}
          {phase === 'expired' ? <Alert tone="warning" title={t('expiredTitle')}>{t('expired')}</Alert> : null}
          {phase === 'verifying' ? <Alert tone="warning" title={t('verifyingTitle')}>{t('verifying')}</Alert> : null}
        </div>
      )}

      {/* Anclas del Paybox (guía de PagoPlux): el modal se pinta en #modalPaybox y el script vigila #pay. Fuera del formulario: #pay no envía nada. */}
      <div id="modalPaybox" />
      <button id="pay" type="submit" hidden aria-hidden="true" tabIndex={-1} />

      {/* Navegación completa a propósito: la CSP de pago es la de este documento y no debe acompañar al resto de la aplicación. */}
      <a href={back} className={buttonVariants({ variant: 'secondary', size: 'md' })}>{t('back')}</a>
    </div>
  );
}

function errorMessage(t: ReturnType<typeof useTranslations<'pagar'>>, error: CheckoutError): string {
  if (error.kind === 'rateLimited' && error.retryAfterSeconds) return t('errors.rateLimitedWait', { seconds: error.retryAfterSeconds });
  if (error.kind === 'invalid' && error.field) return t(`errors.payerField.${error.field}`);
  return t(`errors.${error.kind}`);
}
