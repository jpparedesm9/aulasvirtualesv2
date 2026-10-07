CREATE TABLE theme (
  code        text PRIMARY KEY,
  name        text NOT NULL,
  description text NOT NULL DEFAULT '',
  tokens      jsonb NOT NULL,
  version     int NOT NULL DEFAULT 1,
  enabled     boolean NOT NULL DEFAULT true,
  sort_order  int NOT NULL DEFAULT 0
);

INSERT INTO theme(code, name, description, tokens, sort_order) VALUES
('aurora', 'Aurora', 'Azul institucional, limpio y luminoso.', '{
  "colors": {"primary":"#2563eb","onPrimary":"#ffffff","background":"#ffffff","surface":"#f8fafc","text":"#0f172a","muted":"#64748b","accent":"#f59e0b","danger":"#dc2626","success":"#16a34a"},
  "typography": {"fontFamily":"Inter, system-ui, sans-serif","headingFontFamily":"Inter, system-ui, sans-serif","baseSizePx":16},
  "shape": {"radiusPx":8},
  "layout": {"navStyle":"sidebar","density":"comfortable"},
  "darkMode": "auto"}'::jsonb, 10),
('campus', 'Campus', 'Verde académico con acentos cálidos.', '{
  "colors": {"primary":"#15803d","onPrimary":"#ffffff","background":"#ffffff","surface":"#f0fdf4","text":"#052e16","muted":"#4b5563","accent":"#ea580c","danger":"#b91c1c","success":"#15803d"},
  "typography": {"fontFamily":"Source Sans 3, system-ui, sans-serif","headingFontFamily":"Merriweather, Georgia, serif","baseSizePx":16},
  "shape": {"radiusPx":6},
  "layout": {"navStyle":"topbar","density":"comfortable"},
  "darkMode": "light"}'::jsonb, 20),
('slate', 'Slate', 'Neutro oscuro, alto contraste, pensado para pantallas largas.', '{
  "colors": {"primary":"#38bdf8","onPrimary":"#0b1220","background":"#0f172a","surface":"#1e293b","text":"#e2e8f0","muted":"#94a3b8","accent":"#a78bfa","danger":"#f87171","success":"#4ade80"},
  "typography": {"fontFamily":"IBM Plex Sans, system-ui, sans-serif","headingFontFamily":"IBM Plex Sans, system-ui, sans-serif","baseSizePx":16},
  "shape": {"radiusPx":10},
  "layout": {"navStyle":"sidebar","density":"compact"},
  "darkMode": "dark"}'::jsonb, 30),
('sunset', 'Sunset', 'Cálido y cercano, para educación básica.', '{
  "colors": {"primary":"#db2777","onPrimary":"#ffffff","background":"#fffbf5","surface":"#fff1e6","text":"#3b0a2a","muted":"#7c5b6a","accent":"#f59e0b","danger":"#b91c1c","success":"#059669"},
  "typography": {"fontFamily":"Nunito, system-ui, sans-serif","headingFontFamily":"Nunito, system-ui, sans-serif","baseSizePx":17},
  "shape": {"radiusPx":14},
  "layout": {"navStyle":"topbar","density":"comfortable"},
  "darkMode": "light"}'::jsonb, 40);

CREATE TABLE tenant_theme (
  id               uuid PRIMARY KEY,
  tenant_id        uuid NOT NULL UNIQUE REFERENCES tenant(id) ON DELETE CASCADE,
  theme_code       text NOT NULL REFERENCES theme(code),
  overrides        jsonb NOT NULL DEFAULT '{}'::jsonb,
  logo_asset_id    uuid REFERENCES asset(id) ON DELETE SET NULL,
  favicon_asset_id uuid REFERENCES asset(id) ON DELETE SET NULL,
  custom_css       text NOT NULL DEFAULT '' CHECK (length(custom_css) <= 20000),
  version          bigint NOT NULL DEFAULT 1,
  updated_at       timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE tenant_theme ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_theme FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_theme
  USING (tenant_id = app_current_tenant()) WITH CHECK (tenant_id = app_current_tenant());
