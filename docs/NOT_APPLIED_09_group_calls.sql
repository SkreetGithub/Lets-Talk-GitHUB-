-- NOT APPLIED. Let Talk group calls (up to 4 people, mesh WebRTC). See docs/GROUP_CALLS_SPEC.md.
--
-- ADDITIVE ONLY: new tables, new functions, new policies on the new tables. Nothing here alters
-- profiles, calls, call_signals, push_tokens, messages or any existing policy, trigger or
-- function, so iPhone build 1.0 and the 1-on-1 call flow are unaffected.
-- Safe to run more than once. Run in Supabase → SQL Editor only after Skreet approves.

-- ---------------------------------------------------------------------------------------------
-- 1. Tables
-- ---------------------------------------------------------------------------------------------

create table if not exists public.group_calls (
    id          text primary key,                       -- uppercase UUID string, like calls.id
    host_id     text not null references public.profiles(id) on delete cascade,
    kind        text not null default 'video' check (kind in ('audio', 'video')),
    from_call_id text,                                  -- the 1-on-1 calls.id it was upgraded from (informational, no FK)
    created_at  timestamptz not null default now(),
    ended_at    timestamptz
);

create table if not exists public.group_call_participants (
    call_id     text not null references public.group_calls(id) on delete cascade,
    user_id     text not null references public.profiles(id) on delete cascade,
    state       text not null default 'invited'
                check (state in ('invited', 'ringing', 'joined', 'declined', 'left', 'missed')),
    invited_by  text references public.profiles(id) on delete set null,
    language    text check (language is null or language ~ '^[a-z]{2}(-[A-Za-z]{2,4})?$'),
    invited_at  timestamptz not null default now(),
    joined_at   timestamptz,
    left_at     timestamptz,
    updated_at  timestamptz not null default now(),
    primary key (call_id, user_id)
);
create index if not exists group_call_participants_user on public.group_call_participants (user_id, state, invited_at desc);

-- Per-recipient signaling. One row = one message from one peer to one peer.
create table if not exists public.group_call_signals (
    id              text primary key,                  -- uppercase UUID string
    call_id         text not null references public.group_calls(id) on delete cascade,
    from_id         text not null references public.profiles(id) on delete cascade,
    to_id           text not null references public.profiles(id) on delete cascade,
    type            text not null check (type in ('offer', 'answer', 'iceCandidate', 'bye')),
    sdp             text,
    candidate       text,
    sdp_mline_index integer,
    sdp_mid         text,
    created_at      timestamptz not null default now()
);
create index if not exists group_call_signals_to on public.group_call_signals (call_id, to_id, created_at);

-- Which devices can take part in group calls. Old builds never write here, so they never get
-- group invites pushed to them. One row per app install.
create table if not exists public.group_call_devices (
    device_id     text primary key,                    -- random id the app generates once per install
    user_id       text not null references public.profiles(id) on delete cascade,
    platform      text not null check (platform in ('ios', 'android', 'web')),
    app_version   text not null,
    voip_token    text,                                -- iOS PushKit token of THIS install (group rings go only here)
    push_token    text,                                -- Android push token of THIS install, if any
    updated_at    timestamptz not null default now()
);
create index if not exists group_call_devices_user on public.group_call_devices (user_id);

-- ---------------------------------------------------------------------------------------------
-- 2. Helpers
-- ---------------------------------------------------------------------------------------------

create or replace function public.is_group_call_member(p_call_id text)
returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from group_call_participants
                  where call_id = p_call_id and user_id = auth.uid()::text);
$$;
revoke all on function public.is_group_call_member(text) from public, anon;
grant execute on function public.is_group_call_member(text) to authenticated;

-- ---------------------------------------------------------------------------------------------
-- 3. Row level security: only participants can read; writes go through the functions below
--    (signals are inserted directly, but only between two participants of the call).
-- ---------------------------------------------------------------------------------------------

alter table public.group_calls enable row level security;
alter table public.group_call_participants enable row level security;
alter table public.group_call_signals enable row level security;
alter table public.group_call_devices enable row level security;

drop policy if exists "members read group calls" on public.group_calls;
create policy "members read group calls" on public.group_calls for select
  using (public.is_group_call_member(id));

drop policy if exists "members read participants" on public.group_call_participants;
create policy "members read participants" on public.group_call_participants for select
  using (public.is_group_call_member(call_id));

drop policy if exists "read my signals" on public.group_call_signals;
create policy "read my signals" on public.group_call_signals for select
  using (to_id = auth.uid()::text or from_id = auth.uid()::text);

