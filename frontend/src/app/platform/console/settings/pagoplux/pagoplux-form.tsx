'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useMemo, useState } from 'react';
import * as z from 'zod/mini';
import {
  Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, FormMessage, Input, PasswordInput, RadioGroup,
  Switch, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { PagoPluxSettings, PagoPluxTestResult, SettingView } from '@/lib/api/types';

/** Mismas reglas que `SettingRegistry` del backend (PAGOPLUX_* y BILLING_PAGOPLUX_*); en blanco siempre vale (borra un valor, conserva el secreto o no envía la tarifa). */
const EMAIL = /^(?=.{1,254}$)[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\.[A-Za-z]{2,}$/;
/** ASCII imprimible sin espacios y sin «:» (separa usuario y clave en el Basic Auth del webhook). */
const CLIENT_ID = /^[\x21-\x39\x3B-\x7E]{1,128}$/;
const CLIENT_SECRET = /^[\x21-\x7E]{8,256}$/;
const NAME_MAX = 80;
const FEE_BP_MAX = 2000;
const FEE_FIXED_MAX = 500;

const optional = (re: RegExp, message: string) => z.string().check(z.trim(), z.refine((v) => v === '' || re.test(v), message));
const optionalInt = (max: number, message: string) => z.string().check(z.trim(), z.refine((v) => v === '' || (/^\d+$/.test(v) && Number(v) <= max), message));
const buildSchema = (m: Record<'email' | 'name' | 'clientId' | 'clientSecret' | 'feeBp' | 'feeFixedCents', string>) => z.object({
  enabled: z.boolean(),
  mode: z.enum(['sandbox', 'prod']),
  establishmentEmail: optional(EMAIL, m.email),
  establishmentName: z.string().check(z.trim(), z.refine((v) => v.length <= NAME_MAX && !/\p{Cc}/u.test(v), m.name)),
  webhookClientId: optional(CLIENT_ID, m.clientId),
  webhookClientSecret: optional(CLIENT_SECRET, m.clientSecret),
  feeBp: optionalInt(FEE_BP_MAX, m.feeBp),
  feeFixedCents: optionalInt(FEE_FIXED_MAX, m.feeFixedCents),
  taxMode: z.enum(['BASE0', 'BASE12']),
});
type Values = z.output<ReturnType<typeof buildSchema>>;
type Mode = Values['mode'];
type TaxMode = Values['taxMode'];

/** Clave del ajuste en el backend (`fields[].key`, `missing[]`) de cada campo del formulario. */
const KEY = {
  enabled: 'pagoplux.enabled', mode: 'pagoplux.mode', establishmentEmail: 'pagoplux.establishment_email', establishmentName: 'pagoplux.establishment_name',
  webhookClientId: 'pagoplux.webhook_client_id', webhookClientSecret: 'pagoplux.webhook_client_secret',
  feeBp: 'billing.pagoplux_fee_bp', feeFixedCents: 'billing.pagoplux_fee_fixed_cents', taxMode: 'billing.pagoplux_tax_mode',
} as const;
type FieldName = keyof typeof KEY;
const FIELD_OF_KEY: Record<string, FieldName> = Object.fromEntries(Object.entries(KEY).map(([name, key]) => [key, name as FieldName]));
/** Texto (clave i18n) con el que se nombra cada ajuste en la lista de lo que falta. */
const LABEL_OF: Record<FieldName, string> = {
  enabled: 'enabled', mode: 'modeLegend', establishmentEmail: 'establishmentEmail', establishmentName: 'establishmentName',
  webhookClientId: 'webhookClientId', webhookClientSecret: 'webhookClientSecret', feeBp: 'feeBp', feeFixedCents: 'feeFixedCents', taxMode: 'taxLegend',
};

/** `missing` también nombra la pimienta del hash: no es un ajuste del portal sino una variable de entorno del servidor, y no tiene campo. */
const PEPPER_PROPERTY = 'app.pagoplux.hash-pepper';
const PEPPER_ENV_VAR = 'APP_PAGOPLUX_HASH_PEPPER';

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);
const valueOf = (fields: SettingView[], key: string) => (field(fields, key)?.value ?? '').trim();

/** Sin valor por defecto en las tarifas (salen del contrato con PagoPlux): sin dato guardado el campo queda vacío. */
const defaultsOf = (s: PagoPluxSettings): Values => ({
  enabled: s.enabled,
  mode: valueOf(s.fields, KEY.mode) === 'prod' ? 'prod' : 'sandbox',
  establishmentEmail: valueOf(s.fields, KEY.establishmentEmail),
  establishmentName: valueOf(s.fields, KEY.establishmentName),
  webhookClientId: valueOf(s.fields, KEY.webhookClientId),
  webhookClientSecret: '',
  feeBp: valueOf(s.fields, KEY.feeBp),
  feeFixedCents: valueOf(s.fields, KEY.feeFixedCents),
  taxMode: valueOf(s.fields, KEY.taxMode) === 'BASE12' ? 'BASE12' : 'BASE0',
});

/**
 * El PUT es parcial en el backend: el interruptor viaja como «true»/«false»; un texto en blanco borra el ajuste; el secreto solo si se
 * escribió (en blanco conserva el guardado) y una tarifa en blanco no viaja (el backend no puede borrarla, solo cambiarla).
 */
function toBody(v: Values): Record<string, string | number> {
  const body: Record<string, string | number> = {
    enabled: String(v.enabled), mode: v.mode, establishmentEmail: v.establishmentEmail, establishmentName: v.establishmentName,
    webhookClientId: v.webhookClientId, taxMode: v.taxMode,
  };
  if (v.webhookClientSecret) body.webhookClientSecret = v.webhookClientSecret;
  if (v.feeBp !== '') body.feeBp = Number(v.feeBp);
  if (v.feeFixedCents !== '') body.feeFixedCents = Number(v.feeFixedCents);
  return body;
}

/** Activar con algo por completar (422 PAGOPLUX_INCOMPLETE): nada se guardó; `missing` es lo que habría faltado tras aplicar el PUT. */
interface Incomplete { message: string; missing: string[] }

/**
 * Los errores del backend llegan con el nombre del campo del cuerpo (validación del DTO), con la clave del ajuste («pagoplux.establishment_email»)
 * o como un 422 con `field`; se llevan al campo del formulario. Un PAGOPLUX_INCOMPLETE marca cada campo que falta como obligatorio para activar.
 */
function withFieldErrors(e: unknown, onIncomplete: (i: Incomplete) => void, requiredMessage: string): unknown {
  if (!isApiError(e)) return e;
  const byField: Record<string, string> = {};
  if (e.code === 'PAGOPLUX_INCOMPLETE') {
    const missing = e.problem?.missing ?? [];
    onIncomplete({ message: e.message, missing });
    for (const key of missing) {
      const name = FIELD_OF_KEY[key];
      if (name) byField[name] = requiredMessage;
    }
  } else {
    for (const [k, m] of Object.entries(e.fieldErrors)) byField[FIELD_OF_KEY[k] ?? k] = m;
    const failed = e.status === 422 && e.problem?.field ? FIELD_OF_KEY[e.problem.field] : undefined;
    if (failed && !(failed in byField)) byField[failed] = e.message;
    if (Object.keys(byField).length === 0) return e;
  }
  return new ApiError(e.status, e.code, e.message, byField, e.problem);
}

/** Lo que falta para cobrar: los ajustes por su nombre en el formulario y, aparte, la nota de la variable de entorno de la pimienta. */
function MissingBlock({ keys, showTitle }: { keys: string[]; showTitle: boolean }) {
  const t = useTranslations('platformPagoPlux');
  const settings = keys.filter((k) => k !== PEPPER_PROPERTY);
  const name = (key: string) => { const f = FIELD_OF_KEY[key]; return f ? t(LABEL_OF[f]) : key; };
  return (
    <div className="grid gap-3 text-sm">
      {settings.length > 0 ? (
        <>
          {showTitle ? <p id="pagoplux-missing-title" className="font-medium text-fg-primary">{t('missingTitle')}</p> : null}
          <ul aria-labelledby={showTitle ? 'pagoplux-missing-title' : undefined} aria-label={showTitle ? undefined : t('missingTitle')} className="grid list-disc gap-1 pl-6 text-fg-default">
            {settings.map((k) => <li key={k}>{name(k)}</li>)}
          </ul>
        </>
      ) : null}
      {keys.includes(PEPPER_PROPERTY) ? <p className="text-fg-default">{t('missingEnv', { name: PEPPER_ENV_VAR })}</p> : null}
    </div>
  );
}

/** Pantalla «PagoPlux» del portal: interruptor, establecimiento, webhook, tarifa del procesador y revisión de la configuración (spec 2026-11-18 §6 y §8). */
export function PagoPluxForm({ initial }: { initial: PagoPluxSettings }) {
  const t = useTranslations('platformPagoPlux');
  const te = useTranslations('errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const router = useRouter();
  // Lo guardado en el servidor: se actualiza con la respuesta del PUT y de la prueba (el formulario no se vuelve a montar).
  const [view, setView] = useState(initial);
  const [result, setResult] = useState<PagoPluxTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [incomplete, setIncomplete] = useState<Incomplete | null>(null);
  const schema = useMemo(() => buildSchema({
    email: t('errEmail'), name: t('errName'), clientId: t('errClientId'), clientSecret: t('errClientSecret'), feeBp: t('errFeeBp'), feeFixedCents: t('errFeeFixedCents'),
  }), [t]);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: defaultsOf(initial),
    mutate: async (v) => {
      setIncomplete(null);
      try {
        const saved = await api.put<PagoPluxSettings>('platform/settings/pagoplux', toBody(v));
        setView(saved);
        setResult(null);
        form.reset(defaultsOf(saved));
        return saved;
      } catch (e) {
        throw withFieldErrors(e, setIncomplete, t('required'));
      }
    },
    onSuccess: () => {
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;
  const enabled = form.watch('enabled');
  const mode = form.watch('mode') as Mode;
  const taxMode = form.watch('taxMode') as TaxMode;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      const r = await api.post<PagoPluxTestResult>('platform/settings/pagoplux/test', {});
      setResult(r);
      // la prueba lee lo guardado con las mismas reglas que el estado: lo que dice es lo más reciente
      setView((v) => ({ ...v, ready: r.ok, missing: r.missing }));
    } catch (e) {
      toast({ title: e instanceof Error && e.message ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const secret = field(view.fields, KEY.webhookClientSecret);
  const charging = view.enabled && view.ready;
  const warning = view.enabled && !view.ready;
  const settingsMissing = view.missing.filter((k) => k !== PEPPER_PROPERTY).length;

  return (
    <div className="grid max-w-2xl gap-9">
      <Card>
        <CardHeader><CardTitle id="pagoplux-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent className="grid gap-6">
          <ul aria-labelledby="pagoplux-status-title" className="grid gap-3 text-sm">
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={charging ? 'success' : warning ? 'warning' : 'neutral'}>{t(charging ? 'stateCharging' : 'stateNotCharging')}</Badge>
              <span className="min-w-0 text-fg-primary">{t(charging ? 'stateChargingBody' : warning ? 'stateWarningBody' : 'stateOffBody')}</span>
            </li>
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={view.enabled ? 'success' : 'neutral'}>{t(view.enabled ? 'switchOn' : 'switchOff')}</Badge>
              <span className="min-w-0 text-fg-primary">{t('switchBody')}</span>
            </li>
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={view.ready ? 'success' : 'warning'}>{t(view.ready ? 'configReady' : 'configIncomplete')}</Badge>
              <span className="min-w-0 text-fg-primary">{view.ready ? t('configReadyBody') : t('configIncompleteBody', { count: view.missing.length })}</span>
            </li>
          </ul>
          {warning ? <Alert tone="warning" title={t('warningTitle')}>{t('warningBody')}</Alert> : null}
          {view.missing.length > 0 ? <MissingBlock keys={view.missing} showTitle={settingsMissing > 0} /> : null}
        </CardContent>
      </Card>

      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {incomplete ? (
          <Alert tone="danger" title={t('incompleteTitle')}><MissingBlock keys={incomplete.missing} showTitle={false} /></Alert>
        ) : formError ? <Alert tone="danger">{formError}</Alert> : null}
        <p className="text-sm text-fg-muted">{t('requiredHint')}</p>

        <Card>
          <CardHeader><CardTitle>{t('activationTitle')}</CardTitle></CardHeader>
          <CardContent className="grid gap-3">
            <Switch id="pagoplux-enabled" checked={enabled} label={t('enabled')} aria-describedby="pagoplux-enabled-help"
              onCheckedChange={(v) => form.setValue('enabled', v, { shouldDirty: true })} />
            <p id="pagoplux-enabled-help" className="text-sm text-fg-muted">{t('enabledHelp')}</p>
          </CardContent>
        </Card>

        <Card>
          <CardHeader><CardTitle>{t('establishmentTitle')}</CardTitle></CardHeader>
          <CardContent className="grid gap-6">
            <fieldset className="grid gap-3">
              <legend id="pagoplux-mode-label" className="mb-3 text-sm font-medium text-fg-primary">{t('modeLegend')}</legend>
              <RadioGroup aria-labelledby="pagoplux-mode-label" value={mode}
                onValueChange={(v) => form.setValue('mode', v as Mode, { shouldDirty: true })}
                options={[
                  { value: 'sandbox', label: t('modeSandbox'), description: t('modeSandboxHelp') },
                  { value: 'prod', label: t('modeProd'), description: t('modeProdHelp') },
                ]} />
              {mode === 'prod' ? <FormMessage tone="error">{t('modeProdWarning')}</FormMessage> : null}
            </fieldset>
            <Field htmlFor="establishmentEmail" label={t('establishmentEmail')} help={t('establishmentEmailHelp')} error={errors.establishmentEmail?.message}
              required requiredLabel={t('requiredToEnable')}>
              <Input id="establishmentEmail" type="email" autoComplete="off" spellCheck={false} {...register('establishmentEmail')} />
            </Field>
            <Field htmlFor="establishmentName" label={t('establishmentName')} help={t('establishmentNameHelp')} error={errors.establishmentName?.message}
              required requiredLabel={t('requiredToEnable')}>
              <Input id="establishmentName" autoComplete="off" {...register('establishmentName')} />
            </Field>
          </CardContent>
        </Card>

        <Card>
          <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookDescription')}</CardDescription></CardHeader>
          <CardContent className="grid gap-6">
            <CopyField label={t('webhookUrl')} value={view.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} />
            <ol aria-label={t('webhookStepsLabel')} className="grid list-decimal gap-2 pl-6 text-sm text-fg-primary">
              {(['webhookStep1', 'webhookStep2', 'webhookStep3'] as const).map((k) => <li key={k}>{t(k)}</li>)}
            </ol>
            <Field htmlFor="webhookClientId" label={t('webhookClientId')} help={t('webhookClientIdHelp')} error={errors.webhookClientId?.message}
              required requiredLabel={t('requiredToEnable')}>
              <Input id="webhookClientId" autoComplete="off" spellCheck={false} {...register('webhookClientId')} />
            </Field>
            <Field htmlFor="webhookClientSecret" label={t('webhookClientSecret')} error={errors.webhookClientSecret?.message}
              required requiredLabel={t('requiredToEnable')}
              help={secret?.set ? <><code>••••{secret.last4 ?? ''}</code> {t('secretKeep')}</> : t('secretMissing')}>
              <PasswordInput id="webhookClientSecret" autoComplete="new-password" spellCheck={false} placeholder={secret?.set ? `••••${secret.last4 ?? ''}` : ''}
                showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('webhookClientSecret')} />
            </Field>
          </CardContent>
        </Card>

        <Card>
          <CardHeader><CardTitle>{t('feeTitle')}</CardTitle><CardDescription>{t('feeDescription')}</CardDescription></CardHeader>
          <CardContent className="grid gap-6">
            <Field htmlFor="feeBp" label={t('feeBp')} help={t('feeBpHelp')} error={errors.feeBp?.message} required requiredLabel={t('requiredToEnable')}>
              <Input id="feeBp" inputMode="numeric" autoComplete="off" spellCheck={false} {...register('feeBp')} />
            </Field>
            <Field htmlFor="feeFixedCents" label={t('feeFixedCents')} help={t('feeFixedCentsHelp')} error={errors.feeFixedCents?.message}
              required requiredLabel={t('requiredToEnable')}>
              <Input id="feeFixedCents" inputMode="numeric" autoComplete="off" spellCheck={false} {...register('feeFixedCents')} />
            </Field>
            <fieldset className="grid gap-3">
              <legend id="pagoplux-tax-label" className="mb-3 text-sm font-medium text-fg-primary">{t('taxLegend')}</legend>
              <RadioGroup aria-labelledby="pagoplux-tax-label" value={taxMode}
                onValueChange={(v) => form.setValue('taxMode', v as TaxMode, { shouldDirty: true })}
                options={[
                  { value: 'BASE0', label: t('taxBase0'), description: t('taxBase0Help') },
                  { value: 'BASE12', label: t('taxBase12'), description: t('taxBase12Help') },
                ]} />
            </fieldset>
          </CardContent>
        </Card>

        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} disabled={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        {result ? <Alert tone={result.ok ? 'success' : 'warning'}>{t(result.ok ? 'testOk' : 'testIncomplete')}</Alert> : null}
      </form>
    </div>
  );
}
