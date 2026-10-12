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

export interface ReportedPost { id: string; author: AuthorView | null; body: string | null; hidden: boolean; deleted: boolean; createdAt: string }
export interface ReportedTopic { id: string; title: string | null }
export interface ReportView { id: string; reason: string; createdAt: string; reporter: AuthorView | null; post: ReportedPost; topic: ReportedTopic }
export interface ReportPage { items: ReportView[]; nextCursor: string | null }

export type ReportResolution = 'DISMISSED' | 'HIDDEN';

export interface CreateTopicInput { category: ForumCategory; title: string; body: string; attachmentIds?: string[] }
export interface ReplyInput { topicId: string; parentId: string; body: string; attachmentIds?: string[] }

/** Estado del espacio y permisos del llamante. `canPost` es solo la capability: se compone con `writable`. */
export interface SpaceInfo { courseId: string; writable: boolean; reopened: boolean; canPost: boolean; canAnnounce: boolean; canModerate: boolean; canReopen: boolean }

export interface AttachmentTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface CompletedAttachment { assetId: string; filename: string; contentType: string; sizeBytes: number }
