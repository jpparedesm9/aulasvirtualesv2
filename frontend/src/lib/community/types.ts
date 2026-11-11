import type { ItemBlock } from '@/lib/api/types';

/** Categorías del foro (el filtro «Todos» es la ausencia de categoría). */
export type ForumCategory = 'ANNOUNCEMENTS' | 'QUESTIONS' | 'INTRODUCTIONS' | 'GENERAL';
export type ReactionKind = 'LIKE' | 'HELPED' | 'CELEBRATE';

/** Autor visible; `null` en las vistas si la cuenta se borró. */
export interface AuthorView { id: string; name: string }

/** Reacciones del mensaje raíz de un tema en el muro; `mine` es la del usuario o nulo. */
export interface TopicReactions { LIKE: number; HELPED: number; CELEBRATE: number; mine: ReactionKind | null }

/** `title` y `excerpt` llegan nulos si la raíz está oculta y quien pregunta no modera ni es su autor. */
export interface TopicSummary {
  id: string;
  category: ForumCategory;
  title: string | null;
  author: AuthorView | null;
  pinned: boolean;
  closed: boolean;
  unread: boolean;
  replyCount: number;
  lastActivityAt: string;
  createdAt: string;
  excerpt: string | null;
  reactions: TopicReactions;
  /** El mensaje raíz está oculto. */
  hidden: boolean;
  /** Tiene una respuesta aceptada (solo en actividades con «aceptar respuestas»). */
  resolved: boolean;
  /** Solo en espacios de vídeo: segundo del comentario. Se muestra siempre desde aquí, nunca desde `title` (que un comentario oculto no trae). */
  videoSecond?: number;
  /** Hasta 3 de los últimos en comentar (el más reciente primero, sin repetir); vacío si nadie comentó. */
  participants: AuthorView[];
  /** URL firmada de la primera imagen adjunta al mensaje raíz; nula sin imagen o si la raíz no es visible. */
  thumbnail: string | null;
}

export interface TopicPage { items: TopicSummary[]; nextCursor: string | null }

export interface AttachmentView { assetId: string; filename: string; contentType: string; sizeBytes: number; url: string }

/** `counts` va vacío si el mensaje no es visible para quien pregunta. */
export interface PostReactions { counts: Partial<Record<ReactionKind, number>>; mine: ReactionKind | null }

/** Un mensaje oculto o eliminado llega con `body = null` a quien no modera ni es su autor (los eliminados, siempre). */
export interface PostView {
  id: string;
  parentId: string | null;
  depth: number;
  author: AuthorView | null;
  body: string | null;
  hidden: boolean;
  deleted: boolean;
  editedAt: string | null;
  createdAt: string;
  attachments: AttachmentView[];
  reactions: PostReactions;
  canEdit: boolean;
  canDelete: boolean;
  /** Solo en actividades: se creó después de la fecha límite. Falso en el muro. */
  late: boolean;
  /** Es la respuesta aceptada del tema; falso si el mensaje está oculto o eliminado. */
  accepted: boolean;
}

export interface TopicView { topic: TopicSummary; posts: PostView[]; nextCursor: string | null }

/** `postId` nulo: acierto en el título de un tema con la raíz oculta; `topicTitle` nulo: no se puede ver la raíz; `snippet`, texto plano. */
export interface SearchHit {
  topicId: string;
  postId: string | null;
  topicTitle: string | null;
  snippet: string | null;
  author: AuthorView | null;
  createdAt: string;
  category: ForumCategory;
}
export interface SearchPage { items: SearchHit[]; nextCursor: string | null }

/** Búsqueda por significado: `NOT_READY` (aún se están preparando los mensajes), `UNAVAILABLE` (servicio o cupo) y `NOT_IN_PLAN` (el plan de la institución no incluye IA) llegan como 200 sin resultados. */
export type SemanticStatus = 'OK' | 'NOT_READY' | 'UNAVAILABLE' | 'NOT_IN_PLAN';
/** `score`: parecido semántico de 0 a 1 (el servidor ya ordena de mayor a menor). */
export type SemanticHit = SearchHit & { score: number };
/** Sin cursor: una sola página con los mejores resultados. */
export interface SemanticPage { items: SemanticHit[]; status: SemanticStatus }

