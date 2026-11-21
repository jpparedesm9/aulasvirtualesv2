'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Dialog, DialogContent, DialogFooter, EmptyState, Field, Input, Skeleton, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { useBillingProfiles, useDeleteBillingProfile, useUpdateBillingProfile } from '@/lib/billing-profiles/hooks';
import { isReadable, type BillingProfile, type ProfileData, type ProfileScope, type ReadableProfile } from '@/lib/billing-profiles/types';
import { BillingFields, maskIdentification, trimProfileData, validateProfileData, type ProfileErrors } from './billing-fields';

const LABEL_MAX = 40;

export interface ProfilesDialogProps { scope: ProfileScope; open: boolean; onOpenChange: (open: boolean) => void }

/**
 * Lo que el servidor rechazó, como errores de campo (`payer.<campo>`, `label`); `null` si no es un 422 de un campo conocido. El nombre, la
 * dirección y el teléfono que llegan al servidor ya pasaron la validación del cliente: su rechazo es «no es válido», no «obligatorio».
 */
function serverErrors(error: unknown): { fields: ProfileErrors; label: boolean } | null {
  if (!isApiError(error) || error.status !== 422) return null;
  const field = error.problem?.field ?? Object.keys(error.fieldErrors)[0] ?? '';
  if (field === 'label') return { fields: {}, label: true };
  const name = field.replace(/^payer\./, '');
  switch (name) {
    case 'identification': return { fields: { identification: 'identification' }, label: false };
    case 'idType': return { fields: { identification: 'idTypeMismatch' }, label: false };
    case 'email': return { fields: { email: 'emailInvalid' }, label: false };
    case 'name': case 'address': case 'phone': return { fields: { [name]: 'invalid' }, label: false };
    default: return null;
  }
}

/**
 * Perfiles de facturación guardados de un ámbito: consultar, editar, marcar como predeterminado y borrar, sin comprar nada (spec §5.3).
 * Crear perfiles ocurre en el checkout, junto con el consentimiento. Uno que el servidor ya no puede leer (`readable: false`) se lista como
 * «No se pueden leer» y solo se puede borrar.
 */
