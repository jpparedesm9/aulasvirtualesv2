'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, ColorField, Field, Input, InlineError, RadioGroup, Switch, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { useSaveTemplate, useTemplatePreview } from '@/lib/certificates/admin-hooks';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import { MAX_SIGNATURES, TEMPLATE_STYLES, type CertificateKind, type TemplateInput, type TemplateStyle, type TemplateView } from '@/lib/certificates/types';
import { ImageUpload, type UploadedImage } from './image-upload';
import { StyleThumbnail } from './style-thumbnail';

const DEFAULT_ACCENT = '#1d4ed8';
const HEX = /^#[0-9a-fA-F]{6}$/;
const MAX_NAME = 80;
const MAX_FOOTER = 120;

interface Signature { key: number; assetId: string | null; url: string | null; name: string; role: string }
type Flag = 'showHours' | 'showDates' | 'showGrade' | 'showPeriod' | 'showNationalId';
const FLAGS: Flag[] = ['showHours', 'showDates', 'showGrade', 'showPeriod', 'showNationalId'];

export interface TemplateEditorProps {
  /** Plantilla de partida; nula = «Nueva plantilla». */
  template: TemplateView | null;
  /** Con `template`: se parte de sus datos pero se crea otra (otro nombre, nunca la por defecto). */
  duplicate?: boolean;
  onClose: () => void;
}

/**
 * Editor de una plantilla (nueva, existente o duplicada). Siempre envía la plantilla completa: el servidor restablece lo que falte.
 * La vista previa pide un PDF de ejemplo con lo que hay en el formulario (sin guardarlo) y lo pinta en un `<iframe>` con una URL `blob:`.
 */
