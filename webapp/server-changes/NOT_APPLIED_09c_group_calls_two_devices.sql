-- NOT APPLIED. Small correction to NOT_APPLIED_09_group_calls.sql. Run it after 09 and 09b, only when Skreet has
-- approved group calls. Safe to run more than once.
--
-- Why: someone signed in on a phone AND a computer is rung on both. After they answer on one, a slow "ringing" or
-- "missed" from the other one overwrote "joined", and everybody else dropped them from the call. Here those two
-- words only count while the invite is still unanswered. Nothing else changes.

create or replace function public.set_group_call_state(p_call_id text, p_state text, p_language text default null)
returns text language plpgsql security definer set search_path = public as $$
declare
  me text := auth.uid()::text;
  active int;
begin
  if p_state not in ('ringing', 'joined', 'declined', 'left', 'missed') then raise exception 'bad state'; end if;
  perform pg_advisory_xact_lock(hashtext('group:' || p_call_id));
  if p_state = 'joined' then
    if exists (select 1 from group_calls where id = p_call_id and ended_at is not null) then raise exception 'GROUP_ENDED'; end if;
    select count(*) into active from group_call_participants
     where call_id = p_call_id and state = 'joined' and user_id <> me;
    if active >= 4 then raise exception 'GROUP_FULL:4'; end if;     -- 4 others already joined: I'd be the 5th
  end if;
  update group_call_participants
     set state = p_state,
         language = coalesce(p_language, language),
         joined_at = case when p_state = 'joined' then now() else joined_at end,
         left_at = case when p_state in ('left', 'declined', 'missed') then now() else left_at end,
         updated_at = now()
   where call_id = p_call_id and user_id = me
     and (p_state not in ('ringing', 'missed') or state in ('invited', 'ringing'));
  if not found and p_state in ('ringing', 'missed')
     and exists (select 1 from group_call_participants where call_id = p_call_id and user_id = me) then
    return 'active';                                      -- already answered or turned down somewhere else
  end if;
  if not found then raise exception 'not invited'; end if;
  -- The call is over when nobody is in it and nobody is still being rung (or invites are stale).
  if not exists (select 1 from group_call_participants
                  where call_id = p_call_id
                    and (state = 'joined' or (state in ('invited', 'ringing') and invited_at > now() - interval '45 seconds'))) then
    update group_calls set ended_at = coalesce(ended_at, now()) where id = p_call_id;
    return 'ended';
  end if;
  -- One person left alone with no pending invites: end it too.
  if (select count(*) from group_call_participants where call_id = p_call_id and state = 'joined') <= 1
     and not exists (select 1 from group_call_participants where call_id = p_call_id and state in ('invited', 'ringing')
                       and invited_at > now() - interval '45 seconds')
     and p_state in ('left', 'declined', 'missed') then
    update group_calls set ended_at = coalesce(ended_at, now()) where id = p_call_id;
    return 'ended';
  end if;
  return 'active';
end $$;
revoke all on function public.set_group_call_state(text, text, text) from public, anon;
grant execute on function public.set_group_call_state(text, text, text) to authenticated;
