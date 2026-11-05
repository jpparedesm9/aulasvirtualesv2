'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, FormMessage, Input, Textarea, useToast } from '@/components/ui';
import { assignmentErrorMessage } from '@/lib/assignment/errors';
import { useAssignmentLimits, useCreateAssignment, useUpdateAssignment } from '@/lib/assignment/hooks';
import { normalizePoints } from '@/lib/assignment/rules';
import type { AssignmentDto, CreateAssignmentInput } from '@/lib/assignment/types';
import type { ItemBlock } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';

/** Mismos topes que el servidor (`AssignmentRequests`, `AssignmentService`). */
const TITLE_MAX = 255;
const INSTRUCTIONS_MAX = 10_000;
const FILES_MAX = 10;
const WORDS_MAX = 100_000;
const POINTS_MAX = 1000;
const MIB = 1024 * 1024;
/** Sin dato del servidor (tope aún no cargado o la petición falló) se asume el tope habitual de una entrega. */
const FALLBACK_MB = 25;

export interface AddAssignmentDialogProps {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string;
  /** Alta: la sección donde se crea. */
  sectionId?: string;
  /** Alta: el apartado de la sección (ausente = el que decide el backend). */
  block?: ItemBlock;
  /** Edición: la tarea que se cambia (el formulario parte de sus valores). */
  assignment?: AssignmentDto;
  onCloseAutoFocus?: (e: Event) => void;
}

/** «Tarea» del menú «Agregar»: crea el ítem de material + la configuración de la tarea. Con `assignment`, la edita. */
export function AddAssignmentDialog({ open, onOpenChange, courseId, sectionId, block, assignment, onCloseAutoFocus }: AddAssignmentDialogProps) {
  const t = useTranslations('assignment.dialog');
  const tc = useTranslations('common');
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t(assignment ? 'editTitle' : 'title')} description={t(assignment ? 'editBody' : 'body')} closeLabel={tc('close')} size="lg" onCloseAutoFocus={onCloseAutoFocus}>
        <AssignmentForm courseId={courseId} sectionId={sectionId} block={block} assignment={assignment} onClose={() => onOpenChange(false)} />
      </DialogContent>
    </Dialog>
  );
}

type FieldKey = 'title' | 'instructions' | 'types' | 'maxFiles' | 'maxFileMb' | 'maxWords' | 'openAt' | 'dueAt' | 'cutoffAt' | 'maxPoints';
/** Orden visual: el primer campo con error recibe el foco. */
const ORDER: readonly FieldKey[] = ['title', 'instructions', 'types', 'maxFiles', 'maxFileMb', 'maxWords', 'openAt', 'dueAt', 'cutoffAt', 'maxPoints'];
type Errors = Partial<Record<FieldKey, string>>;
/** Campo del cuerpo del servidor → campo del formulario. */
const SERVER_FIELD: Record<string, FieldKey> = {
  title: 'title', instructions: 'instructions', acceptFiles: 'types', acceptText: 'types', acceptLink: 'types', maxFiles: 'maxFiles', maxFileBytes: 'maxFileMb',
  maxWords: 'maxWords', openAt: 'openAt', dueAt: 'dueAt', cutoffAt: 'cutoffAt', maxPoints: 'maxPoints',
};

const wholeNumber = (s: string): number | null => (/^\d+$/.test(s.trim()) ? Number(s.trim()) : null);

