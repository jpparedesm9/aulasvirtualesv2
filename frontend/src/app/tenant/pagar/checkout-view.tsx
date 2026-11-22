'use client';
import { Lock } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from 'react';
import { Alert, Button } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import type { ProfileData, ProfileListing, ProfileScope } from '@/lib/billing-profiles/types';
import { billingApi } from '@/lib/billing/api';
import { checkoutMessage } from '@/lib/billing/checkout-errors';
import { lastProvider, rememberCheckout, rememberProvider } from '@/lib/billing/checkout-memory';
import type { CheckoutMethod, CheckoutProvider, CheckoutSummary } from '@/lib/billing/checkout-options';
import { useChangePreview } from '@/lib/billing/hooks';
import { formatUsd } from '@/lib/billing/money';
import type { SubscriptionPeriod, SubscriptionSource } from '@/lib/billing/types';
import { safeReturn } from '@/lib/pagoplux/checkout-url';
import { usePagoPluxCheckout, type CheckoutError } from '@/lib/pagoplux/hooks';
import type { PaymentPurpose } from '@/lib/pagoplux/types';
import { BillingSection, useBillingDetails } from './billing-section';
import { MethodPicker } from './method-picker';
import { OrderSummary } from './order-summary';
import { PaymentResult } from './payment-result';

/**
 * Interface: CheckoutViewProps
 *
 * Data that <PagarPage> hands to the checkout view. `pollMs`, `pollTimeoutMs` and `openTimeoutMs` are passed as-is to
 * <usePagoPluxCheckout> (tests shorten them).
 */
export interface CheckoutViewProps {
  purpose: PaymentPurpose;
  /** Purpose `ref` (`<plan>:<period>`, package code or membership subscription id). */
  purposeRef: string;
  /** Internal return path; it goes through `safeReturn` again. */
  returnTo: string;
  /** CSP nonce of the document (proxy → `tenantRequest()`). */
  nonce: string;
  signedIn: boolean;
  locale: string;
  /** Institution name, for the consent text when saving the data. */
  tenantName: string;
  summary: CheckoutSummary;
  /** Configured methods with their availability (membership: PagoPlux only). */
  methods: CheckoutMethod[];
  /** Saved profiles of the scope; `null` without a scope or if they could not be read (checkout without profiles). */
  profiles: ProfileListing | null;
  scope: ProfileScope | null;
  prefill?: Partial<ProfileData>;
  /** Order from the `intent` URL parameter (UUID validated in the page): its lookup is resumed instead of showing the form. */
  resumeIntent?: string;
  /** `PLAN` only: source of the current payment plan; with PayPal the change is explained (credit and first charge). `null`/absent: no payment plan. */
  currentPlanSource?: SubscriptionSource | null;
  /** `MEMBERSHIP` without a session only: PayPal is configured (chosen at `/unirse`): the hint for people with no cédula or RUC links there. */
  membershipPayPal?: boolean;
  pollMs?: number;
  pollTimeoutMs?: number;
  openTimeoutMs?: number;
}

/**
 * Constant: NAVIGATION_HOLD_MS
 *
 * After `location.assign` the browser still takes a moment to leave: the button stays busy for that time so a second click does not repeat the checkout.
 */
const NAVIGATION_HOLD_MS = 5000;
/**
 * Constant: JOIN_PATH
 *
 * Public sign-up: whoever has no cédula or RUC comes back here to choose PayPal. With a session (renewal or sign-up with a session) the method
 * is already fixed on the subscription and there is no hint.
 */
const JOIN_PATH = '/unirse';
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
/**
 * Function: noSubscription
 *
 * The remembered method does not change while the page is open: there is nothing to subscribe to.
 */
const noSubscription = () => () => {};

/**
 * Function: planOf
 *
 * `<plan>:<period>` → code and period (the backend validates both).
 */
function planOf(ref: string): { planCode: string; period: SubscriptionPeriod } {
  const i = ref.lastIndexOf(':');
  return { planCode: ref.slice(0, i), period: ref.slice(i + 1) as SubscriptionPeriod };
}

