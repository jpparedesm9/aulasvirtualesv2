'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type InfiniteData, type QueryClient } from '@tanstack/react-query';
import { isApiError } from '@/lib/api/problem';
import { forumApi } from './api';
import { activityRootKey, scopeKey, spaceKey } from './keys';
import type { CreateTopicInput, ForumCategory, PostView, ReactionKind, ReplyInput, ReportPage, ReportResolution, SearchPage, SpaceInfo, TopicPage, TopicView } from './types';

export { activityRootKey, scopeKey, spaceKey };

export const topicsKey = (courseId: string, category: ForumCategory | null, spaceId?: string) => [...scopeKey(courseId, spaceId), 'topics', category ?? 'ALL'] as const;
export const topicKey = (courseId: string, topicId: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'topic', topicId] as const;
const allTopicsKey = (courseId: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'topics'] as const;

/** Estado del espacio (solo lectura) y permisos del llamante; sin `spaceId`, el del muro. `initialData` es lo que el servidor ya resolvió. */
export function useSpace(courseId: string, { spaceId, initialData }: { spaceId?: string; initialData?: SpaceInfo } = {}) {
  return useQuery<SpaceInfo>({ queryKey: spaceKey(courseId, spaceId), queryFn: () => forumApi.space(courseId, spaceId), initialData });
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
export function useTopics(courseId: string, category: ForumCategory | null, spaceId?: string) {
  return useInfiniteQuery<TopicPage, Error, { pages: TopicPage[]; pageParams: (string | null)[] }, ReturnType<typeof topicsKey>, string | null>({
    queryKey: topicsKey(courseId, category, spaceId),
    queryFn: ({ pageParam }) => forumApi.topics(courseId, category, pageParam, spaceId),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

/** En una actividad, publicar o borrar cambia `myTopics`/`myReplies` (y con ellos qué ve el estudiante y qué le falta). El muro no tiene participación. */
const refreshParticipation = (qc: QueryClient, courseId: string, spaceId?: string) => (spaceId ? qc.invalidateQueries({ queryKey: activityRootKey(courseId) }) : Promise.resolve());

export function useCreateTopic(courseId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<TopicView, Error, CreateTopicInput>({
    mutationFn: (input) => forumApi.createTopic(courseId, input, spaceId),
    onSuccess: () => Promise.all([qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) }), refreshParticipation(qc, courseId, spaceId)]),
  });
}

export function useReply(courseId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, ReplyInput>({
    mutationFn: (input) => forumApi.reply(courseId, input, spaceId),
    onSuccess: (_post, { topicId }) => Promise.all([
      qc.invalidateQueries({ queryKey: topicKey(courseId, topicId, spaceId) }),
      qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) }),
      refreshParticipation(qc, courseId, spaceId),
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

/** Datos en caché de un tema: una sola página o todas (`useTopicThread`). */
type TopicCache = TopicView | InfiniteData<TopicView, string | null>;
const mapPosts = (data: TopicCache, fn: (p: PostView) => PostView): TopicCache =>
  'pages' in data ? { ...data, pages: data.pages.map((pg) => ({ ...pg, posts: pg.posts.map(fn) })) } : { ...data, posts: data.posts.map(fn) };

export const threadKey = (courseId: string, topicId: string, spaceId?: string) => [...topicKey(courseId, topicId, spaceId), 'thread'] as const;

/** El tema con TODAS las páginas de mensajes cargadas (cursor); abrirlo lo marca leído, así que el muro se refresca al llegar la primera página. */
export function useTopicThread(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useInfiniteQuery<TopicView, Error, InfiniteData<TopicView, string | null>, ReturnType<typeof threadKey>, string | null>({
    queryKey: threadKey(courseId, topicId, spaceId),
    queryFn: async ({ pageParam }) => {
      const page = await forumApi.topic(courseId, topicId, pageParam, spaceId);
      // El servidor ya marcó el tema como leído: el muro (negrita de «sin leer») no espera a su staleTime.
      if (pageParam === null) void qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) });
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
export function useReact(courseId: string, topicId: string, postId?: string, spaceId?: string) {
  const qc = useQueryClient();
  const key = topicKey(courseId, topicId, spaceId);
  const mutationKey = [...scopeKey(courseId, spaceId), 'react', topicId] as const;
  return useMutation<unknown, Error, ReactVars, { previous: Array<[readonly unknown[], TopicCache | undefined]> }>({
    mutationKey,
    scope: postId ? { id: `forum-react:${postId}` } : undefined,
    mutationFn: ({ postId: id, kind, mine }) => (mine === kind ? forumApi.unreact(courseId, id, spaceId) : forumApi.react(courseId, id, kind, spaceId)),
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
      return Promise.all([qc.invalidateQueries({ queryKey: key }), qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) })]);
    },
  });
}