export function ProfilesDialog({ scope, open, onOpenChange }: ProfilesDialogProps) {
  const t = useTranslations('billingProfiles');
  const { toast } = useToast();
  const listing = useBillingProfiles(scope);
  const update = useUpdateBillingProfile();
  const remove = useDeleteBillingProfile();
  const [editing, setEditing] = useState<ReadableProfile | null>(null);
  const [toDelete, setToDelete] = useState<BillingProfile | null>(null);
  const [failure, setFailure] = useState<string | null>(null);

  const failed = (error: unknown) => {
    setFailure(isApiErrorUnavailable(error) ? t('dialog.unavailable') : t('dialog.failed'));
  };
  const makeDefault = async (p: ReadableProfile) => {
    setFailure(null);
    try {
      await update.mutateAsync({ id: p.id, body: { ...p.data, label: p.label, isDefault: true } });
      toast({ title: t('dialog.defaultSet'), tone: 'success' });
    } catch (e) { failed(e); }
  };
  const confirmDelete = async () => {
    if (!toDelete) return;
    await remove.mutateAsync(toDelete.id);
    setToDelete(null);
    toast({ title: t('dialog.deleted'), tone: 'success' });
  };

  const profiles = listing.data?.profiles ?? [];
  return (
    <>
      <Dialog open={open} onOpenChange={(o) => { if (!o) { setEditing(null); setFailure(null); } onOpenChange(o); }}>
        <DialogContent size="lg" closeLabel={t('dialog.close')}
          title={editing ? t('dialog.editTitle') : t('dialog.title')}
          description={scope === 'INSTITUTION' ? t('dialog.descriptionInstitution') : t('dialog.descriptionPersonal')}>
          {editing ? (
            <EditForm key={editing.id} profile={editing} saving={update.isPending} onCancel={() => setEditing(null)}
              onSave={async (body) => {
                try { await update.mutateAsync({ id: editing.id, body }); } catch (e) { const mapped = serverErrors(e); if (mapped) return mapped; throw e; }
                setEditing(null);
                toast({ title: t('dialog.saved'), tone: 'success' });
                return null;
              }} />
          ) : (
            <div className="grid gap-6">
              {failure ? <Alert tone="danger">{failure}</Alert> : null}
              {listing.isPending ? (
                <div role="status" className="grid gap-4"><span className="sr-only">{t('dialog.loading')}</span><Skeleton variant="rect" className="h-20" /><Skeleton variant="rect" className="h-20" /></div>
              ) : listing.isError ? (
                <Alert tone="danger" action={<Button type="button" variant="secondary" size="sm" onClick={() => void listing.refetch()}>{t('dialog.retry')}</Button>}>{t('dialog.loadError')}</Alert>
              ) : profiles.length === 0 ? (
                <EmptyState title={t('dialog.emptyTitle')} description={t('dialog.emptyDescription')} />
              ) : (
                <ul className="grid gap-4">
                  {profiles.map((p) => isReadable(p) ? (
                    <li key={p.id} className="grid gap-4 rounded-lg border border-border-subtle p-6 sm:grid-cols-[1fr_auto] sm:items-center">
                      <div className="grid min-w-0 gap-1">
                        <div className="flex flex-wrap items-center gap-3">
                          <p className="truncate text-sm font-semibold text-fg-primary">{p.label ?? t('dialog.unlabeled')}</p>
                          {p.isDefault ? <Badge tone="accent">{t('dialog.default')}</Badge> : null}
                        </div>
                        <p className="truncate text-sm text-fg-default">{p.data.name}</p>
                        <p className="truncate text-xs text-fg-muted">{maskIdentification(p.data.identification)} · {p.data.email}</p>
                      </div>
                      <div className="flex flex-wrap gap-3 sm:justify-end">
                        {p.isDefault ? null : <Button type="button" variant="ghost" size="sm" disabled={update.isPending} onClick={() => void makeDefault(p)}>{t('dialog.makeDefault')}</Button>}
                        <Button type="button" variant="secondary" size="sm" aria-label={`${t('dialog.edit')}: ${p.label ?? p.data.name}`} onClick={() => { setFailure(null); setEditing(p); }}>{t('dialog.edit')}</Button>
                        <Button type="button" variant="danger" size="sm" aria-label={`${t('dialog.delete')}: ${p.label ?? p.data.name}`} onClick={() => { setFailure(null); setToDelete(p); }}>{t('dialog.delete')}</Button>
                      </div>
                    </li>
                  ) : (
                    <li key={p.id} className="grid gap-4 rounded-lg border border-border-subtle p-6 sm:grid-cols-[1fr_auto] sm:items-center">
                      <div className="grid min-w-0 gap-1">
                        <div className="flex flex-wrap items-center gap-3">
                          <p className="truncate text-sm font-semibold text-fg-primary">{p.label ?? t('dialog.unlabeled')}</p>
                          <Badge tone="warning">{t('dialog.unreadable')}</Badge>
                        </div>
                        <p className="text-xs text-fg-muted">{t('dialog.unreadableHelp')}</p>
                      </div>
                      <div className="flex flex-wrap gap-3 sm:justify-end">
                        <Button type="button" variant="danger" size="sm" aria-label={`${t('dialog.delete')}: ${p.label ?? t('dialog.unreadable')}`} onClick={() => { setFailure(null); setToDelete(p); }}>{t('dialog.delete')}</Button>
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}
        </DialogContent>
      </Dialog>
      {/* un borrado que falla cierra la confirmación: el aviso queda en el diálogo de debajo, que es el que se ve */}
      <AlertDialog open={toDelete !== null} onOpenChange={(o) => { if (!o) setToDelete(null); }}>
        <AlertDialogContent title={t('dialog.deleteTitle')} description={t('dialog.deleteDescription')} tone="danger" confirmLabel={t('dialog.deleteConfirm')}
          cancelLabel={t('dialog.cancel')} onConfirm={confirmDelete} onError={(e) => { setToDelete(null); failed(e); }} />
      </AlertDialog>
    </>
  );
}

interface EditFormProps {
  profile: ReadableProfile;
  saving: boolean;
  onCancel: () => void;
  /** Devuelve los errores que el servidor rechazó, o `null` si se guardó. Un fallo de otro tipo se propaga. */
  onSave: (body: ProfileData & { label: string | null; isDefault: boolean }) => Promise<{ fields: ProfileErrors; label: boolean } | null>;
}

function EditForm({ profile, saving, onCancel, onSave }: EditFormProps) {
  const t = useTranslations('billingProfiles');
  const [values, setValues] = useState<ProfileData>(profile.data);
  const [label, setLabel] = useState(profile.label ?? '');
  const [errors, setErrors] = useState<ProfileErrors>({});
  const [labelError, setLabelError] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setFailure(null);
    const found = validateProfileData(values);
    const tooLongLabel = Array.from(label.trim()).length > LABEL_MAX;
    setErrors(found);
    setLabelError(tooLongLabel);
    if (Object.keys(found).length > 0 || tooLongLabel) return;
    try {
      const rejected = await onSave({ ...trimProfileData(values), label: label.trim() || null, isDefault: profile.isDefault });
      if (rejected) { setErrors(rejected.fields); setLabelError(rejected.label); }
    } catch (err) {
      setFailure(isApiErrorUnavailable(err) ? t('dialog.unavailable') : t('dialog.failed'));
    }
  };

  return (
    <form onSubmit={(e) => void submit(e)} noValidate className="grid gap-7">
      {failure ? <Alert tone="danger">{failure}</Alert> : null}
      <Field htmlFor="profile-edit-label" label={t('fields.label')} help={t('labelHelp')} error={labelError ? t('errors.labelTooLong') : undefined}>
        <Input id="profile-edit-label" value={label} maxLength={LABEL_MAX + 10} disabled={saving} onChange={(e) => setLabel(e.target.value)} />
      </Field>
      <BillingFields idPrefix="profile-edit" values={values} errors={errors} disabled={saving} onChange={setValues} />
      <DialogFooter>
        <Button type="button" variant="secondary" disabled={saving} onClick={onCancel}>{t('dialog.cancel')}</Button>
        <Button type="submit" loading={saving}>{t('dialog.saveChanges')}</Button>
      </DialogFooter>
    </form>
  );
}

function isApiErrorUnavailable(error: unknown): boolean {
  return isApiError(error) && error.code === 'BILLING_PROFILE_UNAVAILABLE';
}
