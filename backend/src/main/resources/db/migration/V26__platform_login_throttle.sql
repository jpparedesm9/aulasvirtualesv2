-- Freno del login de plataforma (tablas globales, sin RLS, como platform_user): compartido entre réplicas y persistente.
-- Sin GRANT explícito: el rol de runtime recibe el DML por las default privileges del init, como el resto de tablas.

-- Direcciones reconocidas por cuenta: solo las crea un login correcto y caducan a los `remember` días sin éxito.
-- failures: intentos seguidos sin éxito desde esa dirección; al llegar al umbral deja de contar como reconocida.
CREATE TABLE platform_login_address (
  platform_user_id uuid NOT NULL REFERENCES platform_user(id) ON DELETE CASCADE,
  client_key       text NOT NULL CHECK (length(client_key) BETWEEN 1 AND 64),   -- IPv4 completa o /64 de IPv6
  last_success_at  timestamptz NOT NULL DEFAULT now(),
  failures         integer NOT NULL DEFAULT 0 CHECK (failures >= 0),
  PRIMARY KEY (platform_user_id, client_key)
);
CREATE INDEX platform_login_address_seen_idx ON platform_login_address(last_success_at);

-- Ventana de intentos desde direcciones no reconocidas, una por sujeto: SHA-256 del login normalizado (exista o no la cuenta).
CREATE TABLE platform_login_attempt (
  subject      text PRIMARY KEY CHECK (length(subject) BETWEEN 1 AND 64),
  window_start timestamptz NOT NULL DEFAULT now(),
  attempts     integer NOT NULL CHECK (attempts >= 1)
);
CREATE INDEX platform_login_attempt_window_idx ON platform_login_attempt(window_start);
