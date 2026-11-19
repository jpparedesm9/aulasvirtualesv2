'use client';
import { useLocale, useTranslations } from 'next-intl';
import * as z from 'zod/mini';
import { Alert, Button, Card, Field, Input, Switch, Textarea, useToast } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { useOffer, useUpdateOffer } from '@/lib/membership/hooks';
import { formatUsd } from '@/lib/billing/money';
import { centsToInput, parseUsdToCents } from '@/lib/membership/money';
import type { OfferView } from '@/lib/membership/types';

const schema = z.object({
  enabled: z.boolean(),
  price: z.string().check(z.trim()),
  title: z.string().check(z.trim(), z.maxLength(80, 'tooLong')),
  benefits: z.string().check(z.maxLength(600, 'tooLong')),
}).check(z.refine((v) => parseUsdToCents(v.price) !== null, { path: ['price'], error: 'priceInvalid' }));

const defaults = (o: OfferView) => ({ enabled: o.enabled, price: centsToInput(o.priceCents), title: o.title ?? '', benefits: o.benefits ?? '' });

/**
 * Oferta de la membresía (spec B §4.1, §5). Abrir la venta exige el plan Comunidad: sin él solo se puede APAGAR la venta (si estaba abierta) y editar
 * precio/título, y se enlaza a «Plan y pagos» (la lógica de cobro es de A, no se duplica). Un precio > 0 exige PayPal configurado o PagoPlux activo.
 */
export function OfferForm({ initial, publicUrl }: { initial: OfferView; publicUrl: string }) {
  const t = useTranslations('admin.membership');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const { toast } = useToast();
  const { data = initial } = useOffer(initial);
  const save = useUpdateOffer();
  const locked = !data.sellingEnabled;
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: defaults(initial), fallbackError: te('network'),
    mutate: async (v) => {
      // Sin plan el backend solo rechaza ABRIR la venta: se permite apagarla y editar precio/título, pero nunca enviar enabled=true.
      if (locked && v.enabled) throw new ApiError(409, 'MEMBERSHIP_NOT_IN_PLAN', t('lockedKeepOn'));
      try {
        const saved = await save.mutateAsync({ enabled: v.enabled, priceCents: parseUsdToCents(v.price) ?? 0, title: v.title || null, benefits: v.benefits.trim() || null });
        form.reset(defaults(saved));
      } catch (e) {
        if (isApiError(e) && e.code === 'MEMBERSHIP_NOT_IN_PLAN') throw new ApiError(e.status, e.code, t('notInPlan'));
        if (isApiError(e) && e.code === 'PAYPAL_NOT_CONFIGURED') throw new ApiError(e.status, e.code, t('paypalNotConfigured'));
        throw e;
      }
    },
    onSuccess: () => toast({ title: t('saved'), tone: 'success' }),
  });
  const { register, watch, setValue, formState: { errors } } = form;
  // La estimación es del precio guardado: mientras se edita otro precio se oculta para no mostrar una cifra que no corresponde.
  const typedPrice = parseUsdToCents(watch('price'));
  const showEstimate = data.priceCents > 0 && typedPrice === data.priceCents;
  const msg = (m?: string) => (m === 'tooLong' ? t('tooLong') : m === 'priceInvalid' ? t('priceInvalid') : m);
  return (
    <div className="grid gap-7">
      {locked ? (
        <Alert tone="warning" title={t('needsCommunityTitle')} action={<Link href="/admin/billing">{t('seePlans')}</Link>}>{t('needsCommunity')}</Alert>
      ) : null}
      {!locked && !data.paypalConfigured && !data.pagoPluxEnabled ? <Alert tone="info">{t('paypalNotConfigured')}</Alert> : null}
      {data.enabled && !locked ? <Alert tone="success" title={t('openTitle')}>{t('openBody', { url: publicUrl })}</Alert> : null}
      <Card>
        <form onSubmit={onSubmit} noValidate>
          <div className="grid max-w-xl gap-7">
            {formError ? <Alert tone="danger">{formError}</Alert> : null}
            <Switch id="offer-enabled" checked={watch('enabled')} disabled={locked && !data.enabled}
              onCheckedChange={(v) => { if (!(locked && v)) setValue('enabled', v, { shouldDirty: true }); }} label={t('enabled')} />
            <Field htmlFor="offer-price" label={t('price')} help={t('priceHelp')} error={msg(errors.price?.message)}>
              <Input id="offer-price" inputMode="decimal" autoComplete="off" {...register('price')} />
            </Field>
            {showEstimate ? <p className="-mt-3 text-sm text-fg-muted">{t('estimatedNet', { amount: formatUsd(data.estimatedNetCents, locale) })}</p> : null}
            <Field htmlFor="offer-title" label={t('titleLabel')} help={t('titleHelp')} error={msg(errors.title?.message)}>
              <Input id="offer-title" maxLength={80} {...register('title')} />
            </Field>
            <Field htmlFor="offer-benefits" label={t('benefits')} help={t('benefitsHelp')} error={msg(errors.benefits?.message)}>
              <Textarea id="offer-benefits" rows={5} maxLength={600} {...register('benefits')} />
            </Field>
            <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
          </div>
        </form>
      </Card>
    </div>
  );
}
