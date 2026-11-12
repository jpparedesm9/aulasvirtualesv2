import { createHash, createPrivateKey, createPublicKey, createSign, randomBytes, randomUUID } from 'node:crypto';
import { createServer, type IncomingMessage, type Server } from 'node:http';

/**
 * Proveedor OIDC simulado (Google y Microsoft) para sso.spec.ts: el backend de e2e apunta aquí con SSO_GOOGLE_ISSUER=http://127.0.0.1:18092/google
 * y SSO_MICROSOFT_AUTHORITY=http://127.0.0.1:18092/microsoft. La autorización redirige al instante al `redirect_uri` con la persona que la
 * prueba eligió; el token firma un ID token RS256 como lo haría el proveedor (`aud`, `nonce`, `iss` por proveedor).
 */
export const FAKE_OIDC_PORT = Number(process.env.E2E_OIDC_PORT ?? 18092);

/** Credenciales de prueba que la prueba guarda en los ajustes de la plataforma; el token exige el secreto. */
export const OIDC_APPS = {
  google: { clientId: 'e2e-google-client.apps.test', clientSecret: 'e2e-google-secret-0000' },
  microsoft: { clientId: '0e2e0000-1111-4222-8333-444455556666', clientSecret: 'e2e-microsoft-secret-0000' },
} as const;

export type Provider = keyof typeof OIDC_APPS;

/** Cuenta de personal de Microsoft (`tid` de las cuentas personales). */
export const MICROSOFT_PERSONAL_TID = '9188040d-6c67-4c5b-b112-36a304b66dad';

/** Lo que el proveedor «dice» de la persona que entra: los claims del ID token (sin `iss`, `aud`, `nonce`, `iat`, `exp`, que pone el servidor). */
export interface Person { sub?: string; email?: string; email_verified?: boolean; hd?: string; name?: string; tid?: string; oid?: string; preferred_username?: string; xms_edov?: boolean }

export interface FakeOidc {
  url: string;
  /** La persona que elegirá quien pulse el botón (hasta el siguiente `choose`). */
  choose(person: Person): void;
  /** El proveedor devuelve `error=…` al redirect_uri en lugar de un código (p. ej. `access_denied`). */
  failNext(error: string): void;
  close(): Promise<void>;
}