export interface ReportedPost { id: string; author: AuthorView | null; body: string | null; hidden: boolean; deleted: boolean; createdAt: string }
export interface ReportedTopic { id: string; title: string | null }
export interface ReportView { id: string; reason: string; createdAt: string; reporter: AuthorView | null; post: ReportedPost; topic: ReportedTopic }
export interface ReportPage { items: ReportView[]; nextCursor: string | null }

export type ReportResolution = 'DISMISSED' | 'HIDDEN';

export interface WallTopicInput { category: ForumCategory; title: string; body: string; attachmentIds?: string[] }
/** Comentario de un vídeo: sin título, categoría ni adjuntos; `videoSecond` es un entero 0..86399. */
export interface VideoTopicInput { body: string; videoSecond: number }
export type CreateTopicInput = WallTopicInput | VideoTopicInput;
export interface ReplyInput { topicId: string; parentId: string; body: string; attachmentIds?: string[] }

/**
 * Estado del espacio y permisos del llamante. `canPost` es solo la capability: se compone con `writable`. `courseReadOnly`: el periodo del
 * curso está cerrado (es la causa de que `writable` sea falso, y no se puede reabrir).
 */
export interface SpaceInfo { courseId: string; spaceId: string; kind: SpaceKind; writable: boolean; reopened: boolean; canPost: boolean; canAnnounce: boolean; canModerate: boolean; canReopen: boolean; courseReadOnly: boolean }

export interface AttachmentTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface CompletedAttachment { assetId: string; filename: string; contentType: string; sizeBytes: number }

export type SpaceKind = 'WALL' | 'ACTIVITY' | 'VIDEO';

/** Política de participación de una actividad (spec §6). */
export type SpacePolicyCode = 'OPEN' | 'SINGLE_DEBATE' | 'ONE_PER_STUDENT' | 'RESPOND_FIRST';
/** `UPCOMING`: el ítem aún no es visible para los estudiantes; `CLOSED`: pasó el cierre (solo lectura). */
export type ActivityState = 'UPCOMING' | 'OPEN' | 'OVERDUE' | 'CLOSED';

/** Actividad tal como la ve quien pregunta; `myTopics`/`myReplies` son su participación (temas no semilla y respuestas vivas). */
export interface ActivityDto {
  spaceId: string;
  itemId: string;
  courseId: string;
  title: string;
  prompt: string;
  policy: SpacePolicyCode;
  acceptAnswers: boolean;
  dueAt: string | null;
  closeAt: string | null;
  state: ActivityState;
  myTopics: number;
  myReplies: number;
  space: SpaceInfo;
}

/** Alta de una actividad: las fechas viajan siempre (nulas si no hay). */
export interface CreateActivityInput { sectionId: string; title: string; prompt: string; policy: SpacePolicyCode; acceptAnswers: boolean; dueAt: string | null; closeAt: string | null;
  /** Apartado de la unidad; ausente = el que decide el backend. */
  block?: ItemBlock }

/**
 * Edición. `title`, `prompt`, `acceptAnswers` y `policy` omitidos no cambian, pero `dueAt` y `closeAt` son OBLIGATORIOS: en el backend las
 * fechas se reemplazan siempre y una fecha ausente equivale a «sin fecha» (null). El tipo obliga a decidirlas en cada edición.
 */
export interface UpdateActivityInput { title?: string; prompt?: string; acceptAnswers?: boolean; policy?: SpacePolicyCode; dueAt: string | null; closeAt: string | null }

/** `late` es el NÚMERO de mensajes del estudiante creados después de la fecha límite. */
export interface ParticipationRow { userId: string; name: string; username: string | null; topics: number; replies: number; firstAt: string | null; lastAt: string | null; late: number; acceptedAnswers: number }
export interface ParticipationPage { items: ParticipationRow[]; nextCursor: string | null }
