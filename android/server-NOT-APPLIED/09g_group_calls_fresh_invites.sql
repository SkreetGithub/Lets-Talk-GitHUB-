-- NOT APPLIED. Small addition to NOT_APPLIED_09_group_calls.sql. Run it after 09, 09b, 09c, 09d and 09e, only when
-- Skreet has approved group calls. Safe to run more than once. (09f is the Android builder's: the server's time on
-- every connection message.)
--
-- Why: an invite only rings for 45 seconds, and the app worked that out with the computer's own clock. On a computer
-- whose clock is more than 45 seconds ahead, group calls never rang; on one that is behind, old calls rang. Here the
-- server's clock decides. It only reads, and only shows a person their own invites. Without this file the desktop
-- goes on using the computer's clock.

create or replace function public.my_group_call_invites()
returns table (call_id text, invited_at timestamptz) language sql stable security invoker set search_path = public as $$
  select p.call_id, p.invited_at from group_call_participants p
   where p.user_id = auth.uid()::text and p.state = 'invited' and p.invited_at > now() - interval '45 seconds'
   order by p.invited_at desc limit 5;
$$;
revoke all on function public.my_group_call_invites() from public, anon;
grant execute on function public.my_group_call_invites() to authenticated;
