-- NOT APPLIED. Pro includes 30 invites a month. Counted and enforced on the SERVER: the app only
-- displays the limit (a client-side count could be bypassed). An "invite" = inviting someone who
-- isn't on Let Talk yet (invite link / SMS / email), recorded through record_invite() before the
-- app shows the share sheet or sends the message.
-- Requires NOT_APPLIED_07_profiles_plan.sql (profiles.plan) first.

create table if not exists public.invites (
    id          uuid primary key default gen_random_uuid(),
    inviter_id  text not null references public.profiles(id) on delete cascade,
    channel     text not null check (channel in ('link', 'sms', 'email', 'qr')),
    target_hash text,                         -- sha256 of the phone/email, never the raw value
    created_at  timestamptz not null default now()
);
create index if not exists invites_inviter_month on public.invites (inviter_id, created_at);
alter table public.invites enable row level security;
create policy "read own invites" on public.invites for select using (auth.uid()::text = inviter_id);
-- No insert policy: rows are only written by record_invite() below.

-- Plan -> monthly limit. NULL = no limit. Keep in sync with webapp/src/core/plans.ts.
create or replace function public.invite_limit(p_plan text) returns int
language sql immutable as $$
  select case p_plan when 'pro' then 30 else null end;
$$;

-- Records one invite for the caller, or raises INVITE_LIMIT when the month's quota is used.
-- Returns the invites left this month (NULL = unlimited). Months are calendar months in UTC.
create or replace function public.record_invite(p_channel text, p_target_hash text default null)
returns int language plpgsql security definer set search_path = public as $$
declare
  me text := auth.uid()::text;
  lim int;
  used int;
begin
  if me is null then raise exception 'not signed in'; end if;
  select invite_limit(plan) into lim from profiles where id = me;
  perform pg_advisory_xact_lock(hashtext('invites:' || me));   -- no double-spend under races
  select count(*) into used from invites
   where inviter_id = me and created_at >= date_trunc('month', now() at time zone 'utc') at time zone 'utc';
  if lim is not null and used >= lim then
    raise exception 'INVITE_LIMIT:%', lim using errcode = 'P0001', hint = 'Monthly invite limit reached.';
  end if;
  insert into invites (inviter_id, channel, target_hash) values (me, p_channel, p_target_hash);
  return case when lim is null then null else lim - used - 1 end;
end $$;
revoke all on function public.record_invite(text, text) from public, anon;
grant execute on function public.record_invite(text, text) to authenticated;

notify pgrst, 'reload schema';
