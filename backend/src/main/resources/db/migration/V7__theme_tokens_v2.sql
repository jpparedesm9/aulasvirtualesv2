-- V7: tokens de tema v2 (capa semántica del design system AulasVirtuales) y tema de referencia `aulas`.
-- Reemplaza los tokens de los 4 temas existentes y vacía overrides (no hay tenants en producción).

INSERT INTO theme(code, name, description, tokens, sort_order) VALUES
('aulas', 'AulasVirtuales', 'Tema de referencia de la plataforma: iris, neutros cálidos, Geist y Fraunces.', '{
  "color": {
    "bg":     {"app":"#fbfbfa","surface":"#ffffff","sunken":"#f7f7f5","elevated":"#ffffff","sidebar":"#f7f7f5","inverse":"#1f1f1d"},
    "fg":     {"primary":"#1f1f1d","default":"#2f2f2c","muted":"#6b6b64","subtle":"#8c8c84","disabled":"#b4b4ac","onBrand":"#ffffff","onStrong":"#ffffff","link":"#4b41d4","linkHover":"#3d36ad"},
    "border": {"subtle":"#e3e3df","default":"#d3d3cd","strong":"#b4b4ac","focus":"#5d54e8"},
    "fill":   {"subtle":"#f1f1ef","subtleHover":"#ebebe8","strong":"#2f2f2c","strongHover":"#1f1f1d"},
    "accent": {"default":"#5d54e8","hover":"#4b41d4","soft":"#f0effe","softHover":"#e1dffd"},
    "status": {"success":"#12b76a","successSoft":"#ecfdf3","info":"#2e90fa","infoSoft":"#eff8ff","warning":"#f79009","warningSoft":"#fffaeb","danger":"#f04438","dangerSoft":"#fef3f2","xp":"#e8a300","xpSoft":"#fff8e1"}
  },
  "font":   {"sans":"Geist","display":"Geist","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":6,"md":10,"lg":14,"xl":20,"2xl":24},
  "shadow": {"focusRing":"rgba(93,84,232,0.18)"},
  "layout": {"navStyle":"sidebar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb, 0);

UPDATE theme SET version = version + 1, name = 'Aurora', description = 'Azul institucional, limpio y luminoso.', tokens = '{
  "color": {
    "bg":     {"app":"#f8fafc","surface":"#ffffff","sunken":"#f1f5f9","elevated":"#ffffff","sidebar":"#f1f5f9","inverse":"#0f172a"},
    "fg":     {"primary":"#0f172a","default":"#1e293b","muted":"#64748b","subtle":"#94a3b8","disabled":"#cbd5e1","onBrand":"#ffffff","onStrong":"#ffffff","link":"#1d4ed8","linkHover":"#1e40af"},
    "border": {"subtle":"#e2e8f0","default":"#cbd5e1","strong":"#94a3b8","focus":"#2563eb"},
    "fill":   {"subtle":"#f1f5f9","subtleHover":"#e2e8f0","strong":"#1e293b","strongHover":"#0f172a"},
    "accent": {"default":"#2563eb","hover":"#1d4ed8","soft":"#eff6ff","softHover":"#dbeafe"},
    "status": {"success":"#16a34a","successSoft":"#f0fdf4","info":"#0284c7","infoSoft":"#f0f9ff","warning":"#f59e0b","warningSoft":"#fffbeb","danger":"#dc2626","dangerSoft":"#fef2f2","xp":"#d97706","xpSoft":"#fffbeb"}
  },
  "font":   {"sans":"Inter","display":"Inter","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":4,"md":8,"lg":12,"xl":16,"2xl":20},
  "shadow": {"focusRing":"rgba(37,99,235,0.2)"},
  "layout": {"navStyle":"sidebar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'aurora';

UPDATE theme SET version = version + 1, name = 'Campus', description = 'Verde académico con acentos cálidos.', tokens = '{
  "color": {
    "bg":     {"app":"#ffffff","surface":"#ffffff","sunken":"#f0fdf4","elevated":"#ffffff","sidebar":"#f0fdf4","inverse":"#052e16"},
    "fg":     {"primary":"#052e16","default":"#1f2937","muted":"#4b5563","subtle":"#6b7280","disabled":"#9ca3af","onBrand":"#ffffff","onStrong":"#ffffff","link":"#15803d","linkHover":"#166534"},
    "border": {"subtle":"#e5e7eb","default":"#d1d5db","strong":"#9ca3af","focus":"#15803d"},
    "fill":   {"subtle":"#f3f4f6","subtleHover":"#e5e7eb","strong":"#1f2937","strongHover":"#052e16"},
    "accent": {"default":"#15803d","hover":"#166534","soft":"#f0fdf4","softHover":"#dcfce7"},
    "status": {"success":"#15803d","successSoft":"#f0fdf4","info":"#0369a1","infoSoft":"#f0f9ff","warning":"#ea580c","warningSoft":"#fff7ed","danger":"#b91c1c","dangerSoft":"#fef2f2","xp":"#ea580c","xpSoft":"#fff7ed"}
  },
  "font":   {"sans":"Source Sans 3","display":"Merriweather","serif":"Merriweather","mono":"Geist Mono","baseSizePx":16},
  "radius": {"sm":4,"md":6,"lg":10,"xl":14,"2xl":18},
  "shadow": {"focusRing":"rgba(21,128,61,0.2)"},
  "layout": {"navStyle":"topbar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'campus';

UPDATE theme SET version = version + 1, name = 'Slate', description = 'Neutro oscuro, alto contraste, pensado para pantallas largas.', tokens = '{
  "color": {
    "bg":     {"app":"#0f172a","surface":"#1e293b","sunken":"#0b1220","elevated":"#243247","sidebar":"#111a2e","inverse":"#e2e8f0"},
    "fg":     {"primary":"#f1f5f9","default":"#e2e8f0","muted":"#94a3b8","subtle":"#64748b","disabled":"#475569","onBrand":"#0b1220","onStrong":"#0b1220","link":"#7dd3fc","linkHover":"#bae6fd"},
    "border": {"subtle":"#243247","default":"#334155","strong":"#475569","focus":"#38bdf8"},
    "fill":   {"subtle":"#243247","subtleHover":"#2e3d57","strong":"#e2e8f0","strongHover":"#f1f5f9"},
    "accent": {"default":"#38bdf8","hover":"#7dd3fc","soft":"#0c2a3d","softHover":"#113a52"},
    "status": {"success":"#4ade80","successSoft":"#052e16","info":"#38bdf8","infoSoft":"#0c2a3d","warning":"#fbbf24","warningSoft":"#3b2a05","danger":"#f87171","dangerSoft":"#3f0d0d","xp":"#fbbf24","xpSoft":"#3b2a05"}
  },
  "font":   {"sans":"IBM Plex Sans","display":"IBM Plex Sans","serif":"Fraunces","mono":"Geist Mono","baseSizePx":15},
  "radius": {"sm":6,"md":10,"lg":12,"xl":16,"2xl":20},
  "shadow": {"focusRing":"rgba(56,189,248,0.25)"},
  "layout": {"navStyle":"sidebar","density":"compact","sidebarWidthPx":240},
  "colorScheme": "dark"}'::jsonb WHERE code = 'slate';

UPDATE theme SET version = version + 1, name = 'Sunset', description = 'Cálido y cercano, para educación básica.', tokens = '{
  "color": {
    "bg":     {"app":"#fffbf5","surface":"#ffffff","sunken":"#fff1e6","elevated":"#ffffff","sidebar":"#fff1e6","inverse":"#3b0a2a"},
    "fg":     {"primary":"#3b0a2a","default":"#4a1a3a","muted":"#7c5b6a","subtle":"#9a7f8b","disabled":"#c4b0b9","onBrand":"#ffffff","onStrong":"#ffffff","link":"#be185d","linkHover":"#9d174d"},
    "border": {"subtle":"#f3dfd3","default":"#e8c9b8","strong":"#c9a28e","focus":"#db2777"},
    "fill":   {"subtle":"#fff1e6","subtleHover":"#fde6d6","strong":"#4a1a3a","strongHover":"#3b0a2a"},
    "accent": {"default":"#db2777","hover":"#be185d","soft":"#fdf2f8","softHover":"#fce7f3"},
    "status": {"success":"#059669","successSoft":"#ecfdf5","info":"#0284c7","infoSoft":"#f0f9ff","warning":"#f59e0b","warningSoft":"#fffbeb","danger":"#b91c1c","dangerSoft":"#fef2f2","xp":"#f59e0b","xpSoft":"#fffbeb"}
  },
  "font":   {"sans":"Nunito","display":"Nunito","serif":"Fraunces","mono":"Geist Mono","baseSizePx":16},
  "radius": {"sm":8,"md":14,"lg":18,"xl":24,"2xl":28},
  "shadow": {"focusRing":"rgba(219,39,119,0.2)"},
  "layout": {"navStyle":"topbar","density":"comfortable","sidebarWidthPx":248},
  "colorScheme": "light"}'::jsonb WHERE code = 'sunset';

-- Overrides del esquema antiguo ya no validan: se vacían (sin tenants en producción).
UPDATE tenant_theme SET overrides = '{}'::jsonb, version = version + 1, updated_at = now();
