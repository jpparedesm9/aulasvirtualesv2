'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, Select, useToast, type SelectOption } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { NotificationMode, NotificationPrefs } from '@/lib/api/types';

const DEFAULT = '__default';
const INHERIT = '__inherit';
const ALWAYS = '__always';
const MODES: { mode: NotificationMode; key: 'modeAll' | 'modeInApp' | 'modeNone' }[] = [
  { mode: 'ALL', key: 'modeAll' }, { mode: 'IN_APP', key: 'modeInApp' }, { mode: 'NONE', key: 'modeNone' },
];

/** Preferencias de avisos: cada cambio se envía al instante; si falla se restaura el valor anterior y se avisa. */
export function PreferencesForm({ initial, courses, canSendTest }: { initial: NotificationPrefs; courses: { id: string; name: string }[]; canSendTest: boolean }) {
  const t = useTranslations('notifications');
  const { toast } = useToast();
  const [types, setTypes] = useState(() => Object.fromEntries(initial.types.map((p) => [p.code, p.mode])) as Record<string, NotificationMode>);
  const [overrides, setOverrides] = useState(() => Object.fromEntries(initial.courses.map((c) => [c.courseId, c.mode])) as Record<string, NotificationMode | undefined>);
  const [testing, setTesting] = useState(false);
  // Filas con petición en curso: se bloquean hasta que responde, así los cambios sobre una misma fila nunca se solapan y la vuelta atrás es siempre correcta.
  const [saving, setSaving] = useState<ReadonlySet<string>>(new Set());
  const busy = (key: string, on: boolean) => setSaving((s) => { const n = new Set(s); if (on) n.add(key); else n.delete(key); return n; });

  const modeOptions = MODES.map((m) => ({ value: m.mode, label: t(m.key) }));
  const typeOptions: SelectOption[] = [...modeOptions, { value: DEFAULT, label: t('modeDefault') }];
  const courseOptions: SelectOption[] = [{ value: INHERIT, label: t('modeInherit') }, ...modeOptions];

  /** Aplica `next` ya (UI optimista) y lo deshace con un aviso si la petición falla. */
  const save = async (key: string, path: string, mode: NotificationMode | null, apply: (m: NotificationMode | null) => void, revertTo: NotificationMode | null) => {
    apply(mode);
    busy(key, true);
    try { await api.put(path, { mode }); } catch { apply(revertTo); toast({ title: t('saveError'), tone: 'danger' }); } finally { busy(key, false); }
  };
  const changeType = (code: string, value: string) => {
    const pref = initial.types.find((p) => p.code === code)!;
    const mode = value === DEFAULT ? null : (value as NotificationMode);
    return save(`type:${code}`, `tenant/notifications/preferences/types/${code}`, mode, (m) => setTypes((s) => ({ ...s, [code]: m ?? pref.defaultMode })), types[code]!);
  };
  const changeCourse = (id: string, value: string) =>
    save(`course:${id}`, `tenant/notifications/preferences/courses/${id}`, value === INHERIT ? null : (value as NotificationMode), (m) => setOverrides((s) => ({ ...s, [id]: m ?? undefined })), overrides[id] ?? null);
  const sendTest = async () => {
    setTesting(true);
    try { await api.post('tenant/notifications/test'); toast({ title: t('testSent'), tone: 'success' }); } catch { toast({ title: t('saveError'), tone: 'danger' }); } finally { setTesting(false); }
  };

  return (
    <div className="flex max-w-3xl flex-col gap-8">
      <section aria-labelledby="prefs-types" className="flex flex-col gap-5">
        <h2 id="prefs-types" className="ds-overline">{t('prefsTypes')}</h2>
        <ul className="flex flex-col divide-y divide-border-subtle rounded-lg border border-border-subtle bg-bg-elevated">
          {initial.types.map((p) => (
            <li key={p.code} className="flex flex-col gap-4 px-6 py-5 sm:flex-row sm:items-center sm:justify-between">
              <div className="min-w-0">
                <p className="text-sm font-semibold text-fg-primary">{p.label}</p>
                <p className="text-sm text-fg-muted">{p.description}</p>
              </div>
              {p.mandatory ? (
                <Select className="sm:w-56" aria-label={p.label} value={ALWAYS} onValueChange={() => undefined} disabled options={[{ value: ALWAYS, label: t('modeAlways') }]} />
              ) : (
                <Select className="sm:w-56" aria-label={p.label} value={types[p.code]!} onValueChange={(v) => changeType(p.code, v)} options={typeOptions} disabled={saving.has(`type:${p.code}`)} />
              )}
            </li>
          ))}
        </ul>
      </section>
      {courses.length > 0 ? (
        <section aria-labelledby="prefs-courses" className="flex flex-col gap-5">
          <div>
            <h2 id="prefs-courses" className="ds-overline">{t('prefsCourses')}</h2>
            <p className="mt-2 text-sm text-fg-muted">{t('prefsCoursesHint')}</p>
          </div>
          <ul className="flex flex-col divide-y divide-border-subtle rounded-lg border border-border-subtle bg-bg-elevated">
            {courses.map((c) => (
              <li key={c.id} className="flex flex-col gap-4 px-6 py-5 sm:flex-row sm:items-center sm:justify-between">
                <p className="min-w-0 text-sm font-semibold text-fg-primary">{c.name}</p>
                <Select className="sm:w-56" aria-label={c.name} value={overrides[c.id] ?? INHERIT} onValueChange={(v) => changeCourse(c.id, v)} options={courseOptions} disabled={saving.has(`course:${c.id}`)} />
              </li>
            ))}
          </ul>
        </section>
      ) : null}
      {canSendTest ? <div><Button variant="secondary" loading={testing} onClick={sendTest}>{t('sendTest')}</Button></div> : null}
    </div>
  );
}
