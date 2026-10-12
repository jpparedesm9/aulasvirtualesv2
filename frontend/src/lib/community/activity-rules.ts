import type { ActivityDto, SpaceInfo } from './types';

/** Lo que falta por hacer a un estudiante en la actividad (clave de `community.activity.missing.*`). */
export type Missing = 'respond' | 'openTopic' | 'topicUsed';

export interface ActivityRules {
  /** Puede abrir un tema ahora: espacio escribible, permiso y la política (spec §6; el backend la repite). */
  canCompose: boolean;
  missing: Missing | null;
  /** `RESPOND_FIRST`: aún no respondió, así que no ve las respuestas de los demás. */
  respondFirstLocked: boolean;
}

/**
 * Reglas de participación de la actividad vistas desde quien pregunta. Quien modera nunca queda restringido; el muro decide `canPost` y
 * `writable` igual (`SpaceInfo`), la política añade quién abre temas.
 */
export function activityRules(a: ActivityDto, space: SpaceInfo): ActivityRules {
  const student = !space.canModerate;
  const active = space.writable && space.canPost;
  const policy = a.policy;
  const topicsByStaffOnly = policy === 'SINGLE_DEBATE' || policy === 'RESPOND_FIRST';
  const onePerStudent = policy === 'ONE_PER_STUDENT';
  const canCompose = active && !(student && topicsByStaffOnly) && !(student && onePerStudent && a.myTopics >= 1);
  let missing: Missing | null = null;
  if (student && space.canPost) {
    if (topicsByStaffOnly && space.writable && a.myReplies === 0) missing = 'respond';
    else if (onePerStudent) missing = a.myTopics >= 1 ? 'topicUsed' : space.writable ? 'openTopic' : null;
  }
  return { canCompose, missing, respondFirstLocked: policy === 'RESPOND_FIRST' && student && space.writable && a.myReplies === 0 };
}
