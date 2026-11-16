'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, Checkbox, Field, Input, Select } from '@/components/ui';
import { useCourseTemplates } from '@/lib/certificates/admin-hooks';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import { useSaveCertificateSettings } from '@/lib/certificates/hooks';
import type { CertificateSettings } from '@/lib/certificates/types';

/** Radix no admite un valor vacío en un ítem: «Por defecto» (sin plantilla elegida) usa este. */
const DEFAULT_TEMPLATE = '__default';
const toPercent = (text: string): number | null => (text.trim() === '' ? null : Number(text));

/**
 * Configuración del certificado. El formulario se siembra una vez con `settings`; las recargas posteriores solo actualizan el resumen (los
 * obligatorios vivos) y no tocan lo editado. Tras guardar se resiembra con lo que devolvió el servidor. Con `editable` pierde los controles (sin `canConfigure` o con el periodo cerrado) y se lee como lista. */
export function SettingsForm({ courseId, settings, editable }: { courseId: string; settings: CertificateSettings; editable: boolean }) {
  const t = useTranslations('certificates.settings');
  const te = useTranslations('certificates.errors');
  const save = useSaveCertificateSettings(courseId);
  const [participation, setParticipation] = useState(settings.participation);
  const [approval, setApproval] = useState(settings.approval);
  const [minGrade, setMinGrade] = useState(String(settings.minGradePercent));
  const [minAttendance, setMinAttendance] = useState(settings.minAttendancePercent === null ? '' : String(settings.minAttendancePercent));
  const [endorsement, setEndorsement] = useState(settings.requireEndorsement);
  const [templateId, setTemplateId] = useState(settings.templateId ?? DEFAULT_TEMPLATE);
  const templates = useCourseTemplates(courseId);
  // Si la plantilla guardada ya no está entre las disponibles, se cae a «Por defecto» (y así se guarda).
  const templateGone = templates.isSuccess && templateId !== DEFAULT_TEMPLATE && !templates.data.some((tpl) => tpl.id === templateId);
  const effectiveTemplateId = templateGone ? DEFAULT_TEMPLATE : templateId;
  const [saved, setSaved] = useState(false);
  const summary = <p className="text-sm text-fg-muted">{t('summary', { items: settings.requiredItems, assignments: settings.requiredAssignments })}</p>;
  // La aprobación lee la nota del libro de calificaciones: lo que importa es que algo entre en ella, obligatorio o no.
  const noAssignments = approval && !settings.gradedItems
    ? <Alert tone="warning">{t('noAssignments')}</Alert> : null;

  if (!editable) {
    const yesNo = (v: boolean) => (v ? t('on') : t('off'));
    const rows: Array<[string, string]> = [
      [t('participation'), yesNo(settings.participation)], [t('approval'), yesNo(settings.approval)],
      [t('minGrade'), `${settings.minGradePercent}%`],
      [t('minAttendance'), settings.minAttendancePercent === null ? t('noMinimum') : `${settings.minAttendancePercent}%`],
      [t('requireEndorsement'), yesNo(settings.requireEndorsement)],
    ];
    return (
      <div className="grid gap-5">
        <dl className="grid gap-4 sm:grid-cols-2">
          {rows.map(([k, v]) => <div key={k} className="grid gap-1"><dt className="text-xs text-fg-muted">{k}</dt><dd className="text-sm font-medium text-fg-default">{v}</dd></div>)}
        </dl>
        {summary}
        {noAssignments}
      </div>
    );
  }

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setSaved(false);
    save.mutate(
      { participation, approval, minAttendancePercent: toPercent(minAttendance), minGradePercent: toPercent(minGrade) ?? 0, requireEndorsement: endorsement,
        // Un PUT sin plantilla la restablece: se envía siempre el valor actual.
        templateId: effectiveTemplateId === DEFAULT_TEMPLATE ? null : effectiveTemplateId },
      {
        onSuccess: (res) => {
          setParticipation(res.participation); setApproval(res.approval); setMinGrade(String(res.minGradePercent));
          setMinAttendance(res.minAttendancePercent === null ? '' : String(res.minAttendancePercent)); setEndorsement(res.requireEndorsement);
          setTemplateId(res.templateId ?? DEFAULT_TEMPLATE);
          setSaved(true);
        },
      },
    );
  };
  const touch = <T,>(set: (v: T) => void) => (v: T) => { set(v); setSaved(false); save.reset(); };

  return (
    <form onSubmit={submit} className="grid gap-6" noValidate>
      <div className="grid gap-4">
        <Checkbox id="cert-participation" checked={participation} onCheckedChange={touch(setParticipation)} label={t('participation')} />
        <Checkbox id="cert-approval" checked={approval} onCheckedChange={touch(setApproval)} label={t('approval')} />
        <Checkbox id="cert-endorsement" checked={endorsement} onCheckedChange={touch(setEndorsement)} label={t('requireEndorsement')} />
      </div>
      <div className="grid gap-5 sm:grid-cols-2">
        <Field htmlFor="cert-min-grade" label={t('minGrade')}>
          <Input id="cert-min-grade" type="number" inputMode="numeric" min={0} max={100} value={minGrade} onChange={(e) => touch(setMinGrade)(e.target.value)} />
        </Field>
        <Field htmlFor="cert-min-attendance" label={t('minAttendance')} help={t('minAttendanceHelp')}>
          <Input id="cert-min-attendance" type="number" inputMode="numeric" min={0} max={100} value={minAttendance} onChange={(e) => touch(setMinAttendance)(e.target.value)} />
        </Field>
      </div>
      <Field htmlFor="cert-template" label={t('template')} help={templateGone ? t('templateGone') : t('templateHelp')}>
        <Select id="cert-template" value={effectiveTemplateId} onValueChange={touch(setTemplateId)}
          options={[{ value: DEFAULT_TEMPLATE, label: t('templateDefault') }, ...(templates.data ?? []).map((tpl) => ({ value: tpl.id, label: tpl.name }))]} />
      </Field>
      {summary}
      {noAssignments}
      {save.isError ? <Alert tone="danger">{certificateErrorMessage(save.error, te, te('generic'))}</Alert> : null}
      <p role="status" className="text-sm text-fg-muted empty:hidden">{saved ? t('saved') : null}</p>
      <div><Button type="submit" loading={save.isPending}>{save.isPending ? t('saving') : t('save')}</Button></div>
    </form>
  );
}
