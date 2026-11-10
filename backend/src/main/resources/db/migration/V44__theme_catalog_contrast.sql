-- compat: additive
-- Contraste mínimo del tema Aurora (WCAG AA): fg.muted sobre bg.sunken y bg.sidebar (4,34 -> 4,60)
-- y fg.subtle sobre bg.app y bg.surface (2,45 -> 3,11). Solo cambian esos dos tokens; se conserva el tono.
UPDATE theme
   SET version = version + 1,
       tokens = jsonb_set(jsonb_set(tokens, '{color,fg,muted}', '"#617086"'), '{color,fg,subtle}', '"#7e90aa"')
 WHERE code = 'aurora';
