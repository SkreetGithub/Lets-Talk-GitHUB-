-- =====================================================================================
-- NOT APPLIED. Written for the Android app; needs Skreet's approval before it is run.
-- =====================================================================================
-- Let Talk v11: tell phones about new calls and messages instantly (Supabase Realtime)
-- instead of only by polling. Used by the Android "Always ready for calls" service, which holds
-- one Realtime connection so an Android phone rings even when Let Talk is closed. No Firebase.
--
-- Changes: adds `calls` and `messages` to the supabase_realtime publication.
-- Does NOT change: columns, data or RLS. Realtime only sends a row to a signed-in user who can
-- already SELECT it under the existing policies (a callee their calls, a receiver their messages).
-- iPhone: unaffected (it keeps polling). Safe to run more than once.
-- Until this runs, the Android service still works by polling every 15 s (slower, more battery).

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_publication_tables WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'calls') THEN
    ALTER PUBLICATION supabase_realtime ADD TABLE public.calls;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_publication_tables WHERE pubname = 'supabase_realtime' AND schemaname = 'public' AND tablename = 'messages') THEN
    ALTER PUBLICATION supabase_realtime ADD TABLE public.messages;
  END IF;
END $$;
