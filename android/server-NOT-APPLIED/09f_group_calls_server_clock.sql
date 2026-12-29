-- NOT APPLIED. Small correction to NOT_APPLIED_09_group_calls.sql. Run it after 09, 09b, 09c, 09d and 09e, only when
-- Skreet has approved group calls. Safe to run more than once.
--
-- Why: the desktop app writes its own computer's time on every connection message, and Android asks only for messages
-- newer than the moment it joined. From a computer whose clock is two minutes slow, Android saw nothing and never
-- connected. A clock that is ahead is worse: Android would then miss everybody's messages. Here the server's clock
-- always counts, whatever the app sends. Nothing else changes.

create or replace function public.group_call_signal_time() returns trigger language plpgsql as $$
begin
  new.created_at := now();
  return new;
end $$;
drop trigger if exists group_call_signal_time on public.group_call_signals;
create trigger group_call_signal_time before insert on public.group_call_signals for each row execute function public.group_call_signal_time();
