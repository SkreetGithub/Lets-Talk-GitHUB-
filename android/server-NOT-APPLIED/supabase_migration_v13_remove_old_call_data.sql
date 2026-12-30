-- =====================================================================================
-- NOT APPLIED. Needs Skreet's approval before it is run.
-- =====================================================================================
-- Let Talk v13: remove old call connection data.
--
-- Why: to connect a call, two devices swap technical notes that hold network addresses. The privacy policy says they are kept
-- "only as long as needed to set up the call". Today they stay until the account is deleted.
--
-- What it does: once an hour, notes older than one hour are removed (`call_signals`, and `group_call_signals` once group calls
-- are in place). So nothing stays longer than about two hours. The apps read each note within seconds and remember it, so a
-- call that runs for hours is not touched.
-- What stays: the call list (`calls`, `group_calls`: who, when, how long), messages, everything else.
--
-- One hour counts from when the SERVER got the note (new column `received_at`), not from the phone's clock, which may be wrong.
-- Notes that are there when this file runs count as received at that moment, so they go one to two hours later.
-- iPhone, Android and desktop apps need no update. Uses Supabase's own timer (pg_cron). Safe to run more than once.
-- Group calls: works in any order with 09 to 09g, but their notes are only removed once 09f (server clock) is there too.
--
-- Way back: supabase_migration_v13_UNDO.sql. It stops the removing. Notes already removed don't come back (nobody needs them).
-- Supabase's backups keep removed rows until the backup itself expires.
-- Did it work? select status, return_message, start_time from cron.job_run_details order by start_time desc limit 5;

begin;
set local lock_timeout = '5s';      -- if the table is busy, stop with an error and change nothing: just run it again

alter table public.call_signals add column if not exists received_at timestamptz not null default now();

create or replace function public.remove_old_call_data() returns integer language plpgsql set search_path = public as $$
declare
  n integer; g integer := 0;
begin
  -- A time in the future can only be made up by a changed app: treated as old, so nobody can keep notes forever.
  delete from call_signals where received_at < now() - interval '1 hour' or received_at > now() + interval '1 hour';
  get diagnostics n = row_count;
  if exists (select 1 from pg_trigger where tgname = 'group_call_signal_time' and tgrelid = to_regclass('public.group_call_signals')) then
    execute 'delete from public.group_call_signals where created_at < now() - interval ''1 hour''';
    get diagnostics g = row_count;
  end if;
  return n + g;
end $$;
revoke all on function public.remove_old_call_data() from public, anon, authenticated;

create extension if not exists pg_cron;
select cron.schedule('let-talk-remove-old-call-data', '23 * * * *', 'select public.remove_old_call_data()');   -- same name again = replaced, not doubled

commit;
notify pgrst, 'reload schema';
