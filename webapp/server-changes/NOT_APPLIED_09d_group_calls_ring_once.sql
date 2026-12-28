-- NOT APPLIED. Run it after 09, 09b and 09c, and before the iPhone ringing function
-- (docs/NOT_APPLIED_10_send-group-call-push) is deployed. Only when Skreet has approved group calls. Safe to run more than once.
--
-- Why: adding a third person rang the second person's iPhone again, because nothing remembered who had been rung.
-- The function writes the time here when it rings someone. Being invited again starts fresh. Nothing else changes.

alter table public.group_call_participants add column if not exists pushed_at timestamptz;

notify pgrst, 'reload schema';
