'use client';
import { useTranslations } from 'next-intl';
import { useRef, useState, type FormEvent } from 'react';
import { Alert, Avatar, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { PageResponse, ParticipantDto, UserRef } from '@/lib/api/types';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useAddGroupMembers } from '@/lib/groups/hooks';
import type { GroupDto, MemberResult } from '@/lib/groups/types';
import { useDebounced } from '../use-debounced';

export interface AddMembersDialogProps { courseId: string; group: GroupDto; onClose: () => void }

/** Busca entre los matriculados del curso, elige a varios y, al añadirlos, muestra qué pasó con cada uno. */
export function AddMembersDialog({ courseId, group, onClose }: AddMembersDialogProps) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const add = useAddGroupMembers(courseId);
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<Record<string, UserRef>>({});
  const [results, setResults] = useState<MemberResult[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Un envío a la vez: `isPending` de la mutación llega con retraso y un segundo submit podría colarse.
  const sending = useRef(false);
  const q = useDebounced(query.trim());
  const { data, isFetching } = useApiQuery<PageResponse<ParticipantDto>>(['participants', courseId, 'group-candidates', q], `tenant/courses/${courseId}/participants?size=50${q ? `&query=${encodeURIComponent(q)}` : ''}`);
  // Una persona con varias matrículas sale una sola vez.
  const found = [...new Map((data?.content ?? []).map((p) => [p.user.id, p])).values()];
  const ids = Object.keys(picked);

  const toggle = (p: ParticipantDto, on: boolean) => setPicked((prev) => {
    const next = { ...prev };
    if (on) next[p.user.id] = p.user; else delete next[p.user.id];
    return next;
  });
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (ids.length === 0 || sending.current) return;
    sending.current = true;
    setError(null);
    try { setResults(await add.mutateAsync({ groupId: group.id, userIds: ids })); }
    catch (e) { setError(groupErrorMessage(e, te, te('generic'))); }
    finally { sending.current = false; }
  };

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('addTitle', { name: group.name })} description={results ? undefined : t('addBody')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        {results ? (
          <div className="grid gap-7">
            <ul className="grid gap-3" aria-label={t('result')}>
              {results.map((r) => (
                <li key={r.userId} className="flex flex-wrap items-baseline justify-between gap-x-5 gap-y-1">
                  <span className="font-medium text-fg-primary">{picked[r.userId]?.displayName ?? r.userId}</span>
                  <span className="text-sm text-fg-muted">{t(`outcome.${r.outcome}`)}</span>
                </li>
              ))}
            </ul>
            <DialogFooter className="mt-0"><Button onClick={onClose}>{t('done')}</Button></DialogFooter>
          </div>
        ) : (
          <form onSubmit={submit} noValidate className="grid gap-7">
            {error ? <Alert tone="danger">{error}</Alert> : null}
            <Field htmlFor="grp-add-search" label={t('search')}>
              <Input id="grp-add-search" value={query} onChange={(e) => setQuery(e.target.value)} autoComplete="off" />
            </Field>
            <ul className="grid max-h-56 gap-3 overflow-y-auto rounded-md border border-border-subtle p-4" aria-busy={isFetching} aria-label={t('searchResults')}>
              {found.length === 0 ? <li className="text-sm text-fg-muted">{isFetching ? t('searching') : t('noResults')}</li> : found.map((p) => (
                <li key={p.user.id}>
                  <Checkbox id={`grp-add-${p.user.id}`} checked={p.user.id in picked} onCheckedChange={(on) => toggle(p, on)}
                    label={<span className="inline-flex flex-wrap items-center gap-x-4"><Avatar name={p.user.displayName} size="sm" seed={p.user.id} />{p.user.displayName}<span className="text-xs text-fg-muted">{p.user.email}</span></span>}
                    description={p.groups.length > 0 ? t('currentGroups', { names: p.groups.map((g) => g.name).join(', ') }) : undefined} />
                </li>
              ))}
            </ul>
            <p className="text-sm text-fg-muted" aria-live="polite">{t('selected', { count: ids.length })}</p>
            <DialogFooter className="mt-0">
              <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
              <Button type="submit" loading={add.isPending} disabled={ids.length === 0}>{t('submit')}</Button>
            </DialogFooter>
          </form>
        )}
      </DialogContent>
    </Dialog>
  );
}
