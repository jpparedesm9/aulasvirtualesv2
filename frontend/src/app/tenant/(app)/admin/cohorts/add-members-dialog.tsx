'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Avatar, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Textarea, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import type { CohortAddResult, PageResponse, UserAccount } from '@/lib/api/types';
import { useDebounced } from '../../courses/[id]/use-debounced';

export interface AddMembersDialogProps { cohortId: string; memberIds: string[]; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

export function AddMembersDialog({ cohortId, memberIds, open, onOpenChange, onDone }: AddMembersDialogProps) {
  const t = useTranslations('cohorts');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<Record<string, boolean>>({});
  const [logins, setLogins] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const q = useDebounced(query.trim());
  const searching = q.length >= 2;
  const { data, isFetching } = useApiQuery<PageResponse<UserAccount>>(['user-search', q], `tenant/users?size=20&query=${encodeURIComponent(q)}`, { enabled: searching });
  const found = data?.content ?? [];
  const ids = Object.keys(picked).filter((k) => picked[k]);
  const list = logins.split('\n').map((l) => l.trim()).filter(Boolean);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    setPending(true); setError(null);
    try {
      const res = await api.post<CohortAddResult>(`tenant/cohorts/${cohortId}/members`, { userIds: ids, logins: list });
      toast({ title: t('added', { count: res.added.length }), description: res.unknownLogins.length ? t('unknown', { logins: res.unknownLogins.join(', ') }) : undefined, tone: res.unknownLogins.length ? 'info' : 'success' });
      await onDone();
      setPicked({}); setLogins(''); setQuery('');
      onOpenChange(false);
    } catch { setError(te('generic')); } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('addMembers')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="am-search" label={t('searchUsers')} help={searching ? undefined : t('searchHint')}><Input id="am-search" value={query} onChange={(e) => setQuery(e.target.value)} autoComplete="off" /></Field>
          {searching ? (
            <ul className="grid max-h-56 gap-3 overflow-y-auto rounded-md border border-border-subtle p-4" aria-busy={isFetching} aria-label={t('searchUsers')}>
              {found.length === 0 ? <li className="text-sm text-fg-muted">{isFetching ? t('searching') : t('noResults')}</li> : found.map((u) => {
                const already = memberIds.includes(u.id);
                return (
                  <li key={u.id}>
                    <Checkbox id={`am-u-${u.id}`} checked={already || Boolean(picked[u.id])} disabled={already} onCheckedChange={(on) => setPicked((p) => ({ ...p, [u.id]: on }))}
                      label={<span className="inline-flex items-center gap-4"><Avatar name={u.displayName} size="sm" seed={u.id} />{u.displayName}<span className="text-xs text-fg-muted">{u.email}</span></span>}
                      description={already ? t('alreadyMember') : undefined} />
                  </li>
                );
              })}
            </ul>
          ) : null}
          <Field htmlFor="am-logins" label={t('addByLogin')}><Textarea id="am-logins" rows={4} value={logins} onChange={(e) => setLogins(e.target.value)} className="font-mono text-xs" spellCheck={false} /></Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending} disabled={ids.length === 0 && list.length === 0}>{t('addMembers')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
