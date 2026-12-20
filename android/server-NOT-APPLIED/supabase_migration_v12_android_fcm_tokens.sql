-- =====================================================================================
-- NOT APPLIED. Written for the Android app; needs Skreet's approval before it is run.
-- =====================================================================================
-- Let Talk v12: optional Google push wake-up for Android (see SETUP_FCM.md).
-- Allows push_tokens.kind = 'fcm' (today only 'apns' / 'voip'). The token is only an address
-- to send a tiny "wake up" signal to; calls and messages still live only in Supabase.
-- Safe to run more than once. Changes nothing for iPhone rows.

ALTER TABLE push_tokens DROP CONSTRAINT IF EXISTS push_tokens_kind_check;
ALTER TABLE push_tokens ADD CONSTRAINT push_tokens_kind_check CHECK (kind IN ('apns', 'voip', 'fcm'));

NOTIFY pgrst, 'reload schema';
