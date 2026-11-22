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
 * Datos que <PagarPage> entrega a la vista del checkout. `pollMs`, `pollTimeoutMs` y `openTimeoutMs` se pasan tal cual a
 * <usePagoPluxCheckout> (las pruebas los acortan).
 */
export interface CheckoutViewProps {
  purpose: PaymentPurpose;
  /** `ref` del propósito (`<plan>:<periodo>`, código del paquete o id de la suscripción de membresía). */
  purposeRef: string;
  /** Ruta interna de regreso; se vuelve a pasar por `safeReturn`. */
  returnTo: string;
  /** Nonce de la CSP del documento (proxy → `tenantRequest()`). */
  nonce: string;
  signedIn: boolean;
  locale: string;
  /** Nombre de la institución, para el texto del consentimiento al guardar los datos. */
  tenantName: string;
  summary: CheckoutSummary;
  /** Medios configurados con su disponibilidad (la membresía: solo PagoPlux). */
  methods: CheckoutMethod[];
  /** Perfiles guardados del ámbito; `null` sin ámbito o si no se pudieron leer (checkout sin perfiles). */
  profiles: ProfileListing | null;
  scope: ProfileScope | null;
  prefill?: Partial<ProfileData>;
  /** Pedido del parámetro `intent` de la URL (UUID validado en la página): se reanuda su consulta en lugar de mostrar el formulario. */
  resumeIntent?: string;
  /** Solo `PLAN`: fuente del plan de pago vigente; con PayPal se explica el cambio (crédito y primer cobro). `null`/ausente: sin plan de pago. */
  currentPlanSource?: SubscriptionSource | null;
  /** Solo `MEMBERSHIP` sin sesión: PayPal está configurado (se elige en `/unirse`): la pista para quien no tiene cédula ni RUC enlaza allí. */
  membershipPayPal?: boolean;
  pollMs?: number;
  pollTimeoutMs?: number;
  openTimeoutMs?: number;
}

/**
 * Constant: NAVIGATION_HOLD_MS
 *
 * Tras `location.assign` el navegador aún tarda en salir: el botón sigue ocupado ese rato para que un segundo clic no repita el checkout.
 */
const NAVIGATION_HOLD_MS = 5000;
/**
 * Constant: JOIN_PATH
 *
 * Alta pública: quien no tiene cédula ni RUC vuelve aquí a elegir PayPal. Con sesión (renovación o alta con sesión) el medio ya quedó
 * fijado en la suscripción y no hay pista.
 */
const JOIN_PATH = '/unirse';
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
/**
 * Function: noSubscription
 *
 * El medio recordado no cambia mientras la página está abierta: no hay a qué suscribirse.
 */
const noSubscription = () => () => {};

/**
 * Function: planOf
 *
 * `<plan>:<periodo>` → código y periodo (el backend valida ambos).
 */
function planOf(ref: string): { planCode: string; period: SubscriptionPeriod } {
  const i = ref.lastIndexOf(':');
  return { planCode: ref.slice(0, i), period: ref.slice(i + 1) as SubscriptionPeriod };
}

/**
 * Function: CheckoutView
 *
 * Checkout único (spec §5.2): resumen, medio de pago, datos de facturación y un solo botón. Con PagoPlux un clic valida, guarda el perfil
 * si se pidió, crea el pedido y abre el Paybox (el hook); con PayPal llama al checkout de siempre y navega a su `approveUrl`. Los datos
 * del pagador solo viven en memoria (y, con consentimiento, cifrados en el servidor); la URL lleva solo el id del pedido. Éxito, revisión
 * o caducidad los decide el servidor, nunca el callback del Paybox.
 *
 * El medio elegido es el que la persona marcó o, si no, el último usado en este navegador (<lastProvider>) cuando sigue disponible, y si no
 * el primero disponible. Con PayPal, la URL de aprobación solo se acepta si es `https://`.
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
  // el último medio usado en este navegador, si está disponible para esta compra; si no, el primero disponible (PagoPlux por delante).
  // Se lee tras hidratar: el servidor no conoce el almacenamiento del navegador.
  const remembered = useSyncExternalStore(noSubscription, lastProvider, () => null);
  const [chosen, setProvider] = useState<CheckoutProvider | null>(null);
  const provider = chosen ?? (available.some((m) => m.provider === remembered) ? remembered : available[0]?.provider ?? null);
  /** Guardando el perfil (antes de crear el pedido) o saliendo hacia PayPal; `busyRef` cubre además la creación del pedido. */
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

  // Al cambiar de fase se desmonta lo que tenía el foco (el formulario, «Empezar de nuevo»): el foco pasa al resultado o al formulario, en
  // lugar de perderse en <body>. Si sigue en un elemento vivo (p. ej. el modal del Paybox) no se toca.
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
      // la aprobación solo puede ir a una URL https (PayPal); cualquier otra cosa es una respuesta inesperada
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
    // recordar el medio solo tiene sentido si había dónde elegir
    if (purpose !== 'MEMBERSHIP' && available.length > 1) rememberProvider('PAGOPLUX');
    await submit(prepared.payer);
  };

  const onSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    // doble clic o Enter repetido mientras se guarda el perfil, se crea el pedido o se abre la ventana del Paybox: un solo perfil, un solo
    // pedido y un solo clic en #pay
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

  /** Otro medio: el error de un intento con PayPal ya no habla de lo que hay en pantalla. */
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
    // sin previsualización no se promete crédito ni fecha: PayPal muestra el cobro antes de aprobarlo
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
          // ningún medio disponible para esta compra: el resumen, el motivo y «Volver», sin formulario ni botón de pago
          <MethodPicker methods={methods} value={null} onChange={setProvider} />
        ) : (
          // destino del foco cuando el formulario desaparece: lo que la página dice ahora del pago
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
