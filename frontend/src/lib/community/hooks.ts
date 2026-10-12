'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type InfiniteData, type QueryClient } from '@tanstack/react-query';
import { forumApi } from './api';
import type { CreateTopicInput, ForumCategory, PostView, ReactionKind, ReplyInput, SpaceInfo, TopicPage, TopicView } from './types';

export const topicsKey = (courseId: string, category: ForumCategory | null) => ['forum', courseId, 'topics', category ?? 'ALL'] as const;
export const topicKey = (courseId: string, topicId: string) => ['forum', courseId, 'topic', topicId] as const;

export const spaceKey = (courseId: string) => ['forum', courseId, 'space'] as const;

/** Estado del espacio (solo lectura) y permisos del llamante. */
export function useSpace(courseId: string, initialData?: SpaceInfo) {
  return useQuery<SpaceInfo>({ queryKey: spaceKey(courseId), queryFn: () => forumApi.space(courseId), initialData });
}

/** Reabrir (`true`) o devolver a solo lectura (`false`) el espacio; refresca el espacio y el muro. */
export function useReopen(courseId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, boolean>({
    mutationFn: (reopened) => forumApi.setReopened(courseId, reopened),
    onSuccess: () => Promise.all([
      qc.invalidateQueries({ queryKey: spaceKey(courseId) }),
      qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
    ]),
  });
}

/** Muro: temas de una categoría (`null` = todas), una página por cursor. */
export function useTopics(courseId: string, category: ForumCategory | null) {
  return useInfiniteQuery<TopicPage, Error, { pages: TopicPage[]; pageParams: (string | null)[] }, ReturnType<typeof topicsKey>, string | null>({
    queryKey: topicsKey(courseId, category),
    queryFn: ({ pageParam }) => forumApi.topics(courseId, category, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

/** Un tema con la primera página de mensajes. */
export function useTopic(courseId: string, topicId: string) {
  return useQuery<TopicView>({ queryKey: topicKey(courseId, topicId), queryFn: () => forumApi.topic(courseId, topicId) });
}

export function useCreateTopic(courseId: string) {
  const qc = useQueryClient();
  return useMutation<TopicView, Error, CreateTopicInput>({
    mutationFn: (input) => forumApi.createTopic(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
  });
}

export function useReply(courseId: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, ReplyInput>({
    mutationFn: (input) => forumApi.reply(courseId, input),
    onSuccess: (_post, { topicId }) => Promise.all([
      qc.invalidateQueries({ queryKey: topicKey(courseId, topicId) }),
      qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
    ]),
  });
}

/** Reacciones tras tocar `kind` sobre un mensaje: misma reacción = quitarla; otra = cambiarla. */
function withReaction(post: PostView, kind: ReactionKind): PostView {
  const { counts, mine } = post.reactions;
  const next = { ...counts };
  if (mine) next[mine] = Math.max(0, (next[mine] ?? 0) - 1);
  if (mine !== kind) next[kind] = (next[kind] ?? 0) + 1;
  return { ...post, reactions: { counts: next, mine: mine === kind ? null : kind } };
}

/** Datos en caché de un tema: la primera página (`useTopic`) o todas (`useTopicThread`). */
type TopicCache = TopicView | InfiniteData<TopicView, string | null>;
const mapPosts = (data: TopicCache, fn: (p: PostView) => PostView): TopicCache =>
  'pages' in data ? { ...data, pages: data.pages.map((pg) => ({ ...pg, posts: pg.posts.map(fn) })) } : { ...data, posts: data.posts.map(fn) };

export const threadKey = (courseId: string, topicId: string) => [...topicKey(courseId, topicId), 'thread'] as const;

/** El tema con TODAS las páginas de mensajes cargadas (cursor); abrirlo lo marca leído, así que el muro se refresca al llegar la primera página. */
export function useTopicThread(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useInfiniteQuery<TopicView, Error, InfiniteData<TopicView, string | null>, ReturnType<typeof threadKey>, string | null>({
    queryKey: threadKey(courseId, topicId),
    queryFn: async ({ pageParam }) => {
      const page = await forumApi.topic(courseId, topicId, pageParam);
      // El servidor ya marcó el tema como leído: el muro (negrita de «sin leer») no espera a su staleTime.
      if (pageParam === null) void qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] });
      return page;
    },
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

export interface ReactVars { postId: string; kind: ReactionKind; /** La reacción propia vigente al tocar: decide PUT (poner/cambiar) o DELETE (quitar). */ mine: ReactionKind | null }

/**
 * Reaccionar es optimista sobre el tema abierto y se revierte si el servidor falla. `mine` viaja en las variables (no en estado
 * compartido). Con `postId`, las mutaciones del mismo mensaje se serializan (scope) para que lleguen en el orden de los toques.
 */
export function useReact(courseId: string, topicId: string, postId?: string) {
  const qc = useQueryClient();
  const key = topicKey(courseId, topicId);
  const mutationKey = ['forum', courseId, 'react', topicId] as const;
  return useMutation<unknown, Error, ReactVars, { previous: Array<[readonly unknown[], TopicCache | undefined]> }>({
    mutationKey,
    scope: postId ? { id: `forum-react:${postId}` } : undefined,
    mutationFn: ({ postId: id, kind, mine }) => (mine === kind ? forumApi.unreact(courseId, id) : forumApi.react(courseId, id, kind)),
    onMutate: async ({ postId: id, kind }) => {
      await qc.cancelQueries({ queryKey: key });
      const previous = qc.getQueriesData<TopicCache>({ queryKey: key });
      qc.setQueriesData<TopicCache>({ queryKey: key }, (data) => (data ? mapPosts(data, (p) => (p.id === id ? withReaction(p, kind) : p)) : data));
      return { previous };
    },
    onError: (_e, _v, ctx) => { for (const [k, data] of ctx?.previous ?? []) qc.setQueryData(k, data); },
    // Con otro toque en vuelo no se refresca todavía: la respuesta pisaría su vista optimista; refresca el último en terminar.
    onSettled: () => {
      if (qc.isMutating({ mutationKey }) > 1) return;
      return Promise.all([qc.invalidateQueries({ queryKey: key }), qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] })]);
    },
  });
}

const refreshTopic = (qc: QueryClient, courseId: string, topicId: string) =>
  Promise.all([qc.invalidateQueries({ queryKey: topicKey(courseId, topicId) }), qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] })]);

