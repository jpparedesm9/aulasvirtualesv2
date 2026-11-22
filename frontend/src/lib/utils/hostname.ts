/**
 * Constant: HOSTNAME_RE
 *
 * Nombre de host RFC 1123 en minúsculas: 2+ etiquetas de 1–63 caracteres (a-z, 0-9, `-` sin extremos), 253 en total.
 */
export const HOSTNAME_RE = /^(?=.{1,253}$)(?!-)[a-z0-9-]{1,63}(?<!-)(\.(?!-)[a-z0-9-]{1,63}(?<!-))+$/;
