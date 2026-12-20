-- NOT APPLIED. Optional. Lets the web app (and later iOS) hear about new calls and messages
-- instantly instead of on the next poll (1.5 s calls / 2 s messages). RLS still applies to
-- Realtime, so each user only receives rows they can already SELECT.
-- The web app already subscribes to INSERTs on `calls` for the callee; until this runs, that
-- subscription is simply silent and polling does the work.

alter publication supabase_realtime add table public.calls;
alter publication supabase_realtime add table public.call_signals;
alter publication supabase_realtime add table public.messages;