drop policy if exists "send signals to members" on public.group_call_signals;
create policy "send signals to members" on public.group_call_signals for insert
  with check (
    from_id = auth.uid()::text
    and exists (select 1 from group_call_participants p
                 where p.call_id = group_call_signals.call_id and p.user_id = from_id and p.state = 'joined')
    and exists (select 1 from group_call_participants p
                 where p.call_id = group_call_signals.call_id and p.user_id = to_id)
  );

drop policy if exists "own devices" on public.group_call_devices;
create policy "own devices" on public.group_call_devices for all
  using (user_id = auth.uid()::text) with check (user_id = auth.uid()::text);

-- Anyone signed in may ask whether a user has a group-capable device (no tokens exposed).
create or replace function public.group_calls_supported(p_user_ids text[])
returns text[] language sql stable security definer set search_path = public as $$
  select coalesce(array_agg(distinct user_id), '{}') from group_call_devices
   where user_id = any(select lower(u) from unnest(p_user_ids) u)
     and updated_at > now() - interval '60 days';
$$;
revoke all on function public.group_calls_supported(text[]) from public, anon;
grant execute on function public.group_calls_supported(text[]) to authenticated;

-- ---------------------------------------------------------------------------------------------
-- 4. Functions (all checks live here)
-- ---------------------------------------------------------------------------------------------

-- Creates a group call: me = host, joined; invitees = invited. Max 4 people in total.
-- Skips invitees who blocked me or whom I blocked. Returns the new call id.
create or replace function public.create_group_call(p_invitees text[], p_kind text default 'video', p_from_call_id text default null, p_language text default null)
returns text language plpgsql security definer set search_path = public as $$
declare
  me text := auth.uid()::text;
  new_id text := upper(gen_random_uuid()::text);
  u text;
  n int := 0;
begin
  if me is null then raise exception 'not signed in'; end if;
  if coalesce(array_length(p_invitees, 1), 0) = 0 then raise exception 'GROUP_NO_INVITEES'; end if;
  if array_length(p_invitees, 1) > 3 then raise exception 'GROUP_FULL:4'; end if;
  insert into group_calls (id, host_id, kind, from_call_id) values (new_id, me, coalesce(p_kind, 'video'), p_from_call_id);
  insert into group_call_participants (call_id, user_id, state, invited_by, language, joined_at)
       values (new_id, me, 'joined', me, p_language, now());
  foreach u in array p_invitees loop
    u := lower(u);
    continue when u = me;
    continue when exists (select 1 from blocks where (blocker_id = u and blocked_id = me) or (blocker_id = me and blocked_id = u));
    continue when not exists (select 1 from profiles where id = u);
    insert into group_call_participants (call_id, user_id, state, invited_by) values (new_id, u, 'invited', me)
      on conflict do nothing;
    n := n + 1;
  end loop;
  if n = 0 then raise exception 'GROUP_NO_INVITEES'; end if;
  return new_id;
end $$;

-- Adds one person to a running call. Caller must be joined. Max 4 active (invited/ringing/joined).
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
   where call_id = p_call_id and state in ('invited', 'ringing', 'joined') and user_id <> u;
  if active >= 4 then raise exception 'GROUP_FULL:4'; end if;
  insert into group_call_participants (call_id, user_id, state, invited_by)
       values (p_call_id, u, 'invited', me)
  on conflict (call_id, user_id) do update
       set state = 'invited', invited_by = me, invited_at = now(), left_at = null, updated_at = now()
     where group_call_participants.state in ('declined', 'left', 'missed');
end $$;

-- My own state: 'ringing' (shown), 'joined', 'declined', 'left', 'missed'. Ends the call when nobody is
-- joined and nobody is still being invited. Returns the call's state for convenience.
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
   where call_id = p_call_id and user_id = me;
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

revoke all on function public.create_group_call(text[], text, text, text) from public, anon;
revoke all on function public.invite_to_group_call(text, text) from public, anon;
revoke all on function public.set_group_call_state(text, text, text) from public, anon;
grant execute on function public.create_group_call(text[], text, text, text) to authenticated;
grant execute on function public.invite_to_group_call(text, text) to authenticated;
grant execute on function public.set_group_call_state(text, text, text) to authenticated;

-- ---------------------------------------------------------------------------------------------
-- 5. Housekeeping (optional; run by pg_cron or by hand): signals are only needed while connecting.
-- ---------------------------------------------------------------------------------------------
-- delete from public.group_call_signals where created_at < now() - interval '1 day';

-- 6. Optional: Realtime for faster ringing/joining (polling works without it).
-- alter publication supabase_realtime add table public.group_call_participants;
-- alter publication supabase_realtime add table public.group_call_signals;

notify pgrst, 'reload schema';