export function useEditPost(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, { postId: string; body: string }>({
    mutationFn: ({ postId, body }) => forumApi.editPost(courseId, postId, body),
    onSuccess: () => refreshTopic(qc, courseId, topicId),
  });
}

/** Eliminar un mensaje; si es la raíz el tema deja de existir y no se vuelve a pedir. */
export function useDeletePost(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, { postId: string; root?: boolean }>({
    mutationFn: ({ postId }) => forumApi.deletePost(courseId, postId),
    onSuccess: (_v, { root }) => {
      if (root) {
        qc.removeQueries({ queryKey: topicKey(courseId, topicId) });
        return qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] });
      }
      return refreshTopic(qc, courseId, topicId);
    },
  });
}

/** Moderación: ocultar (`hidden: true`) o mostrar de nuevo un mensaje. */
export function useHidePost(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, { postId: string; hidden: boolean }>({
    mutationFn: ({ postId, hidden }) => (hidden ? forumApi.hide(courseId, postId) : forumApi.unhide(courseId, postId)),
    onSuccess: () => refreshTopic(qc, courseId, topicId),
  });
}

export function useSetPinned(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useMutation<unknown, Error, boolean>({ mutationFn: (pinned) => forumApi.setPinned(courseId, topicId, pinned), onSuccess: () => refreshTopic(qc, courseId, topicId) });
}

export function useSetClosed(courseId: string, topicId: string) {
  const qc = useQueryClient();
  return useMutation<unknown, Error, boolean>({ mutationFn: (closed) => forumApi.setClosed(courseId, topicId, closed), onSuccess: () => refreshTopic(qc, courseId, topicId) });
}

export function useReport(courseId: string) {
  return useMutation<void, Error, { postId: string; reason: string }>({
    mutationFn: ({ postId, reason }) => forumApi.report(courseId, postId, reason.trim()),
  });
}
