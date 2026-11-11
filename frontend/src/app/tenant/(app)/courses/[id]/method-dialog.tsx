'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, PasswordInput, Select, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { CohortDto, CourseRole, EnrolMethodDto, ExpiryAction, MethodType } from '@/lib/api/types';
import type { GroupDto } from '@/lib/groups/types';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';
import { GroupSelect, NO_GROUP } from './group-select';

export interface MethodDialogProps {
  courseId: string; method: EnrolMethodDto | null; roles: CourseRole[]; cohorts: CohortDto[]; groups: GroupDto[]; hasManual: boolean;
  open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown>;
}

const DAY = 86400;

export function MethodDialog({ courseId, method, roles, cohorts, groups, hasManual, open, onOpenChange, onDone }: MethodDialogProps) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const editing = method !== null;
  const [type, setType] = useState<MethodType>(method?.type ?? 'SELF');
  const [name, setName] = useState(method?.name ?? '');
  const [role, setRole] = useState(method?.roleCode ?? 'student');
  const [days, setDays] = useState(method?.periodSeconds ? String(Math.round(method.periodSeconds / DAY)) : '');
  const [key, setKey] = useState('');
  const [removeKey, setRemoveKey] = useState(false);
  const [max, setMax] = useState(method?.maxEnrolled ? String(method.maxEnrolled) : '');
  const [from, setFrom] = useState(toLocalInput(method?.availableFrom));
  const [to, setTo] = useState(toLocalInput(method?.availableTo));
  const [cohortId, setCohortId] = useState(method?.cohortId ?? '');
  const [expiry, setExpiry] = useState<ExpiryAction>(method?.expiryAction ?? 'SUSPEND');
  const [removed, setRemoved] = useState<ExpiryAction>(method?.removedAction ?? 'UNENROL');
  const [groupId, setGroupId] = useState(method?.groupId ?? NO_GROUP);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const targetsGroup = groups.length > 0 && (type === 'SELF' || type === 'COHORT');
  const typeOptions: { value: MethodType; label: string }[] = [{ value: 'SELF', label: t('methodSELF') }, { value: 'COHORT', label: t('methodCOHORT') }, ...(hasManual ? [] : [{ value: 'MANUAL' as const, label: t('methodMANUAL') }])];
  const actions = [{ value: 'SUSPEND', label: t('expirySUSPEND') }, { value: 'UNENROL', label: t('expiryUNENROL') }];

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const fromIso = toIsoOrNull(from);
    const toIso = toIsoOrNull(to);
    if (fromIso && toIso && toIso <= fromIso) { setError(t('datesInvalid')); return; }
    if (type === 'COHORT' && !cohortId) { setError(t('pickCohort')); return; }
    const periodSeconds = days.trim() === '' ? 0 : Math.round(Number(days) * DAY);
    const maxEnrolled = max.trim() === '' ? 0 : Math.round(Number(max));
    if (!Number.isFinite(periodSeconds) || periodSeconds < 0 || !Number.isFinite(maxEnrolled) || maxEnrolled < 0) { setError(te('generic')); return; }
    setPending(true); setError(null);
    const body = {
      type: editing ? undefined : type, name, roleCode: role, periodSeconds, expiryAction: expiry,
      availableFrom: fromIso ?? undefined, availableTo: toIso ?? undefined, clearAvailability: !fromIso && !toIso && (method?.availableFrom != null || method?.availableTo != null),
      ...(targetsGroup ? (groupId !== NO_GROUP ? { groupId } : method?.groupId ? { clearGroup: true } : {}) : {}),
      ...(type === 'SELF' ? { maxEnrolled, key: removeKey ? '' : key || undefined } : {}),
      ...(type === 'COHORT' ? { removedAction: removed, cohortId: editing ? undefined : cohortId } : {}),
    };
    try {
      if (editing) await api.patch(`tenant/courses/${courseId}/enrol-methods/${method.id}`, body);
      else await api.post(`tenant/courses/${courseId}/enrol-methods`, body);
      toast({ title: editing ? t('methodSaved') : t('methodAdded'), tone: 'success' });
      await onDone();
      onOpenChange(false);
    } catch (e) {
      const code = (e as { code?: string }).code;
      setError(code === 'CONFLICT' ? (type === 'COHORT' ? t('cohortTaken') : t('oneManual')) : enrolErrorMessage(e, t, te('generic')));
    } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={editing ? t('editMethod') : t('addMethod')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {!editing ? <Field htmlFor="md-type" label={t('method')}><Select id="md-type" value={type} onValueChange={(v) => setType(v as MethodType)} options={typeOptions} /></Field> : null}
          <Field htmlFor="md-name" label={t('methodName')}><Input id="md-name" value={name} onChange={(e) => setName(e.target.value)} maxLength={200} /></Field>
          {type === 'COHORT' && !editing ? (
            <Field htmlFor="md-cohort" label={t('cohort')}>
              <Select id="md-cohort" value={cohortId} onValueChange={setCohortId} placeholder={t('pickCohort')} options={cohorts.map((c) => ({ value: c.id, label: c.name }))} />
            </Field>
          ) : null}
          <Field htmlFor="md-role" label={t('defaultRole')}><Select id="md-role" value={role} onValueChange={setRole} options={roles.map((r) => ({ value: r.code, label: r.name }))} /></Field>
          {targetsGroup ? <GroupSelect id="md-group" label={t('groupTarget')} noneLabel={t('noGroupTarget')} groups={groups} value={groupId} onChange={setGroupId} help={t('groupTargetHint')} /> : null}
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="md-days" label={t('duration')} help={t('durationHelp')}><Input id="md-days" type="number" min={0} step={1} value={days} onChange={(e) => setDays(e.target.value)} /></Field>
            <Field htmlFor="md-expiry" label={t('expiryAction')}><Select id="md-expiry" value={expiry} onValueChange={(v) => setExpiry(v as ExpiryAction)} options={actions} /></Field>
          </div>
          {type === 'SELF' ? (
            <>
              <Field htmlFor="md-key" label={t('key')} help={method?.hasKey ? `${t('keySet')}. ${t('keyHelp')}` : t('keyHelp')}>
                <PasswordInput id="md-key" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} value={key} onChange={(e) => setKey(e.target.value)} disabled={removeKey} />
              </Field>
              {method?.hasKey ? <Checkbox id="md-rmkey" checked={removeKey} onCheckedChange={setRemoveKey} label={t('keyRemove')} /> : null}
              <Field htmlFor="md-max" label={t('maxEnrolled')} help={t('maxHelp')}><Input id="md-max" type="number" min={0} step={1} value={max} onChange={(e) => setMax(e.target.value)} /></Field>
            </>
          ) : null}
          {type === 'COHORT' ? <Field htmlFor="md-removed" label={t('removedAction')}><Select id="md-removed" value={removed} onValueChange={(v) => setRemoved(v as ExpiryAction)} options={actions} /></Field> : null}
          {type !== 'COHORT' ? (
            <div className="grid gap-7 sm:grid-cols-2">
              <Field htmlFor="md-from" label={`${t('availability')} — ${t('from')}`}><Input id="md-from" type="datetime-local" value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
              <Field htmlFor="md-to" label={`${t('availability')} — ${t('until')}`}><Input id="md-to" type="datetime-local" value={to} onChange={(e) => setTo(e.target.value)} /></Field>
            </div>
          ) : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{tc('save')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
