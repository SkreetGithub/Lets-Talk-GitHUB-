-- NOT APPLIED. Small correction to docs/NOT_APPLIED_09_group_calls.sql (branch feat/group-calls-spec).
-- Run it right after that file, only when Skreet has approved group calls. Safe to run more than once.
--
-- Why: someone whose phone is off never answers, so their row stays 'invited' for good. With the original
-- function they then (1) can't be called again: the button silently does nothing, and (2) keep one of the
-- 4 places. Here an invite older than 45 seconds counts as unanswered. Nothing else changes.

create or replace function public.invite_to_group_call(p_call_id text, p_user_id text)
returns void language plpgsql security definer set search_path = public as $$
declare
  me text := auth.uid()::text;
  u text := lower(p_user_id);
  active int;
begin
  if not exists (select 1 from group_call_participants where call_id = p_call_id and user_id = me and state = 'joined') then
    raise exception 'not in this call';
  end if;
  if exists (select 1 from group_calls where id = p_call_id and ended_at is not null) then raise exception 'GROUP_ENDED'; end if;
  if exists (select 1 from blocks where (blocker_id = u and blocked_id = me) or (blocker_id = me and blocked_id = u)) then
    raise exception 'GROUP_BLOCKED';
  end if;
  perform pg_advisory_xact_lock(hashtext('group:' || p_call_id));
  select count(*) into active from group_call_participants
   where call_id = p_call_id and user_id <> u
     and (state = 'joined' or (state in ('invited', 'ringing') and invited_at > now() - interval '45 seconds'));
  if active >= 4 then raise exception 'GROUP_FULL:4'; end if;
  insert into group_call_participants (call_id, user_id, state, invited_by)
       values (p_call_id, u, 'invited', me)
  on conflict (call_id, user_id) do update
       set state = 'invited', invited_by = me, invited_at = now(), left_at = null, updated_at = now()
     where group_call_participants.state in ('declined', 'left', 'missed')
        or (group_call_participants.state in ('invited', 'ringing')
            and group_call_participants.invited_at <= now() - interval '45 seconds');
end $$;
revoke all on function public.invite_to_group_call(text, text) from public, anon;
grant execute on function public.invite_to_group_call(text, text) to authenticated;