const refreshTopic = (qc: QueryClient, courseId: string, topicId: string, spaceId?: string) =>
  Promise.all([qc.invalidateQueries({ queryKey: topicKey(courseId, topicId, spaceId) }), qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) })]);

export function useEditPost(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, { postId: string; body: string }>({
    mutationFn: ({ postId, body }) => forumApi.editPost(courseId, postId, body, spaceId),
    onSuccess: () => refreshTopic(qc, courseId, topicId, spaceId),
  });
}

/** Eliminar un mensaje; si es la raíz el tema deja de existir y no se vuelve a pedir. */
export function useDeletePost(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, { postId: string; root?: boolean }>({
    mutationFn: ({ postId }) => forumApi.deletePost(courseId, postId, spaceId),
    onSuccess: (_v, { root }) => {
      if (root) {
        qc.removeQueries({ queryKey: topicKey(courseId, topicId, spaceId) });
        return Promise.all([qc.invalidateQueries({ queryKey: allTopicsKey(courseId, spaceId) }), refreshParticipation(qc, courseId, spaceId)]);
      }
      return Promise.all([refreshTopic(qc, courseId, topicId, spaceId), refreshParticipation(qc, courseId, spaceId)]);
    },
  });
}

/** Moderación: ocultar (`hidden: true`) o mostrar de nuevo un mensaje. */
export function useHidePost(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, { postId: string; hidden: boolean }>({
    mutationFn: ({ postId, hidden }) => (hidden ? forumApi.hide(courseId, postId, spaceId) : forumApi.unhide(courseId, postId, spaceId)),
    onSuccess: () => refreshTopic(qc, courseId, topicId, spaceId),
  });
}

export function useSetPinned(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<unknown, Error, boolean>({ mutationFn: (pinned) => forumApi.setPinned(courseId, topicId, pinned, spaceId), onSuccess: () => refreshTopic(qc, courseId, topicId, spaceId) });
}

export function useSetClosed(courseId: string, topicId: string, spaceId?: string) {
  const qc = useQueryClient();
  return useMutation<unknown, Error, boolean>({ mutationFn: (closed) => forumApi.setClosed(courseId, topicId, closed, spaceId), onSuccess: () => refreshTopic(qc, courseId, topicId, spaceId) });
}

export function useReport(courseId: string, spaceId?: string) {
  return useMutation<void, Error, { postId: string; reason: string }>({
    mutationFn: ({ postId, reason }) => forumApi.report(courseId, postId, reason.trim(), spaceId),
  });
}

export const searchKey = (courseId: string, q: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'search', q] as const;

