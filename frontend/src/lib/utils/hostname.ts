/**
 * Constant: HOSTNAME_RE
 *
 * Lowercase RFC 1123 host name: 2+ labels of 1–63 characters (a-z, 0-9, `-` not at the ends), 253 in total.
 */
export const HOSTNAME_RE = /^(?=.{1,253}$)(?!-)[a-z0-9-]{1,63}(?<!-)(\.(?!-)[a-z0-9-]{1,63}(?<!-))+$/;
