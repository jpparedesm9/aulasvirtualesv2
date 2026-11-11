'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Settings2, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { AlertDialog, AlertDialogContent, Badge, Button, Card, IconButton, Switch, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { CohortDto, CourseRole, EnrolMethodDto } from '@/lib/api/types';
import { useGroups } from '@/lib/groups/hooks';
import { LazyMethodDialog } from './lazy';

export function MethodsPanel({ courseId, canConfigure }: { courseId: string; canConfigure: boolean }) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const qc = useQueryClient();
  const { data: methods = [] } = useApiQuery<EnrolMethodDto[]>(['methods', courseId], `tenant/courses/${courseId}/enrol-methods`);
  const { data: roles = [] } = useApiQuery<CourseRole[]>(['course-roles'], 'tenant/course-roles');
  const { data: cohorts = [] } = useApiQuery<CohortDto[]>(['cohorts'], 'tenant/cohorts', { enabled: canConfigure });
  const { data: groups = [] } = useGroups(courseId);
  const [dialog, setDialog] = useState<{ method: EnrolMethodDto | null } | null>(null);
  const [mounted, setMounted] = useState(false);
  const [removing, setRemoving] = useState<EnrolMethodDto | null>(null);
  const invalidate = () => Promise.all([qc.invalidateQueries({ queryKey: ['methods', courseId] }), qc.invalidateQueries({ queryKey: ['participants', courseId] }), qc.invalidateQueries({ queryKey: ['self-enrol', courseId] })]);
  const roleName = (code: string) => roles.find((r) => r.code === code)?.name ?? code;
  const date = (iso: string) => f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' });
  const open = (method: EnrolMethodDto | null) => { setMounted(true); setDialog({ method }); };
  const hasManual = methods.some((m) => m.type === 'MANUAL');

  const toggle = async (m: EnrolMethodDto, enabled: boolean) => {
    try { await api.patch(`tenant/courses/${courseId}/enrol-methods/${m.id}`, { enabled }); await invalidate(); toast({ title: t('methodSaved'), tone: 'success' }); }
    catch (e) { toast({ title: enrolErrorMessage(e, t, te('generic')), tone: 'danger' }); }
  };
  const remove = async () => {
    if (!removing) return;
    await api.delete(`tenant/courses/${courseId}/enrol-methods/${removing.id}`);
    toast({ title: t('methodRemoved'), tone: 'success' });
    setRemoving(null);
    await invalidate();
  };
  const details = (m: EnrolMethodDto): string[] => {
    const d = [`${t('role')}: ${roleName(m.roleCode)}`];
    if (m.type === 'SELF') d.push(m.hasKey ? t('keySet') : t('keyNone'));
    if (m.maxEnrolled) d.push(`${t('maxEnrolled')}: ${m.maxEnrolled}`);
    if (m.periodSeconds) d.push(`${t('duration')}: ${Math.round(m.periodSeconds / 86400)}`);
    if (m.availableFrom || m.availableTo) d.push(`${t('availability')}: ${m.availableFrom ? date(m.availableFrom) : '…'} → ${m.availableTo ? date(m.availableTo) : '…'}`);
    if (m.type === 'COHORT') d.push(`${t('cohort')}: ${cohorts.find((c) => c.id === m.cohortId)?.name ?? '…'}`);
    const target = m.groupId ? groups.find((g) => g.id === m.groupId) : undefined;
    if (target) d.push(`${tg('group')}: ${target.name}`);
    return d;
  };

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <div><h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('methodsTitle')}</h2><p className="mt-2 text-sm text-fg-muted">{t('methodsBody')}</p></div>
        {canConfigure ? <Button onClick={() => open(null)}>{t('addMethod')}</Button> : null}
      </div>
      <ul className="grid gap-5">
        {methods.map((m) => (
          <li key={m.id}>
            <Card className="flex flex-col gap-5 sm:flex-row sm:items-center sm:justify-between">
              <div className="grid gap-3">
                <div className="flex flex-wrap items-center gap-4">
                  <span className="font-medium text-fg-primary">{m.name || t(`method${m.type}`)}</span>
                  <Badge tone="neutral">{t(`method${m.type}`)}</Badge>
                  <Badge tone={m.enabled ? 'success' : 'warning'} dot>{m.enabled ? t('enabled') : t('disabled')}</Badge>
                </div>
                <p className="text-xs text-fg-muted">{details(m).join(' · ')}</p>
              </div>
              {canConfigure ? (
                <div className="flex items-center gap-5">
                  <Switch id={`mt-${m.id}`} checked={m.enabled} disabled={m.type === 'MEMBERSHIP'} onCheckedChange={(v) => toggle(m, v)} label={<span className="sr-only">{`${m.name || t(`method${m.type}`)}: ${t('enabled')}`}</span>} />
                  {m.type !== 'MANUAL' && m.type !== 'MEMBERSHIP' ? <IconButton label={`${t('editMethod')}: ${m.name || t(`method${m.type}`)}`} variant="ghost" size="sm" onClick={() => open(m)}><Settings2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
                  {m.type !== 'MEMBERSHIP' ? <IconButton label={`${t('removeMethod')}: ${m.name || t(`method${m.type}`)}`} variant="ghost" size="sm" onClick={() => setRemoving(m)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
                </div>
              ) : null}
            </Card>
          </li>
        ))}
      </ul>
      {canConfigure && mounted && dialog ? (
        <LazyMethodDialog courseId={courseId} method={dialog.method} roles={roles} cohorts={cohorts} groups={groups} hasManual={hasManual} open onOpenChange={(o) => { if (!o) setDialog(null); }} onDone={invalidate} />
      ) : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent title={t('removeMethodConfirm')} description={t('removeMethodBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={remove} onError={(e) => toast({ title: enrolErrorMessage(e, t, te('generic')), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