/** Búsqueda en la comunidad (`q` ya recortado; solo consulta con 2 o más caracteres), una página por cursor. */
export function useSearch(courseId: string, q: string, spaceId?: string) {
  return useInfiniteQuery<SearchPage, Error, InfiniteData<SearchPage, string | null>, ReturnType<typeof searchKey>, string | null>({
    queryKey: searchKey(courseId, q, spaceId),
    queryFn: ({ pageParam }) => forumApi.search(courseId, q, pageParam, spaceId),
    enabled: q.length >= 2,
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

export const reportsKey = (courseId: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'reports'] as const;

/** Cola de reportes pendientes (solo moderadores), una página por cursor. */
export function useReports(courseId: string, spaceId?: string) {
  return useInfiniteQuery<ReportPage, Error, InfiniteData<ReportPage, string | null>, ReturnType<typeof reportsKey>, string | null>({
    queryKey: reportsKey(courseId, spaceId),
    queryFn: ({ pageParam }) => forumApi.reports(courseId, pageParam, spaceId),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

/**
 * Resolver un reporte: el reporte sale de la cola al instante y vuelve si el servidor falla. Un CONFLICT (409: ya resuelto por otra persona)
 * no es un fallo: el reporte ya no está pendiente, así que se queda fuera y la cola se refresca. Ocultar (HIDDEN) cambia el mensaje: el tema
 * reportado (y su hilo, bajo la misma clave) y el muro se refrescan también.
 */
export function useResolveReport(courseId: string, spaceId?: string) {
  const qc = useQueryClient();
  const key = reportsKey(courseId, spaceId);
  const mutationKey = [...scopeKey(courseId, spaceId), 'resolve-report'] as const;
  return useMutation<unknown, Error, { reportId: string; resolution: ReportResolution }, { previous: InfiniteData<ReportPage, string | null> | undefined; topicId?: string }>({
    mutationKey,
    mutationFn: ({ reportId, resolution }) => forumApi.resolveReport(courseId, reportId, resolution, spaceId),
    onMutate: async ({ reportId }) => {
      await qc.cancelQueries({ queryKey: key });
      const previous = qc.getQueryData<InfiniteData<ReportPage, string | null>>(key);
      const topicId = previous?.pages.flatMap((pg) => pg.items).find((r) => r.id === reportId)?.topic.id;
      qc.setQueryData<InfiniteData<ReportPage, string | null>>(key, (data) => data && { ...data, pages: data.pages.map((pg) => ({ ...pg, items: pg.items.filter((r) => r.id !== reportId) })) });
      return { previous, topicId };
    },
    onSuccess: (_v, { resolution }, ctx) => {
      if (resolution !== 'HIDDEN' || !ctx?.topicId) return;
      // topicKey es prefijo de threadKey: refresca la primera página y el hilo completo.
      return refreshTopic(qc, courseId, ctx.topicId, spaceId);
    },
    onError: (e, { reportId }, ctx) => {
      if (isApiError(e) && e.code === 'CONFLICT') return;
      // Se devuelve solo ese reporte (no toda la caché previa) para no pisar la salida optimista de otro en vuelo.
      const original = ctx?.previous?.pages.flatMap((pg) => pg.items).find((r) => r.id === reportId);
      if (!original) return;
      qc.setQueryData<InfiniteData<ReportPage, string | null>>(key, (data) => data && (data.pages.some((pg) => pg.items.some((r) => r.id === reportId))
        ? data : { ...data, pages: data.pages.map((pg, i) => (i === 0 ? { ...pg, items: [original, ...pg.items] } : pg)) }));
    },
    onSettled: () => (qc.isMutating({ mutationKey }) > 1 ? undefined : qc.invalidateQueries({ queryKey: key })),
  });
}

type Snapshot = Array<[readonly unknown[], unknown]>;
const flagResolved = <T extends { resolved: boolean }>(t: T, resolved: boolean): T => (t.resolved === resolved ? t : { ...t, resolved });

/**
 * Aceptar (`postId`) o quitar (`null`) la respuesta aceptada de un tema, solo en actividades. Es optimista y se revierte si el servidor
 * falla: aceptar REEMPLAZA a la anterior (una por tema), así que se apaga la marca de las demás y el tema pasa a «resuelto» (o deja de serlo)
 * tanto en el hilo abierto como en las listas de temas. Las mutaciones del mismo tema se serializan para que lleguen en orden.
 */
export function useAcceptAnswer(courseId: string, topicId: string, spaceId: string) {
  const qc = useQueryClient();
  const threadKeys = topicKey(courseId, topicId, spaceId);
  const listKeys = allTopicsKey(courseId, spaceId);
  const mutationKey = [...scopeKey(courseId, spaceId), 'accept', topicId] as const;
  return useMutation<unknown, Error, string | null, { previous: Snapshot }>({
    mutationKey,
    scope: { id: `forum-accept:${topicId}` },
    mutationFn: (postId) => (postId === null ? forumApi.removeAcceptedAnswer(courseId, spaceId, topicId) : forumApi.acceptAnswer(courseId, spaceId, topicId, postId)),
    onMutate: async (postId) => {
      await Promise.all([qc.cancelQueries({ queryKey: threadKeys }), qc.cancelQueries({ queryKey: listKeys })]);
      const previous: Snapshot = [...qc.getQueriesData({ queryKey: threadKeys }), ...qc.getQueriesData({ queryKey: listKeys })];
      const resolved = postId !== null;
      const flag = (p: PostView): PostView => (p.accepted === (p.id === postId) ? p : { ...p, accepted: p.id === postId });
      const mapView = (v: TopicView): TopicView => ({ ...v, topic: flagResolved(v.topic, resolved), posts: v.posts.map(flag) });
      qc.setQueriesData<TopicCache>({ queryKey: threadKeys }, (data) => (data ? ('pages' in data ? { ...data, pages: data.pages.map(mapView) } : mapView(data)) : data));
      qc.setQueriesData<InfiniteData<TopicPage, string | null>>({ queryKey: listKeys }, (data) => data && 'pages' in data
        ? { ...data, pages: data.pages.map((pg) => ({ ...pg, items: pg.items.map((t) => (t.id === topicId ? flagResolved(t, resolved) : t)) })) } : data);
      return { previous };
    },
    onError: (_e, _v, ctx) => { for (const [k, data] of ctx?.previous ?? []) qc.setQueryData(k, data); },
    // Con otra aceptación en vuelo no se refresca todavía (pisaría su vista optimista); refresca la última en terminar.
    onSettled: () => {
      if (qc.isMutating({ mutationKey }) > 1) return;
      return Promise.all([qc.invalidateQueries({ queryKey: threadKeys }), qc.invalidateQueries({ queryKey: listKeys }), qc.invalidateQueries({ queryKey: activityRootKey(courseId) })]);
    },
  });
}
