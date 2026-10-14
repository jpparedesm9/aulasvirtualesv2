-- Proveedor ANTHROPIC (API directa de Claude): amplía el CHECK de proveedor, solo chat, y siembra los modelos inactivos.
ALTER TABLE ai_model DROP CONSTRAINT ai_model_provider_check;
ALTER TABLE ai_model ADD CONSTRAINT ai_model_provider_check CHECK (provider IN ('BEDROCK','DEEPINFRA','ANTHROPIC'));
ALTER TABLE ai_model ADD CONSTRAINT ai_model_anthropic_chat_only CHECK (provider <> 'ANTHROPIC' OR kind = 'CHAT');

INSERT INTO ai_model (id, provider, kind, model_id, label, price_in, price_out, price_cached, max_concurrency, supports_json, dimensions, extra_params, active, sort_order, notes) VALUES
 (gen_random_uuid(), 'ANTHROPIC', 'CHAT', 'claude-sonnet-5-5', 'Claude Sonnet 5.5 (Anthropic)', NULL, NULL, NULL, 50, false, NULL, NULL, false, 70, 'Completar precios y probar antes de activar'),
 (gen_random_uuid(), 'ANTHROPIC', 'CHAT', 'claude-haiku-5-5',  'Claude Haiku 5.5 (Anthropic)',  NULL, NULL, NULL, 50, false, NULL, NULL, false, 80, 'Completar precios y probar antes de activar'),
 (gen_random_uuid(), 'ANTHROPIC', 'CHAT', 'claude-opus-5-5',   'Claude Opus 5.5 (Anthropic)',   NULL, NULL, NULL, 50, false, NULL, NULL, false, 90, 'Completar precios y probar antes de activar')
ON CONFLICT (provider, model_id) DO NOTHING;