// El formulario se monta al abrir: su estado empieza siempre desde los valores de la tarea (o vacío).
function AssignmentForm({ courseId, sectionId, block, assignment, onClose }: { courseId: string; sectionId?: string; block?: ItemBlock; assignment?: AssignmentDto; onClose: () => void }) {
  const t = useTranslations('assignment.dialog');
  const tErr = useTranslations('assignment.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const { data: limits } = useAssignmentLimits(courseId);
  const create = useCreateAssignment(courseId);
  const update = useUpdateAssignment(courseId, assignment?.itemId ?? '');
  const uid = useId();
  const id = (k: string) => `${uid}-${k}`;
  const initialMb = assignment ? String(Math.max(1, Math.round(assignment.maxFileBytes / MIB))) : '';
  const [title, setTitle] = useState(assignment?.title ?? '');
  const [instructions, setInstructions] = useState(assignment?.instructions ?? '');
  const [acceptText, setAcceptText] = useState(assignment?.acceptText ?? true);
  const [acceptLink, setAcceptLink] = useState(assignment?.acceptLink ?? false);
  const [acceptFiles, setAcceptFiles] = useState(assignment?.acceptFiles ?? false);
  const [maxFiles, setMaxFiles] = useState(String(assignment?.maxFiles ?? 3));
  const [maxFileMb, setMaxFileMb] = useState(initialMb);
  const [maxWords, setMaxWords] = useState(assignment?.maxWords ? String(assignment.maxWords) : '');
  const [openAt, setOpenAt] = useState(toLocalInput(assignment?.openAt));
  const [dueAt, setDueAt] = useState(toLocalInput(assignment?.dueAt));
  const [cutoffAt, setCutoffAt] = useState(toLocalInput(assignment?.cutoffAt));
  const [maxPoints, setMaxPoints] = useState(assignment ? String(assignment.maxPoints) : '');
  const [errors, setErrors] = useState<Errors>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  // El cerrojo síncrono evita crear dos tareas con un doble clic (el estado `pending` llega en el render siguiente).
  const locked = useRef(false);
  // Tope efectivo por archivo de entrega (el que impone el servidor), no el del material.
  const capMb = limits ? Math.max(1, Math.floor(limits.maxFileBytes / MIB)) : FALLBACK_MB;
  // El valor mostrado nunca supera el tope: si el de partida (p. ej. de una tarea antigua) lo excede, se muestra y envía el tope.
  const shownMb = maxFileMb === initialMb && maxFileMb !== '' && Number(maxFileMb) > capMb ? String(capMb) : maxFileMb;

  // El campo con error se enfoca cuando el formulario ya no está deshabilitado (un campo `disabled` no admite foco).
  const toFocus = useRef<FieldKey | null>(null);
  useEffect(() => {
    if (pending || !toFocus.current) return;
    const key = toFocus.current;
    toFocus.current = null;
    // El grupo de tipos enfoca su primera casilla; el resto de los campos comparten `id-<clave>`.
    document.getElementById(`${uid}-${key === 'types' ? 'text' : key}`)?.focus();
  }, [pending, uid]);
  const focusFirst = (e: Errors) => {
    toFocus.current = ORDER.find((k) => e[k]) ?? null;
    // Sin envío en curso no hay render pendiente que dispare el efecto: se enfoca ya.
    if (!locked.current && toFocus.current) {
      const key = toFocus.current;
      toFocus.current = null;
      document.getElementById(`${uid}-${key === 'types' ? 'text' : key}`)?.focus();
    }
  };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (locked.current) return;
    const cleanTitle = title.trim();
    const cleanInstructions = instructions.trim();
    const open = toIsoOrNull(openAt);
    const due = toIsoOrNull(dueAt);
    const cutoff = toIsoOrNull(cutoffAt);
    const points = normalizePoints(maxPoints);
    const files = wholeNumber(maxFiles);
    const mb = wholeNumber(shownMb);
    const words = wholeNumber(maxWords);
    // El primer campo (en orden visual) cuya fecha es anterior a la de un campo previo con fecha: ahí se marca y se enfoca el error.
    let outOfOrder: 'openAt' | 'dueAt' | 'cutoffAt' | null = null;
    let prev: number | null = null;
    for (const [key, iso] of [['openAt', open], ['dueAt', due], ['cutoffAt', cutoff]] as const) {
      if (iso === null) continue;
      const ms = new Date(iso).getTime();
      if (prev !== null && ms < prev && outOfOrder === null) outOfOrder = key;
      prev = prev === null ? ms : Math.max(prev, ms);
    }
    const orderError = (key: 'openAt' | 'dueAt' | 'cutoffAt') => (outOfOrder === key ? t('datesOrder') : undefined);
    const next: Errors = {
      title: !cleanTitle ? t('titleRequired') : cleanTitle.length > TITLE_MAX ? t('titleTooLong', { max: TITLE_MAX }) : undefined,
      instructions: !cleanInstructions ? t('instructionsRequired') : cleanInstructions.length > INSTRUCTIONS_MAX ? t('instructionsTooLong', { max: INSTRUCTIONS_MAX }) : undefined,
      types: !acceptText && !acceptLink && !acceptFiles ? t('typeRequired') : undefined,
      maxFiles: acceptFiles && (files === null || files < 1 || files > FILES_MAX) ? t('maxFilesInvalid') : undefined,
      maxFileMb: acceptFiles && shownMb.trim() !== '' && (mb === null || mb < 1 || mb > capMb) ? t('maxFileMbInvalid', { max: capMb }) : undefined,
      maxWords: acceptText && maxWords.trim() !== '' && (words === null || words < 1 || words > WORDS_MAX) ? t('maxWordsInvalid', { max: WORDS_MAX }) : undefined,
      openAt: openAt && !open ? t('invalidDate') : undefined,
      dueAt: dueAt && !due ? t('invalidDate') : orderError('dueAt'),
      cutoffAt: cutoffAt && !cutoff ? t('invalidDate') : orderError('cutoffAt'),
      maxPoints: points === null || points <= 0 || points > POINTS_MAX ? t('pointsInvalid') : undefined,
    };
    setErrors(next);
    setFormError(null);
    if (ORDER.some((k) => next[k])) { focusFirst(next); return; }
    locked.current = true;
    setPending(true);
    const common = {
      title: cleanTitle, instructions: cleanInstructions, acceptFiles, acceptText, acceptLink,
      ...(acceptFiles ? { maxFiles: files! } : {}),
      // Vacío = el servidor usa el tope de la institución (alta) o deja el que tenía (edición); en edición solo viaja si el docente lo cambió.
      ...(acceptFiles && mb !== null && (!assignment || shownMb.trim() !== initialMb) ? { maxFileBytes: mb * MIB } : {}),
      openAt: open, dueAt: due, cutoffAt: cutoff, maxPoints: points!,
    };
    try {
      if (assignment) {
        // `0` quita el límite de palabras; sin tipo «texto» no se toca.
        await update.mutateAsync({ ...common, ...(acceptText ? { maxWords: words ?? 0 } : {}) });
      } else {
        const input: CreateAssignmentInput = { ...common, ...(acceptText && words !== null ? { maxWords: words } : {}), ...(block ? { block } : {}) };
        await create.mutateAsync({ sectionId: sectionId ?? '', input });
      }
      toast({ title: t(assignment ? 'saved' : 'created'), tone: 'success' });
      onClose();
    } catch (err) {
      // Un 422 con campo se enseña junto a ese campo (con su foco); lo demás, en la alerta del formulario.
      const fieldErrors: Errors = {};
      if (isApiError(err)) for (const [k, msg] of Object.entries(err.fieldErrors)) { const f = SERVER_FIELD[k]; if (f && msg) fieldErrors[f] = msg; }
      if (ORDER.some((k) => fieldErrors[k])) { setErrors(fieldErrors); focusFirst(fieldErrors); } else setFormError(assignmentErrorMessage(err, tErr));
      locked.current = false;
      setPending(false);
    }
  };

  const invalid = (k: FieldKey) => Boolean(errors[k]);
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={id('title')} label={t('titleLabel')} error={errors.title} required requiredLabel={tc('required')}>
        <Input id={id('title')} value={title} maxLength={TITLE_MAX} onChange={(e) => setTitle(e.target.value)} disabled={pending} invalid={invalid('title')} />
      </Field>
      <Field htmlFor={id('instructions')} label={t('instructionsLabel')} help={t('instructionsHelp')} error={errors.instructions} required requiredLabel={tc('required')}>
        <Textarea id={id('instructions')} value={instructions} maxLength={INSTRUCTIONS_MAX} rows={6} onChange={(e) => setInstructions(e.target.value)} disabled={pending} invalid={invalid('instructions')} />
      </Field>

      <fieldset className="grid gap-4" aria-describedby={`${id('types')}-help`}>
        <legend className="mb-3 text-sm font-medium text-fg-default">{t('typesLabel')}</legend>
        <p id={`${id('types')}-help`} className="text-xs text-fg-muted">{t('typesHelp')}</p>
        <Checkbox id={id('text')} checked={acceptText} onCheckedChange={setAcceptText} disabled={pending} label={t('acceptText')} aria-invalid={invalid('types') || undefined} />
        <Checkbox id={id('link')} checked={acceptLink} onCheckedChange={setAcceptLink} disabled={pending} label={t('acceptLink')} aria-invalid={invalid('types') || undefined} />
        <Checkbox id={id('files')} checked={acceptFiles} onCheckedChange={setAcceptFiles} disabled={pending} label={t('acceptFiles')} aria-invalid={invalid('types') || undefined} />
        {errors.types ? <FormMessage tone="error">{errors.types}</FormMessage> : null}
      </fieldset>

      {acceptFiles ? (
        <div className="grid gap-7 sm:grid-cols-2">
          <Field htmlFor={id('maxFiles')} label={t('maxFiles')} help={t('maxFilesHelp')} error={errors.maxFiles}>
            <Input id={id('maxFiles')} type="number" inputMode="numeric" min={1} max={FILES_MAX} value={maxFiles} onChange={(e) => setMaxFiles(e.target.value)} disabled={pending} invalid={invalid('maxFiles')} />
          </Field>
          <Field htmlFor={id('maxFileMb')} label={t('maxFileMb')} help={t('maxFileMbHelp', { max: capMb })} error={errors.maxFileMb}>
            <Input id={id('maxFileMb')} type="number" inputMode="numeric" min={1} max={capMb} value={shownMb} onChange={(e) => setMaxFileMb(e.target.value)} disabled={pending} invalid={invalid('maxFileMb')} />
          </Field>
        </div>
      ) : null}
      {acceptText ? (
        <Field htmlFor={id('maxWords')} label={t('maxWords')} help={t('maxWordsHelp')} error={errors.maxWords}>
          <Input id={id('maxWords')} type="number" inputMode="numeric" min={1} max={WORDS_MAX} value={maxWords} onChange={(e) => setMaxWords(e.target.value)} disabled={pending} invalid={invalid('maxWords')} />
        </Field>
      ) : null}

      <div className="grid gap-7 sm:grid-cols-3">
        <Field htmlFor={id('openAt')} label={t('openAt')} help={t('openAtHelp')} error={errors.openAt}>
          <Input id={id('openAt')} type="datetime-local" value={openAt} onChange={(e) => setOpenAt(e.target.value)} disabled={pending} invalid={invalid('openAt')} />
        </Field>
        <Field htmlFor={id('dueAt')} label={t('dueAt')} help={t('dueAtHelp')} error={errors.dueAt}>
          <Input id={id('dueAt')} type="datetime-local" value={dueAt} onChange={(e) => setDueAt(e.target.value)} disabled={pending} invalid={invalid('dueAt')} />
        </Field>
        <Field htmlFor={id('cutoffAt')} label={t('cutoffAt')} help={t('cutoffAtHelp')} error={errors.cutoffAt}>
          <Input id={id('cutoffAt')} type="datetime-local" value={cutoffAt} onChange={(e) => setCutoffAt(e.target.value)} disabled={pending} invalid={invalid('cutoffAt')} />
        </Field>
      </div>

      <Field htmlFor={id('maxPoints')} label={t('maxPoints')} help={t('maxPointsHelp')} error={errors.maxPoints} required requiredLabel={tc('required')}>
        <Input id={id('maxPoints')} inputMode="decimal" value={maxPoints} onChange={(e) => setMaxPoints(e.target.value)} disabled={pending} invalid={invalid('maxPoints')} />
      </Field>

      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose} disabled={pending}>{tc('cancel')}</Button>
        <Button type="submit" loading={pending}>{t(assignment ? 'save' : 'create')}</Button>
      </DialogFooter>
    </form>
  );
}
