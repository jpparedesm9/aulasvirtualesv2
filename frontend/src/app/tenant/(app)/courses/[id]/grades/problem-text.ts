import { useLocale, useTranslations } from 'next-intl';
import { errorKey, fieldProblems, structureErrorKey, type FieldProblem } from '@/lib/gradebook/errors';
import { formatPercent } from '@/lib/gradebook/format';

/**
 * Textos de los errores de una escritura de la estructura: `ofField`, el de un 422 por campo (con su suma, si la trae); `ofError`, el del
 * primer 422 o, si no lo hay, el del código del dominio. Aparte de los diálogos: el panel de la estructura lo usa al montarse sin
 * llevarse el código de ningún diálogo.
 */
export function useProblemText() {
  const t = useTranslations('gradebook');
  const locale = useLocale();
  const ofField = (p: FieldProblem) => t(structureErrorKey(p.reason) as 'errors.generic', { sum: formatPercent(p.sum ?? 0, locale) });
  const ofError = (e: unknown): string => {
    const p = fieldProblems(e)[0];
    return p ? ofField(p) : t(errorKey(e) as 'errors.generic');
  };
  return { ofField, ofError };
}
