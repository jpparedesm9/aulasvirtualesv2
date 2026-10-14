'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useState, type FormEvent } from 'react';
import * as z from 'zod/mini';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, FormMessage,
  Input, PasswordInput, RadioGroup, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { PayPalSettings, PayPalTestResult, SettingView, WebhookRegistration } from '@/lib/api/types';

const schema = z.object({
  mode: z.enum(['sandbox', 'live']),
  clientId: z.string().check(z.trim(), z.maxLength(128)),
  clientSecret: z.string().check(z.trim(), z.maxLength(128)),
  webhookId: z.string().check(z.trim(), z.maxLength(32)),
  productId: z.string().check(z.trim(), z.maxLength(64)),
});
type Values = z.output<typeof schema>;
type Mode = Values['mode'];

const KEY = {
  mode: 'paypal.mode', clientId: 'paypal.client_id', clientSecret: 'paypal.client_secret', webhookId: 'paypal.webhook_id', productId: 'paypal.product_id',
} as const;
const FIELD_OF_KEY: Record<string, keyof Values> = Object.fromEntries(Object.entries(KEY).map(([name, key]) => [key, name as keyof Values]));

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);
const valueOf = (fields: SettingView[], key: string) => (field(fields, key)?.value ?? '').trim();

const defaultsOf = (s: PayPalSettings): Values => ({
  mode: s.mode, clientId: valueOf(s.fields, KEY.clientId), clientSecret: '', webhookId: valueOf(s.fields, KEY.webhookId), productId: valueOf(s.fields, KEY.productId),
});

/**
 * Cambiar el modo o el Client ID cambia de entorno de PayPal: el backend borra producto, planes y webhook (no valen en el otro entorno).
 * Con el primer Client ID aún por guardar no hay nada que reiniciar.
 */
function resetsEnvironment(v: Pick<Values, 'mode' | 'clientId'>, saved: PayPalSettings): boolean {
  const savedClientId = valueOf(saved.fields, KEY.clientId);
  return savedClientId !== '' && (v.mode !== saved.mode || v.clientId.trim() !== savedClientId);
}

/**
 * Solo viaja lo que el administrador tocó (el backend conserva lo omitido y borra un no secreto en blanco, y este formulario es una
 * foto del momento de la carga: reenviar un producto o webhook que otra pestaña guardó después los borraría). `mode` y `clientId`
 * van siempre; el secreto solo si se escribió; `webhookId` y `productId` solo si difieren de lo guardado que muestra el formulario.
 * Si el PUT cambia de entorno se envían vacíos ambos ids: un id explícito del mismo PUT prevalece sobre el reinicio del backend.
 */
function toBody(v: Values, resetting: boolean, saved: PayPalSettings): Record<string, string> {
  const body: Record<string, string> = { mode: v.mode, clientId: v.clientId };
  if (v.clientSecret) body.clientSecret = v.clientSecret;
  const base = defaultsOf(saved);
  if (resetting) {
    body.webhookId = '';
    body.productId = '';
  } else {
    if (v.webhookId.trim() !== base.webhookId) body.webhookId = v.webhookId;
    if (v.productId.trim() !== base.productId) body.productId = v.productId;
  }
  return body;
}

