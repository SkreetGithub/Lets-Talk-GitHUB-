-- =====================================================================================
-- NOT APPLIED. Written for the Android app; needs Skreet's approval before it is run.
-- Do not run it until the Android FCM work (see android/STATUS.md) is ready to ship.
-- =====================================================================================
-- Let Talk v11: let Android phones register a Firebase Cloud Messaging (FCM) token, so calls
-- and messages can reach an Android phone when Let Talk is closed.
--
-- Today push_tokens.kind only allows 'apns' and 'voip' (iPhone). Android needs one more kind:
--   'fcm' : the Android phone's FCM registration token (used for both calls and messages).
-- The primary key stays (user_id, kind), so one Android phone per account, like iOS today.
-- Safe to run more than once. Changes nothing for existing iPhone rows.

ALTER TABLE push_tokens DROP CONSTRAINT IF EXISTS push_tokens_kind_check;
ALTER TABLE push_tokens ADD CONSTRAINT push_tokens_kind_check CHECK (kind IN ('apns', 'voip', 'fcm'));

NOTIFY pgrst, 'reload schema';
