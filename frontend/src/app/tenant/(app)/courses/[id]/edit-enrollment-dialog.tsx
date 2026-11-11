'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Select, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { CourseRole, ParticipantDto } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useGroupAccess } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';
import { AppLink } from '@/components/ui/app-link';
import { GroupSelect, NO_GROUP } from './group-select';

export interface EditEnrollmentDialogProps { courseId: string; participant: ParticipantDto; roles: CourseRole[]; groups: GroupDto[]; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

export function EditEnrollmentDialog({ courseId, participant: p, roles, groups, open, onOpenChange, onDone }: EditEnrollmentDialogProps) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const tge = useTranslations('groups.errors');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const isMembership = p.methodType === 'MEMBERSHIP';
  const protectedByMethod = p.methodType === 'COHORT' || isMembership;
  const [role, setRole] = useState(p.roleCode);
  const [suspended, setSuspended] = useState(p.status === 'SUSPENDED');
  const [startsAt, setStartsAt] = useState(toLocalInput(p.startsAt));
  const [endsAt, setEndsAt] = useState(toLocalInput(p.endsAt));
  const currentGroup = p.groups[0]?.id ?? NO_GROUP;
  const [group, setGroup] = useState(currentGroup);
  const [groupError, setGroupError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const { data: access } = useGroupAccess(courseId, { enabled: groups.length > 0 });
  // Quien está en varios paralelos (un docente) se gestiona en la pantalla de paralelos, no aquí.
  const pickGroup = groups.length > 0 && access?.canManage === true && p.groups.length <= 1;

  const manyGroups = groups.length > 0 && access?.canManage === true && p.groups.length > 1;

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const start = toIsoOrNull(startsAt);
    const end = toIsoOrNull(endsAt);
    if (start && end && end <= start) { setError(t('datesInvalid')); return; }
    setPending(true); setError(null); setGroupError(null);
    try {
      await api.patch(`tenant/courses/${courseId}/enrollments/${p.enrollmentId}`, {
        suspended, roleCode: role !== p.roleCode ? role : undefined,
        startsAt: start ?? undefined, endsAt: end ?? undefined, clearStart: !start && p.startsAt !== null, clearEnd: !end && p.endsAt !== null,
        ...(pickGroup && group !== currentGroup ? (group === NO_GROUP ? { clearGroup: true } : { groupId: group }) : {}),
      });
      toast({ title: t('saved'), tone: 'success' });
      await onDone();
      onOpenChange(false);
    } catch (e) {
      if (isApiError(e) && e.code === 'GROUP_MEMBERSHIP_PROTECTED') setGroupError(groupErrorMessage(e, tge, te('generic')));
      else setError(enrolErrorMessage(e, t, te('generic')));
    } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={`${t('edit')} — ${p.user.displayName}`} description={t('editBody')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {protectedByMethod ? <Alert tone="info">{t(isMembership ? 'protectedMembershipHint' : 'protectedHint')}</Alert> : null}
          <Field htmlFor="ee-role" label={t('role')}>
            <Select id="ee-role" value={role} onValueChange={setRole} disabled={protectedByMethod} options={roles.map((r) => ({ value: r.code, label: r.name }))} />
          </Field>
          {pickGroup ? <GroupSelect id="ee-group" label={tg('group')} noneLabel={tg('noGroup')} groups={groups} value={group} onChange={(v) => { setGroup(v); setGroupError(null); }} error={groupError} /> : null}
          {manyGroups ? <p className="text-sm text-fg-muted">{t('manyGroupsHint')} <AppLink href={`/courses/${encodeURIComponent(courseId)}/groups`} className="underline">{tg('title')}</AppLink>.</p> : null}
          <Checkbox id="ee-suspended" checked={suspended} onCheckedChange={setSuspended} disabled={isMembership} label={t('suspended')} />
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="ee-start" label={t('startsAt')}><Input id="ee-start" type="datetime-local" value={startsAt} onChange={(e) => setStartsAt(e.target.value)} disabled={isMembership} /></Field>
            <Field htmlFor="ee-end" label={t('endsAt')}><Input id="ee-end" type="datetime-local" value={endsAt} onChange={(e) => setEndsAt(e.target.value)} disabled={isMembership} /></Field>
          </div>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending} disabled={isMembership}>{tc('save')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
