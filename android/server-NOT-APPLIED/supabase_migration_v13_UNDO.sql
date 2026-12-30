-- NOT APPLIED. The way back from supabase_migration_v13_remove_old_call_data.sql: stops removing old call connection data.
-- Safe to run more than once, during calls too. pg_cron stays switched on, because something else may use it by then.
begin;
set local lock_timeout = '5s';
do $$ begin
  if to_regclass('cron.job') is not null then
    perform cron.unschedule(jobid) from cron.job where jobname = 'let-talk-remove-old-call-data';
  end if;
end $$;
drop function if exists public.remove_old_call_data();
alter table public.call_signals drop column if exists received_at;
commit;
notify pgrst, 'reload schema';
