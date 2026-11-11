'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Avatar, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Select, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { CourseRole, EnrollableUser, EnrollmentDto } from '@/lib/api/types';
import { useGroupAccess } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';
import { toIsoOrNull } from '@/lib/utils/datetime';
import { GroupSelect, NO_GROUP } from './group-select';
import { useDebounced } from './use-debounced';

export interface EnrolDialogProps { courseId: string; roles: CourseRole[]; groups: GroupDto[]; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

export function EnrolDialog({ courseId, roles, groups, open, onOpenChange, onDone }: EnrolDialogProps) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<Record<string, string>>({});
  const [role, setRole] = useState('student');
  const [startsAt, setStartsAt] = useState('');
  const [endsAt, setEndsAt] = useState('');
  const [group, setGroup] = useState(NO_GROUP);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const q = useDebounced(query.trim());
  const searching = q.length >= 2;
  const { data: found = [], isFetching } = useApiQuery<EnrollableUser[]>(['enrollable', courseId, q], `tenant/courses/${courseId}/enrollable-users?query=${encodeURIComponent(q)}`, { enabled: searching });
  const ids = Object.keys(picked);
  const { data: access } = useGroupAccess(courseId, { enabled: groups.length > 0 });
  const pickGroup = groups.length > 0 && access?.canManage === true;

  const toggle = (u: EnrollableUser, on: boolean) => setPicked((p) => {
    const next = { ...p };
    if (on) next[u.user.id] = u.user.displayName; else delete next[u.user.id];
    return next;
  });
  const reset = () => { setQuery(''); setPicked({}); setStartsAt(''); setEndsAt(''); setGroup(NO_GROUP); setError(null); };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const start = toIsoOrNull(startsAt);
    const end = toIsoOrNull(endsAt);
    if (ids.length === 0) return;
    if (start && end && end <= start) { setError(t('datesInvalid')); return; }
    setPending(true); setError(null);
    try {
      const res = await api.post<EnrollmentDto[]>(`tenant/courses/${courseId}/enrollments`, { userIds: ids, roleCode: role, startsAt: start, endsAt: end, ...(pickGroup && group !== NO_GROUP ? { groupId: group } : {}) });
      toast({ title: t('enrolledCount', { count: res.length }), tone: 'success' });
      await onDone();
      reset();
      onOpenChange(false);
    } catch (e) { setError(enrolErrorMessage(e, t, te('generic'))); } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={(o) => { onOpenChange(o); if (!o) reset(); }}>
      <DialogContent title={t('enrolUsers')} description={t('enrolBody')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="en-search" label={t('searchUsers')} help={searching ? undefined : t('searchHint')}>
            <Input id="en-search" value={query} onChange={(e) => setQuery(e.target.value)} autoComplete="off" />
          </Field>
          {searching ? (
            <ul className="grid max-h-56 gap-3 overflow-y-auto rounded-md border border-border-subtle p-4" aria-busy={isFetching} aria-label={t('searchUsers')}>
              {found.length === 0 ? <li className="text-sm text-fg-muted">{isFetching ? t('searching') : t('noResults')}</li> : found.map((u) => (
                <li key={u.user.id} className="flex items-center gap-4">
                  <Checkbox id={`en-u-${u.user.id}`} checked={u.enrolled || u.user.id in picked} disabled={u.enrolled} onCheckedChange={(on) => toggle(u, on)}
                    label={<span className="inline-flex items-center gap-4"><Avatar name={u.user.displayName} size="sm" seed={u.user.id} />{u.user.displayName}<span className="text-xs text-fg-muted">{u.user.email}</span></span>}
                    description={u.enrolled ? t('alreadyEnrolled') : undefined} />
                </li>
              ))}
            </ul>
          ) : null}
          <p className="text-sm text-fg-muted" aria-live="polite">{t('selected', { count: ids.length })}</p>
          <Field htmlFor="en-role" label={t('role')}>
            <Select id="en-role" value={role} onValueChange={setRole} options={roles.map((r) => ({ value: r.code, label: r.name }))} />
          </Field>
          {pickGroup ? <GroupSelect id="en-group" label={tg('group')} noneLabel={tg('noGroup')} groups={groups} value={group} onChange={setGroup} help={t('enrolGroupHelp')} /> : null}
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="en-start" label={t('startsAt')}><Input id="en-start" type="datetime-local" value={startsAt} onChange={(e) => setStartsAt(e.target.value)} /></Field>
            <Field htmlFor="en-end" label={t('endsAt')}><Input id="en-end" type="datetime-local" value={endsAt} onChange={(e) => setEndsAt(e.target.value)} /></Field>
          </div>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending} disabled={ids.length === 0}>{t('enrolUsers')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