// Clave de PRUEBA, solo de este simulador (no protege nada): fija para que el JWKS que el backend guarda una hora siga valiendo entre ejecuciones.
const TEST_KEY = createPrivateKey(`-----BEGIN PRIVATE KEY-----
MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQDVnggcV8DOKIxm
ZLKVcTfpyvhdaJTNyU5lIb6nIR063TxkpUETFp0ngcgU+z94EnNS72qDxqLByg2q
qPRToZqutobFk5tT2WqqDYuA6ae4OAscV6Ig8hQzrmpibkOhXm6TKZJSP/N8r4bB
Ng6Ku9l9bvYbPespRaQwVwwKszeDLwysDFUZXTUfAkSq7l4fsnobFhw2yeXbfTp4
ofwLKT5ZikRFFwkF8bsU3zqQhIJvVnxKtAh/udQXjLDftOuTVeAx67++nXgyestQ
Wz2rccjrKUU6V85B1sS7VQ6EIZMP/0kuUn48xqvAMwg11wgWdYJAHuRe77ARHF6M
m4Vkw3OjAgMBAAECggEAKbn0SKEFit+VyTx7O8DBVLwudoSCqI3db9i/FoNb488q
SFiVVQayTPDHZf3L4IbuGvGkQzhOO39d2wukqh9jiSQjQD28dgz+jlgV+2jot43O
8crWYwwWUSANLMvwDvnUrI9Owx010RGyR1RpU8UszxkZHqoiIM43K7AdLIvkWI3B
E7J80xbGhPVhGZOzYz6jmdQ5ugjSl8XKUGsst0fKpKqKjduGbV9XE9NrrpmiPCuT
ajiCuAJTCn1R0fk6FI7yF43PPJTNTA4/tovV1xur4cnVGSkMuAjgjM4bS6juqEUX
+39ySCyjbt/nacDeaKYNoWpIe2MPlaAjDSmuW9CHEQKBgQD8Ob0yPnBxTRzK/TzX
Tm4TrP+nl1YqeSTq2CXKnjslVYnm9XsP/dpbqeCD7DGKmw14LL+N1L6WyqpKYad8
W5EjL+jCUyyOESceJijekLCsm+1IjET7zdwah+Tws3+Q5mihUPJCjTQbSvQfA8f6
EfaixlI+a1cTb09SsF/L03muEwKBgQDY0GMF/K3M1YxI2ubzec6RJ9lzm5dva9Dx
9rSLNLTdrvUr4Ph8em67xhgmenZyfSEUPTuaH7JloRt3rK0THOlAQzItt1n1roJn
07nWgGwUq9RFfdihnfjp0eBSQOUne+nw39ZIocQGvm4wi0XQqhZCdv3Qhe2aOoTF
cUqK7t6WMQKBgBq6f6swZLgNBO0Z8vWaER4yqhD3f6EWn2vnpfGX3Qqyyt9XykfC
jf5CvVEdmY5nqgC/NTlxfxT5uxwQxy/tgC7rZ84YBFO1y6BtSM11JdPU3kte2fyZ
Lyb8ma1MSEtxr0rRCis1TX1K7x3OR8XfW3SacaK9u0eK9yv7FtvBuFZTAoGAHXrg
K/06aIKUy4cwJeTnCGehso1yXs0LIQtJazAkc4wJfAjf4JUJH3EE8Z5vIowPBmB5
DTDIIfdw86m/8rxYnstENGEc00ICKznnp9nYWEsw1q4Q2ZDQOoK1/JkkT2US3xSg
X0nXjI8yDlmxiXjHBAyH4GWFdBYG3Y3U8+Uc0NECgYEAjpcMpx86vyBUs5B7qmhJ
TB+v0EYFHuvojNogzXAyfSYq9Dto5Q3KNCIjw2gfhrk2iJZ9OPzvrbBsLa110ejc
w5n3Scrvxyl8JshcGstpaK3vjAqVEHcDcjl+ZiVAYxYhZT2GA+y67fnjEOMHw8jc
KKgYIP3tLG8XLW/9V370qvc=
-----END PRIVATE KEY-----`);
const JWK = { ...createPublicKey(TEST_KEY).export({ format: 'jwk' }), kid: 'e2e-oidc-key', use: 'sig', alg: 'RS256' };

const b64 = (data: Buffer | string) => Buffer.from(data).toString('base64url');

function sign(claims: Record<string, unknown>): string {
  const head = b64(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid: JWK.kid }));
  const body = b64(JSON.stringify(claims));
  const signature = createSign('RSA-SHA256').update(`${head}.${body}`).sign(TEST_KEY);
  return `${head}.${body}.${b64(signature)}`;
}

const readBody = (req: IncomingMessage) => new Promise<string>((resolve) => { let b = ''; req.on('data', (c: Buffer) => { b += c.toString('utf8'); }); req.on('end', () => resolve(b)); });

interface Grant { person: Person; nonce: string; challenge: string; clientId: string; redirectUri: string }

/**
 * Arranca el simulador. El puerto es único y lo exige el backend de e2e, y los ajustes de plataforma son globales: dos specs (sso y
 * mobile-reflow, en proyectos que corren a la vez) no pueden usarlo juntos. Con `waitMs` espera a que el otro lo suelte, así el puerto es el cerrojo.
 */
