'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, PasswordInput } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';
import { goToPayPal } from '@/lib/membership/approval';
import type { JoinProvider } from '@/lib/membership/types';
import { goToCheckout } from '@/lib/pagoplux/checkout-url';

const schema = z.object({
  displayName: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(120, 'tooLong')),
  email: z.email('emailInvalid'),
  password: z.string().check(z.minLength(8, 'passwordShort'), z.maxLength(128, 'tooLong')),
});
const LOCAL_ERRORS = new Set(['required', 'tooLong', 'emailInvalid', 'passwordShort']);

/**
 * Alta pública: crea la cuenta (PENDING) y lleva a PayPal, o pide confirmar el correo si la membresía es gratuita. Los medios que hay los dicen
 * `pagoPluxEnabled` y `paypalConfigured` (vista pública): con ambos (de pago) dos acciones, «Pagar con PagoPlux» (principal) y «Pagar con
 * PayPal»; solo PagoPlux, una sola acción que manda `provider: 'PAGOPLUX'` de forma explícita; solo PayPal (o ninguno), el flujo de siempre
 * sin `provider`. La respuesta decide el destino: `payUrl` (ruta de `/pagar`; `checkout`) si viene, si no `approvalUrl` (PayPal; `navigate`),
 * porque un alta retomada puede traer solo `payUrl` aunque se eligiera PayPal.
 */
export function JoinForm({ free, pagoPluxEnabled = false, paypalConfigured = true, navigate = goToPayPal, checkout = goToCheckout }:
  { free: boolean; pagoPluxEnabled?: boolean; paypalConfigured?: boolean; navigate?: (url: string) => void; checkout?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const [sent, setSent] = useState(false);
  const [exists, setExists] = useState(false);
  const offersPagoPlux = !free && pagoPluxEnabled;
  const twoActions = offersPagoPlux && paypalConfigured;
  const pagoPluxOnly = offersPagoPlux && !paypalConfigured;
  // El botón pulsado: la ref la lee `mutate` (el envío ocurre en el mismo clic, antes de otro render) y el estado pinta su espera.
  const provider = useRef<JoinProvider | undefined>(undefined);
  const [picked, setPicked] = useState<JoinProvider | null>(null);
  const pick = (p: JoinProvider) => { provider.current = p; setPicked(p); };
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { displayName: '', email: '', password: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      setExists(false);
      // Solo PagoPlux: el medio va explícito aunque no se pulse el botón (p. ej. Enter en un campo). Solo PayPal: sin `provider`.
      const chosen: JoinProvider | undefined = pagoPluxOnly ? 'PAGOPLUX' : twoActions ? provider.current : undefined;
      try {
        const r = await membershipApi.join({ ...v, locale: locale === 'en' ? 'en' : 'es', ...(chosen ? { provider: chosen } : {}) });
        if (r.confirmationSent) setSent(true);
        else if (r.payUrl) checkout(r.payUrl);
        else if (r.approvalUrl) navigate(r.approvalUrl);
        else throw new Error('approvalUrl');
      } catch (e) {
        if (isApiError(e)) {
          // Con PagoPlux elegido, el 409 puede ser también un alta de PayPal en curso de menos de 15 minutos: se explica qué hacer.
          if (e.code === 'MEMBERSHIP_EXISTS') { setExists(true); throw new ApiError(e.status, e.code, chosen === 'PAGOPLUX' ? t('inProgress') : t('exists')); }
          if (e.code === 'MEMBERSHIP_CLOSED') throw new ApiError(e.status, e.code, t('closed'));
          if (e.code === 'RATE_LIMITED') throw new ApiError(e.status, e.code, t('tooMany'));
          if (e.code === 'PAYPAL_NOT_CONFIGURED' && offersPagoPlux) throw new ApiError(e.status, e.code, t('paypalUnavailable'));
          if (e.code === 'PAYPAL_ERROR' || e.code === 'PAYPAL_NOT_CONFIGURED') throw new ApiError(e.status, e.code, t('paypalError'));
        }
        throw e;
      }
    },
  });
  if (sent) return <Alert tone="success" title={t('checkEmailTitle')}>{t('checkEmail')}</Alert>;
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (m && LOCAL_ERRORS.has(m) ? t(`errors.${m}` as 'errors.required') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger" action={exists ? <Link href="/login">{t('signIn')}</Link> : undefined}>{formError}</Alert> : null}
      <Field htmlFor="join-name" label={t('name')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
        <Input id="join-name" autoComplete="name" {...register('displayName')} />
      </Field>
      <Field htmlFor="join-email" label={t('email')} error={msg(errors.email?.message)} required requiredLabel={tc('required')}>
        <Input id="join-email" type="email" autoComplete="email" {...register('email')} />
      </Field>
      <Field htmlFor="join-password" label={t('password')} help={t('passwordHelp')} error={msg(errors.password?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="join-password" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('password')} />
      </Field>
      {twoActions ? (
        <div className="grid gap-4">
          <Button type="submit" size="lg" loading={pending && picked === 'PAGOPLUX'} disabled={pending} onClick={() => pick('PAGOPLUX')} className="w-full">{t('payWithPagoPlux')}</Button>
          <Button type="submit" size="lg" variant="secondary" loading={pending && picked === 'PAYPAL'} disabled={pending} onClick={() => pick('PAYPAL')} className="w-full">{t('payWithPaypal')}</Button>
        </div>
      ) : pagoPluxOnly ? (
        <Button type="submit" size="lg" loading={pending} onClick={() => pick('PAGOPLUX')} className="w-full">{t('payWithPagoPlux')}</Button>
      ) : <Button type="submit" size="lg" loading={pending} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>}
      {free ? null : <p className="text-xs text-fg-muted">{twoActions ? t('choiceNote') : pagoPluxOnly ? t('pagoPluxNote') : t('paypalNote')}</p>}
    </form>
  );
}