/** Pantalla «PayPal» del portal: modo, credenciales cifradas, prueba de conexión y registro del webhook (spec §4.1 y §7). */
export function PayPalForm({ initial }: { initial: PayPalSettings }) {
  const t = useTranslations('platformPayPal');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  // Lo guardado en el servidor: se actualiza con la respuesta del PUT y del registro del webhook (el formulario no se vuelve a montar).
  const [view, setView] = useState(initial);
  const [result, setResult] = useState<PayPalTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [registering, setRegistering] = useState(false);
  const [registered, setRegistered] = useState<WebhookRegistration | null>(null);
  const [wasReset, setWasReset] = useState(false);
  const [confirming, setConfirming] = useState(false);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: defaultsOf(initial),
    mutate: async (v) => {
      const resetting = resetsEnvironment(v, view);
      try {
        const saved = await api.put<PayPalSettings>('platform/settings/paypal', toBody(v, resetting, view));
        setView(saved);
        setWasReset(resetting);
        setRegistered(null);
        form.reset(defaultsOf(saved));
        return saved;
      } catch (e) {
        // Los 422 de validación llegan con la clave del ajuste («paypal.client_id»); se reparten por campo.
        if (isApiError(e) && Object.keys(e.fieldErrors).length > 0) {
          const byField: Record<string, string> = {};
          for (const [k, m] of Object.entries(e.fieldErrors)) byField[FIELD_OF_KEY[k] ?? k] = m;
          throw new ApiError(e.status, e.code, e.message, byField, e.problem);
        }
        throw e;
      }
    },
    onSuccess: () => {
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;
  const mode = form.watch('mode') as Mode;
  const clientId = form.watch('clientId');
  const envChanged = resetsEnvironment({ mode, clientId }, view);

  // Un resultado de «Probar» deja de valer en cuanto cambia cualquier valor del formulario.
  useEffect(() => {
    const sub = form.watch(() => setResult(null));
    return () => sub.unsubscribe();
  }, [form]);

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      const values = form.getValues();
      setResult(await api.post<PayPalTestResult>('platform/settings/paypal/test', { settings: toBody(values, resetsEnvironment(values, view), view) }));
    } catch (e) {
      const title = isApiError(e) && e.status === 429 ? t('testRateLimited') : e instanceof Error && e.message ? e.message : te('network');
      toast({ title, tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const registerWebhook = async () => {
    setRegistering(true);
    setRegistered(null);
    try {
      const r = await api.post<WebhookRegistration>('platform/settings/paypal/webhook');
      setRegistered(r);
      setWasReset(false);
      setView((v) => ({
        ...v, webhookConfigured: true,
        fields: v.fields.some((f) => f.key === KEY.webhookId)
          ? v.fields.map((f) => (f.key === KEY.webhookId ? { ...f, set: true, value: r.webhookId } : f))
          : [...v.fields, { key: KEY.webhookId, secret: false, set: true, value: r.webhookId, last4: null }],
      }));
      form.setValue('webhookId', r.webhookId);
      router.refresh();
    } catch (e) {
      toast({ title: e instanceof Error && e.message ? e.message : t('registerFailed'), tone: 'danger' });
    } finally {
      setRegistering(false);
    }
  };

  // Con cambios de entorno sin guardar se pide confirmar antes de enviar; el resto de envíos va directo.
  const handleSubmit = (e: FormEvent<HTMLFormElement>) => {
    if (envChanged) {
      e.preventDefault();
      setConfirming(true);
      return undefined;
    }
    return onSubmit(e);
  };

  const secret = field(view.fields, KEY.clientSecret);
  const registerBlocked = !view.configured || envChanged;
  const modeName = t(view.mode === 'live' ? 'modeLiveName' : 'modeSandboxName');

  return (
    <div className="grid max-w-2xl gap-9">
      <Card>
        <CardHeader><CardTitle id="paypal-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="paypal-status-title" className="grid gap-3 text-sm">
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={view.configured ? 'success' : 'neutral'}>{t(view.configured ? 'statusConfigured' : 'statusMissing')}</Badge>
              <span className="min-w-0 text-fg-primary">{view.configured ? t('statusConfiguredBody', { mode: modeName }) : t('statusMissingBody')}</span>
            </li>
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={view.webhookConfigured ? 'success' : 'warning'}>{t(view.webhookConfigured ? 'webhookReady' : 'webhookMissing')}</Badge>
              <span className="min-w-0 text-fg-primary">{t(view.webhookConfigured ? 'webhookReadyBody' : 'webhookMissingBody')}</span>
            </li>
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={handleSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        {envChanged ? <Alert tone="warning">{t('resetWarning')}</Alert> : null}
        {wasReset && !envChanged ? <Alert tone="info">{t('resetDone')}</Alert> : null}

        <fieldset className="grid gap-3">
          <legend id="paypal-mode-label" className="mb-3 text-sm font-medium text-fg-primary">{t('modeLegend')}</legend>
          <RadioGroup aria-labelledby="paypal-mode-label" value={mode}
            onValueChange={(v) => form.setValue('mode', v as Mode, { shouldDirty: true })}
            options={[
              { value: 'sandbox', label: t('modeSandbox'), description: t('modeSandboxHelp') },
              { value: 'live', label: t('modeLive'), description: t('modeLiveHelp') },
            ]} />
          {mode === 'live' ? <FormMessage tone="error">{t('modeLiveWarning')}</FormMessage> : null}
        </fieldset>

        <Field htmlFor="clientId" label={t('clientId')} help={t('clientIdHelp')} error={errors.clientId?.message}>
          <Input id="clientId" autoComplete="off" spellCheck={false} {...register('clientId')} />
        </Field>
        <Field htmlFor="clientSecret" label={t('clientSecret')} error={errors.clientSecret?.message}
          help={secret?.set ? <><code>••••{secret.last4 ?? ''}</code> {t('secretKeep')}</> : t('secretMissing')}>
          <PasswordInput id="clientSecret" autoComplete="new-password" spellCheck={false} placeholder={secret?.set ? `••••${secret.last4 ?? ''}` : ''}
            showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('clientSecret')} />
        </Field>
        <Field htmlFor="productId" label={t('productId')} help={t('productIdHelp')} error={errors.productId?.message}>
          <Input id="productId" autoComplete="off" spellCheck={false} {...register('productId')} />
        </Field>

        <Card>
          <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookUrlHelp')}</CardDescription></CardHeader>
          <CardContent className="grid gap-6">
            <CopyField label={t('webhookUrl')} value={view.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} />
            <Field htmlFor="webhookId" label={t('webhookId')} help={t('webhookIdHelp')} error={errors.webhookId?.message}>
              <Input id="webhookId" autoComplete="off" spellCheck={false} {...register('webhookId')} />
            </Field>
            <div className="grid gap-3">
              <div>
                <Button type="button" variant="secondary" loading={registering} disabled={registerBlocked || registering} onClick={registerWebhook}>{t('register')}</Button>
              </div>
              {registerBlocked ? <FormMessage>{t(view.configured ? 'registerNeedsSave' : 'registerNeedsCredentials')}</FormMessage> : null}
              {registered ? (
                <Alert tone="success">
                  <p>{t('registered', { id: registered.webhookId })}</p>
                  {registered.created ? null : <p>{t('registeredReused')}</p>}
                </Alert>
              ) : null}
            </div>
          </CardContent>
        </Card>

        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} disabled={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {t(result.ok ? 'testOk' : 'testFailed', { ms: result.elapsedMs, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        <AlertDialogContent title={t('resetConfirmTitle')} description={t('resetConfirmBody')} confirmLabel={t('resetConfirm')} cancelLabel={tc('cancel')}
          tone="danger" onConfirm={async () => { await onSubmit(); setConfirming(false); }} onError={() => { setConfirming(false); toast({ title: te('generic'), tone: 'danger' }); }} />
      </AlertDialog>
    </div>
  );
}