export async function startFakeOidc(port = FAKE_OIDC_PORT, waitMs = 0): Promise<FakeOidc> {
  const origin = `http://127.0.0.1:${port}`;
  let person: Person = {};
  let failure: string | null = null;
  const grants = new Map<string, Grant>();

  const issuer = (provider: Provider, tid?: string) => provider === 'google' ? `${origin}/google` : `${origin}/microsoft/${tid}/v2.0`;

  const server: Server = createServer((req, res) => {
    void (async () => {
      const url = new URL(req.url ?? '/', origin);
      const json = (status: number, body: unknown) => { res.writeHead(status, { 'content-type': 'application/json' }); res.end(JSON.stringify(body)); };
      const path = url.pathname;
      // Descubrimiento: Google bajo su emisor; Microsoft «common» con el emisor genérico `{tenantid}` (cada token lleva el suyo).
      const discovery = /^\/(google|microsoft)\/(?:common\/v2\.0\/)?\.well-known\/openid-configuration$/.exec(path);
      if (discovery) {
        const provider = discovery[1] as Provider;
        const base = provider === 'google' ? `${origin}/google` : `${origin}/microsoft/common/v2.0`;
        return json(200, {
          issuer: provider === 'google' ? base : `${origin}/microsoft/{tenantid}/v2.0`,
          authorization_endpoint: `${origin}/${provider}/authorize`, token_endpoint: `${origin}/${provider}/token`, jwks_uri: `${origin}/${provider}/jwks`,
          response_types_supported: ['code'], id_token_signing_alg_values_supported: ['RS256'], subject_types_supported: ['public'],
        });
      }
      if (/^\/(google|microsoft)\/jwks$/.test(path)) return json(200, { keys: [JWK] });
      const m = /^\/(google|microsoft)\/(authorize|token)$/.exec(path);
      if (!m) return json(404, { error: 'not_found' });
      const provider = m[1] as Provider;
      if (m[2] === 'authorize') {
        const q = url.searchParams;
        const redirect = new URL(q.get('redirect_uri') ?? '');
        if (q.get('client_id') !== OIDC_APPS[provider].clientId || q.get('code_challenge_method') !== 'S256' || !q.get('state') || !q.get('nonce')) return json(400, { error: 'invalid_request' });
        redirect.searchParams.set('state', q.get('state')!);
        if (failure) { redirect.searchParams.set('error', failure); failure = null; } else {
          const code = randomBytes(16).toString('hex');
          grants.set(code, { person, nonce: q.get('nonce')!, challenge: q.get('code_challenge')!, clientId: q.get('client_id')!, redirectUri: redirect.origin + redirect.pathname });
          redirect.searchParams.set('code', code);
        }
        res.writeHead(302, { location: redirect.toString(), 'cache-control': 'no-store' });
        return res.end();
      }
      const form = new URLSearchParams(await readBody(req));
      const grant = grants.get(form.get('code') ?? '');
      grants.delete(form.get('code') ?? '');   // un solo uso, como el proveedor real
      const verifier = form.get('code_verifier') ?? '';
      if (!grant || form.get('client_secret') !== OIDC_APPS[provider].clientSecret || form.get('client_id') !== grant.clientId
        || form.get('redirect_uri') !== grant.redirectUri || createHash('sha256').update(verifier).digest('base64url') !== grant.challenge) {
        return json(400, { error: 'invalid_grant' });
      }
      const now = Math.floor(Date.now() / 1000);
      const p = grant.person;
      const claims: Record<string, unknown> = { ...p, iss: issuer(provider, p.tid), aud: grant.clientId, nonce: grant.nonce, iat: now, exp: now + 300, sub: p.sub ?? randomUUID() };
      return json(200, { token_type: 'Bearer', access_token: randomUUID(), expires_in: 300, id_token: sign(claims) });
    })();
  });
  const deadline = Date.now() + waitMs;
  for (;;) {
    try {
      await new Promise<void>((resolve, reject) => { server.once('error', reject); server.listen(port, '127.0.0.1', () => { server.off('error', reject); resolve(); }); });
      break;
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code !== 'EADDRINUSE' || Date.now() >= deadline) throw e;
      await new Promise((resolve) => setTimeout(resolve, 1_000));
    }
  }
  return {
    url: origin,
    choose: (p) => { person = p; },
    failNext: (error) => { failure = error; },
    close: () => new Promise<void>((resolve) => server.close(() => resolve())),
  };
}

