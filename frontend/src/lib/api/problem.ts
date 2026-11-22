import type { Problem } from '@/lib/tenant/types';

/**
 * Class: ApiError
 *
 * Error from a non-successful backend or BFF response. `code` is the domain code (`HTTP_<status>` if there is no problem+json body),
 * `fieldErrors` maps field → message and `problem` keeps the original body (<Problem>) with code-specific data.
 */
export class ApiError extends Error {
  constructor(public readonly status: number, public readonly code: string, detail: string, public readonly fieldErrors: Record<string, string> = {}, public readonly problem?: Problem) {
    super(detail);
    this.name = 'ApiError';
  }
}

/**
 * Function: isApiError
 *
 * Type guard for <ApiError>.
 */
export function isApiError(e: unknown): e is ApiError { return e instanceof ApiError; }

/**
 * Constant: TOKEN_PATH
 *
 * Extracts the token path and the reason from the detail of a `THEME_INVALID`: "…: color.accent.default: color hex #RRGGBB" → ["color.accent.default", "color hex #RRGGBB"]
 */
const TOKEN_PATH = /([a-z]+(?:\.[A-Za-z0-9]+)+): ([^:]+)$/;

/**
 * Function: parseProblem
 *
 * Converts a non-successful response into an <ApiError>. Without a JSON `content-type`, `code` is `HTTP_<status>` and the detail is the text.
 * With JSON: `errors[]` → `fieldErrors`; for a `THEME_INVALID` a `fieldErrors[path]` is also derived from the detail; a 429 without
 * `retryAfterSeconds` in the body takes it from the `Retry-After` header.
 *
 * Parameters:
 *
 *    res - BFF response.
 *
 * Returns:
 *
 *    The error ready to throw.
 */
export async function parseProblem(res: Response): Promise<ApiError> {
  const type = res.headers.get('content-type') ?? '';
  if (!type.includes('json')) return new ApiError(res.status, `HTTP_${res.status}`, await res.text().catch(() => ''));
  const p = (await res.json().catch(() => ({}))) as Problem;
  // The wait of a 429: the per-IP filter only sends it in the header (the domain throttles also send it in the body).
  const retryAfter = Number(res.headers.get('retry-after'));
  if (typeof p.retryAfterSeconds !== 'number' && Number.isInteger(retryAfter) && retryAfter > 0) p.retryAfterSeconds = retryAfter;
  const fieldErrors: Record<string, string> = {};
  for (const e of p.errors ?? []) fieldErrors[e.field] = e.message;
  if (p.code === 'THEME_INVALID' && p.detail) {
    const m = TOKEN_PATH.exec(p.detail);
    if (m) fieldErrors[m[1]!] = m[2]!.trim();
  }
  return new ApiError(p.status ?? res.status, p.code ?? `HTTP_${res.status}`, p.detail ?? p.title ?? '', fieldErrors, p);
}