export function TemplateEditor({ template, duplicate = false, onClose }: TemplateEditorProps) {
  const t = useTranslations('certificates.admin');
  const te = useTranslations('certificates.errors');
  const tc = useTranslations('common');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const save = useSaveTemplate();
  const preview = useTemplatePreview();
  const editing = template && !duplicate ? template : null;

  const nextKey = useRef(template?.signatures.length ?? 0);   // las firmas de partida usan las claves 0…n-1
  const [name, setName] = useState(template ? (duplicate ? t('templates.copySuffix', { name: template.name }).slice(0, MAX_NAME) : template.name) : '');
  const [style, setStyle] = useState<TemplateStyle>(template?.style ?? 'CLASSIC');
  const [accent, setAccent] = useState(template?.accentColor ?? DEFAULT_ACCENT);
  const [logo, setLogo] = useState<{ assetId: string; url: string | null } | null>(template?.logoAssetId ? { assetId: template.logoAssetId, url: template.logoUrl } : null);
  const [signatures, setSignatures] = useState<Signature[]>(() => (template?.signatures ?? []).map((s, key) => ({ key, assetId: s.assetId, url: s.url, name: s.name, role: s.role })));
  const [flags, setFlags] = useState<Record<Flag, boolean>>({
    showHours: template?.showHours ?? true, showDates: template?.showDates ?? true, showGrade: template?.showGrade ?? true,
    showPeriod: template?.showPeriod ?? false, showNationalId: template?.showNationalId ?? false,
  });
  const [footer, setFooter] = useState(template?.footerText ?? '');
  const [isDefault, setIsDefault] = useState(duplicate ? false : (template?.isDefault ?? false));
  const [nameError, setNameError] = useState<string | null>(null);
  const [signatureErrors, setSignatureErrors] = useState<Set<number>>(new Set());
  const [error, setError] = useState<string | null>(null);
  const [type, setType] = useState<CertificateKind>('PARTICIPATION');
  const [previewSrc, setPreviewSrc] = useState<string | null>(null);
  const previewUrl = useRef<string | null>(null);
  useEffect(() => () => { if (previewUrl.current) URL.revokeObjectURL(previewUrl.current); }, []);

  const update = (key: number, patch: Partial<Signature>) => {
    setSignatures((all) => all.map((s) => (s.key === key ? { ...s, ...patch } : s)));
    if ('name' in patch) setSignatureErrors((e) => { const next = new Set(e); next.delete(key); return next; });
  };
  const addSignature = () => setSignatures((all) => [...all, { key: nextKey.current++, assetId: null, url: null, name: '', role: '' }]);

  /** `forPreview`: la vista previa tolera un formulario a medias (sin nombre o con firmas sin nombre) en lugar de fallar con 422. */
  const toInput = (forPreview = false): TemplateInput => ({
    name: name.trim() || (forPreview ? t('editor.newTitle') : ''), style, accentColor: accent, logoAssetId: logo?.assetId ?? null,
    signatures: signatures.filter((s) => !forPreview || s.name.trim()).map((s) => ({ assetId: s.assetId, name: s.name.trim(), role: s.role.trim() })),
    ...flags, footerText: footer.trim() || null, isDefault,
  });

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    setError(null);
    const missing = new Set(signatures.filter((s) => !s.name.trim()).map((s) => s.key));
    setNameError(name.trim() ? null : ta('fieldRequired'));
    setSignatureErrors(missing);
    if (!name.trim() || missing.size > 0) return;
    try {
      await save.mutateAsync({ id: editing?.id ?? null, input: toInput() });
      toast({ title: editing ? t('editor.saved') : t('editor.created'), tone: 'success' });
      onClose();
    } catch (e) {
      if (isApiError(e) && e.code === 'CERTIFICATE_TEMPLATE_NAME_TAKEN') setNameError(te('CERTIFICATE_TEMPLATE_NAME_TAKEN'));
      else setError(certificateErrorMessage(e, te, te('generic')));
    }
  };

  const refreshPreview = () => preview.mutate({ template: toInput(true), type }, {
    onSuccess: (blob) => {
      if (previewUrl.current) URL.revokeObjectURL(previewUrl.current);
      previewUrl.current = URL.createObjectURL(blob);
      setPreviewSrc(previewUrl.current);
    },
  });

  return (
    <div className="grid gap-7">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{editing ? t('editor.editTitle') : t('editor.newTitle')}</h2>
        <Button variant="ghost" onClick={onClose}>{t('editor.back')}</Button>
      </div>
      <div className="grid gap-9 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)] lg:items-start">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="ct-name" label={t('editor.name')} error={nameError} required requiredLabel={tc('required')}>
            <Input id="ct-name" value={name} maxLength={MAX_NAME} autoComplete="off" onChange={(e) => setName(e.target.value)} />
          </Field>

          <fieldset className="grid gap-4">
            <legend className="mb-4 text-sm font-medium text-fg-default">{t('editor.style')}</legend>
            <RadioGroup value={style} onValueChange={(v) => setStyle(v as TemplateStyle)} aria-label={t('editor.style')} className="grid-cols-2 sm:grid-cols-4 lg:grid-cols-2 xl:grid-cols-4"
              options={TEMPLATE_STYLES.map((s) => ({ value: s, label: <><StyleThumbnail style={s} accent={accent} />{t(`templates.styles.${s}`)}</> }))} />
          </fieldset>

          <Field htmlFor="ct-accent" label={t('editor.accent')}>
            <ColorField id="ct-accent" value={accent} onChange={(hex) => { if (HEX.test(hex)) setAccent(hex.toLowerCase()); }} onReset={() => setAccent(DEFAULT_ACCENT)}
              resetLabel={t('editor.accentReset')} pickerLabel={t('editor.accentPicker')} />
          </Field>

          <fieldset className="grid gap-4">
            <legend className="mb-4 text-sm font-medium text-fg-default">{t('editor.logo')}</legend>
            <ImageUpload label={t('editor.uploadLogo')} uploadText={t('editor.uploadLogo')} image={logo} onChange={(img: UploadedImage | null) => setLogo(img)}
              removeText={t('editor.useInstitutionLogo')} emptyText={t('editor.logoInstitution')} />
          </fieldset>

          <fieldset className="grid gap-5">
            <legend className="mb-2 text-sm font-medium text-fg-default">{t('editor.signatures')}</legend>
            <p className="text-xs text-fg-muted">{t('editor.signaturesHelp', { max: MAX_SIGNATURES })}</p>
            {signatures.map((s, i) => (
              <div key={s.key} className="grid gap-4 rounded-lg border border-border-subtle p-6">
                <div className="grid gap-5 sm:grid-cols-2">
                  <Field htmlFor={`ct-sig-name-${s.key}`} label={t('editor.signatureName', { n: i + 1 })} error={signatureErrors.has(s.key) ? t('editor.signatureNameRequired') : null} required requiredLabel={tc('required')}>
                    <Input id={`ct-sig-name-${s.key}`} value={s.name} maxLength={80} autoComplete="off" onChange={(e) => update(s.key, { name: e.target.value })} />
                  </Field>
                  <Field htmlFor={`ct-sig-role-${s.key}`} label={t('editor.signatureRole', { n: i + 1 })}>
                    <Input id={`ct-sig-role-${s.key}`} value={s.role} maxLength={80} autoComplete="off" onChange={(e) => update(s.key, { role: e.target.value })} />
                  </Field>
                </div>
                <ImageUpload label={t('editor.uploadSignature', { n: i + 1 })} uploadText={t('editor.uploadSignature', { n: i + 1 })} image={s.assetId ? { url: s.url } : null}
                  onChange={(img) => update(s.key, { assetId: img?.assetId ?? null, url: img?.url ?? null })} removeText={tc('delete')} removeLabel={t('editor.removeSignatureImage', { n: i + 1 })} />
                <div><Button size="sm" variant="ghost" onClick={() => setSignatures((all) => all.filter((x) => x.key !== s.key))}>{t('editor.removeSignature', { n: i + 1 })}</Button></div>
              </div>
            ))}
            {signatures.length < MAX_SIGNATURES ? <div><Button size="sm" variant="secondary" onClick={addSignature}>{t('editor.addSignature')}</Button></div> : null}
          </fieldset>

          <fieldset className="grid gap-5">
            <legend className="mb-2 text-sm font-medium text-fg-default">{t('editor.data')}</legend>
            {FLAGS.map((f) => <Switch key={f} id={`ct-${f}`} checked={flags[f]} onCheckedChange={(v) => setFlags((all) => ({ ...all, [f]: v }))} label={t(`editor.${f}`)} />)}
          </fieldset>

          <Field htmlFor="ct-footer" label={t('editor.footer')} help={t('editor.footerHelp')}>
            <Input id="ct-footer" value={footer} maxLength={MAX_FOOTER} autoComplete="off" onChange={(e) => setFooter(e.target.value)} />
          </Field>

          <div className="grid gap-2">
            <Switch id="ct-default" checked={isDefault} onCheckedChange={setIsDefault} label={t('editor.isDefault')} aria-describedby="ct-default-help" />
            <p id="ct-default-help" className="text-xs text-fg-muted">{t('editor.isDefaultHelp')}</p>
          </div>

          <div className="flex flex-col-reverse gap-4 sm:flex-row sm:justify-end">
            <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit" loading={save.isPending}>{tc('save')}</Button>
          </div>
        </form>

        <section aria-labelledby="ct-preview-title" className="grid gap-5 lg:sticky lg:top-6">
          <h3 id="ct-preview-title" className="text-sm font-medium text-fg-default">{t('editor.preview')}</h3>
          <RadioGroup value={type} onValueChange={(v) => setType(v as CertificateKind)} orientation="horizontal" aria-label={t('editor.previewType')}
            options={[{ value: 'PARTICIPATION', label: t('editor.participation') }, { value: 'APPROVAL', label: t('editor.approval') }]} />
          <div><Button variant="secondary" loading={preview.isPending} onClick={refreshPreview}>{t('editor.refreshPreview')}</Button></div>
          {preview.isError ? <InlineError>{certificateErrorMessage(preview.error, te, t('editor.previewFailed'))}</InlineError> : null}
          {previewSrc ? (
            <iframe title={t('editor.previewFrame')} src={previewSrc} className="aspect-[1.414/1] w-full rounded-lg border border-border-subtle bg-bg-sunken" />
          ) : <p className="rounded-lg border border-dashed border-border-default p-6 text-sm text-fg-muted">{t('editor.previewEmpty')}</p>}
        </section>
      </div>
    </div>
  );
}