/**
 * Function: CheckoutView
 *
 * Single checkout (spec §5.2): summary, payment method, billing data and a single button. With PagoPlux one click validates, saves the profile
 * if requested, creates the order and opens the Paybox (the hook); with PayPal it calls the usual checkout and navigates to its `approveUrl`. The
 * payer's data lives only in memory (and, with consent, encrypted on the server); the URL carries only the order id. Success, review
 * or expiry are decided by the server, never by the Paybox callback.
 *
 * The chosen method is the one the person selected or, failing that, the last one used in this browser (<lastProvider>) when it is still available, and otherwise
 * the first available one. With PayPal, the approval URL is only accepted if it is `https://`.
 *
 * Parameters:
 *
 *    props - <CheckoutViewProps>.
 */
export function CheckoutView(props: CheckoutViewProps) {
  const { purpose, purposeRef, returnTo, nonce, signedIn, locale, tenantName, summary, methods, profiles, scope, prefill, resumeIntent, currentPlanSource } = props;
  const t = useTranslations('pagar');
  const format = useFormatter();
  const back = safeReturn(returnTo);
  const { phase, error, notice, manualOpen, opening: payboxOpening, submit, restart } = usePagoPluxCheckout({
    purpose, ref: purposeRef, nonce, signedIn, resumeIntent, pollMs: props.pollMs, pollTimeoutMs: props.pollTimeoutMs, openTimeoutMs: props.openTimeoutMs,
  });
  const available = methods.filter((m) => m.available);
  // the last method used in this browser, if available for this purchase; otherwise the first available one (PagoPlux first).
  // It is read after hydration: the server does not know the browser's storage.
  const remembered = useSyncExternalStore(noSubscription, lastProvider, () => null);
  const [chosen, setProvider] = useState<CheckoutProvider | null>(null);
  const provider = chosen ?? (available.some((m) => m.provider === remembered) ? remembered : available[0]?.provider ?? null);
  /** Saving the profile (before creating the order) or leaving for PayPal; `busyRef` also covers the order creation. */
  const [busy, setBusy] = useState<'saving' | 'paypal' | null>(null);
  const busyRef = useRef(false);
  const alive = useRef(true);
  const [profileNotice, setProfileNotice] = useState<'profileNotSaved' | 'profileGone' | null>(null);
  const [payPalError, setPayPalError] = useState<string | null>(null);
  const resultRef = useRef<HTMLDivElement>(null);
  const focusAfter = useRef<'form' | 'pay' | null>(null);
  const showForm = phase === 'form' || phase === 'loading' || phase === 'ready' || (phase === 'error' && error?.kind !== 'timeout');
  const payRejected: CheckoutError | null = phase === 'error' && error && (error.kind === 'identification' || (error.kind === 'invalid' && error.field)) ? error : null;
  const billing = useBillingDetails({ scope, profiles, prefill, payRejected });
  const plan = purpose === 'PLAN' ? planOf(purposeRef) : null;
  const preview = useChangePreview(plan && provider === 'PAYPAL' && currentPlanSource ? plan : null);
  const date = (iso: string) => format.dateTime(new Date(iso), { dateStyle: 'medium' });

  useEffect(() => {
    alive.current = true;
    return () => { alive.current = false; };
  }, []);

  // When the phase changes, whatever had focus is unmounted (the form, «Empezar de nuevo»): focus moves to the result or the form, instead of
  // being lost on <body>. If it is still on a live element (e.g. the Paybox modal) it is left alone.
  useEffect(() => {
    if (showForm) {
      const target = focusAfter.current;
      focusAfter.current = null;
      if (target === 'form') (document.getElementById('pagar-idType') ?? document.getElementById('pagar-submit'))?.focus();
      if (target === 'pay') document.getElementById('pagar-submit')?.focus();
      return;
    }
    const active = document.activeElement;
    if (active && active !== document.body && active.isConnected) return;
    resultRef.current?.focus();
  }, [phase, showForm, provider]);

  const startAgain = () => {
    focusAfter.current = 'form';
    restart();
  };

  const payWithPayPal = async () => {
    setPayPalError(null);
    setBusy('paypal');
    try {
      const res = plan ? await billingApi.checkout(plan.planCode, plan.period) : await billingApi.packCheckout(purposeRef);
      // approval can only go to an https URL (PayPal); anything else is an unexpected response
      if (!/^https:\/\//i.test(res.approveUrl)) throw new Error('approveUrl');
      rememberCheckout({ purpose, ref: purposeRef });
      rememberProvider('PAYPAL');
      window.location.assign(res.approveUrl);
      await sleep(NAVIGATION_HOLD_MS);
    } catch (e) {
      if (!alive.current) return;
      setPayPalError(checkoutMessage(e, {
        prepaid: (d) => t('paypalErrors.prepaid', { date: d }), blocked: t('paypalErrors.blocked'), rateLimited: t('paypalErrors.rateLimited'),
        notConfigured: t('paypalErrors.notConfigured'), paypalError: t('paypalErrors.paypalError'), generic: t('paypalErrors.generic'),
      }, { date }));
    }
  };

  const payWithPagoPlux = async () => {
    setBusy('saving');
    const prepared = await billing.prepare();
    if (alive.current) setBusy(null);
    if (!prepared) return;
    setProfileNotice(prepared.notice);
    // remembering the method only makes sense if there was somewhere to choose
    if (purpose !== 'MEMBERSHIP' && available.length > 1) rememberProvider('PAGOPLUX');
    await submit(prepared.payer);
  };

  const onSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    // double click or repeated Enter while the profile is being saved, the order is created or the Paybox window opens: a single profile, a single
    // order and a single click on #pay
    if (busyRef.current || !provider || payboxOpening) return;
    busyRef.current = true;
    setProfileNotice(null);
    setPayPalError(null);
    try {
      await (provider === 'PAYPAL' ? payWithPayPal() : payWithPagoPlux());
    } finally {
      busyRef.current = false;
      if (alive.current) setBusy(null);
    }
  };

  /** Another method: the error from a PayPal attempt no longer speaks about what is on screen. */
  const chooseProvider = (next: CheckoutProvider) => {
    setPayPalError(null);
    setProvider(next);
  };

  const choosePayPal = () => {
    focusAfter.current = 'pay';
    chooseProvider('PAYPAL');
  };

  const working = busy !== null || phase === 'loading' || payboxOpening;
  const errorAlert = (phase === 'error' || phase === 'ready') && error ? (
    <Alert tone="danger" action={error.restartable ? (
      <div className="grid gap-4">
        <p>{t('restartHelp')}</p>
        <Button type="button" variant="secondary" size="md" onClick={startAgain}>{t('restart')}</Button>
      </div>
    ) : undefined}>{errorMessage(t, error)}</Alert>
  ) : null;
  const openByHand = phase === 'ready' && manualOpen && provider === 'PAGOPLUX';
  const payLabel = provider === 'PAYPAL' ? t('pay.paypal') : openByHand ? t('pay.open') : t('pay.pagoPlux', { amount: formatUsd(summary.amountCents, locale) });
  const change = changeText();

  function changeText(): string | null {
    if (!plan || provider !== 'PAYPAL' || !currentPlanSource) return null;
    if (preview.isPending) return t('change.loading');
    // without a preview no credit or date is promised: PayPal shows the charge before approving it
    if (preview.isError || !preview.data) return null;
    const p = preview.data;
    if (p.upgrade) return p.creditCents > 0 ? t('change.upgradeBody', { credit: formatUsd(p.creditCents, locale), date: date(p.firstChargeAt) }) : t('change.upgradeBodyNow');
    if (currentPlanSource === 'PAGOPLUX') return t('change.afterPagoPluxBody', { date: date(p.firstChargeAt) });
    if (currentPlanSource !== 'PAYPAL') return t(currentPlanSource === 'COUPON' ? 'change.afterCouponBody' : 'change.afterManualBody', { date: date(p.firstChargeAt) });
    return t('change.downgradeBody', { date: date(p.firstChargeAt), plan: summary.title });
  }

  return (
    <div className="grid gap-9 lg:grid-cols-[minmax(0,1fr)_minmax(0,20rem)] lg:items-start">
      {/* primero en el documento (en móvil se ve qué se compra antes de pagar); en escritorio, columna fija a la derecha */}
      <div className="min-w-0 lg:sticky lg:top-9 lg:col-start-2 lg:row-start-1">
        <OrderSummary purpose={purpose} summary={summary} provider={provider} locale={locale} />
      </div>

      <div className="grid min-w-0 gap-8 lg:col-start-1 lg:row-start-1">
        {notice ? <Alert tone={notice === 'pendingResumed' ? 'warning' : 'info'}>{t(`notices.${notice}`)}</Alert> : null}
        {showForm && provider ? (
          <form onSubmit={onSubmit} noValidate aria-label={t('title')} className="grid gap-9">
            {errorAlert}
            {profileNotice ? <Alert tone="warning">{t(`billing.${profileNotice}`)}</Alert> : null}
            {payPalError ? <Alert tone="danger">{payPalError}</Alert> : null}
            <div className="grid gap-5">
              <MethodPicker methods={methods} value={provider} onChange={chooseProvider} disabled={working} />
              {change ? <p className="text-sm text-fg-muted">{change}</p> : null}
            </div>
            {provider === 'PAGOPLUX' ? (
              <BillingSection billing={billing} tenantName={tenantName} disabled={working}
                onPayWithPayPal={methods.some((m) => m.provider === 'PAYPAL' && m.available) ? choosePayPal : null}
                payPalAtJoinHref={purpose === 'MEMBERSHIP' && !signedIn && props.membershipPayPal ? JOIN_PATH : null} />
            ) : null}
            <div className="grid gap-4">
              {openByHand ? <p className="text-sm text-fg-default">{t('pay.openHelp')}</p> : null}
              <Button id="pagar-submit" type="submit" size="lg" loading={working} leading={<Lock className="size-icon" strokeWidth={1.75} aria-hidden />} className="w-full">{payLabel}</Button>
              <p className="text-center text-xs text-pretty text-fg-muted">{provider === 'PAGOPLUX' ? t('pay.secure') : t('pay.paypalNote')}</p>
              {provider === 'PAGOPLUX' && locale !== 'es' ? <p className="text-center text-xs text-fg-muted">{t('pay.spanishOnly')}</p> : null}
            </div>
          </form>
        ) : showForm ? (
          // no method available for this purchase: the summary, the reason and «Volver», with no form or pay button
          <MethodPicker methods={methods} value={null} onChange={setProvider} />
        ) : (
          // focus target when the form disappears: what the page now says about the payment
          <div ref={resultRef} tabIndex={-1} className="grid gap-8 outline-none">
            <PaymentResult phase={phase} purpose={purpose} back={back} title={summary.title} errorAlert={errorAlert} onRestart={startAgain} />
          </div>
        )}
        {phase === 'loading' ? <p className="sr-only" role="status">{t('loading')}</p> : null}

        {/* Anclas del Paybox (guía de PagoPlux): el modal se pinta en #modalPaybox y el script vigila #pay. Fuera del formulario: #pay no envía nada. */}
        <div id="modalPaybox" />
        <button id="pay" type="submit" hidden aria-hidden="true" tabIndex={-1} />

        {/* Navegación completa a propósito: la CSP de pago es la de este documento y no debe acompañar al resto de la aplicación. */}
        {phase === 'paid' ? null : <a href={back} className={`${buttonVariants({ variant: 'ghost', size: 'md' })} justify-self-start`}>{t('back')}</a>}
      </div>
    </div>
  );
}

function errorMessage(t: ReturnType<typeof useTranslations<'pagar'>>, error: CheckoutError): string {
  if (error.kind === 'rateLimited' && error.retryAfterSeconds) return t('errors.rateLimitedWait', { seconds: error.retryAfterSeconds });
  if (error.kind === 'invalid' && error.field) return t(`errors.payerField.${error.field}`);
  return t(`errors.${error.kind}`);
}
