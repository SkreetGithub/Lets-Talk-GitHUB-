-- NOT APPLIED. Run it after 09, 09b, 09c and 09d. Only when Skreet has approved group calls. Safe to run more than once.
--
-- Why: a phone keeps one id for life. When someone signs out without internet, the phone stays listed under their name,
-- the next person to sign in on it is refused, and the first person's group calls ring there.
-- This lets the app say "I'm signed in on this phone now". The phone then belongs to that person only.
-- It only adds one function. The apps call it instead of writing to group_call_devices themselves.
--
-- The phone's id and its Apple token are the proof that the app is on that phone, so neither may ever be shown to anyone else.
-- (The access rules already hide them, and the ringing function no longer puts the id in its answer.)

create or replace function public.register_group_call_device(
  p_device_id text, p_platform text, p_app_version text, p_voip_token text default null, p_push_token text default null)
returns void language plpgsql security definer set search_path = public as $$
declare
  me text := auth.uid()::text;
  voip text := nullif(trim(p_voip_token), '');
  push text := nullif(trim(p_push_token), '');
begin
  if me is null then raise exception 'not signed in'; end if;
  if p_device_id is null or p_device_id !~ '^[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}$' then raise exception 'bad device id'; end if;
  if p_platform is null or p_platform not in ('ios', 'android', 'web') then raise exception 'bad platform'; end if;
  if length(coalesce(p_app_version, '')) not between 1 and 40 then raise exception 'bad app version'; end if;
  if (voip is not null and (p_platform <> 'ios' or voip !~ '^[0-9A-Fa-f]+$' or length(voip) not between 32 and 400))
     or (push is not null and (p_platform <> 'android' or length(push) > 4096)) then raise exception 'bad token'; end if;

  -- One at a time, so two sign-ins on one phone can't both end up listed.
  perform pg_advisory_xact_lock(hashtext('group_call_devices'));

  -- The same phone under an older id (the app was removed and installed again): only the newest listing counts.
  delete from group_call_devices
   where device_id <> p_device_id and (lower(voip_token) = lower(voip) or push_token = push);

  insert into group_call_devices as d (device_id, user_id, platform, app_version, voip_token, push_token, updated_at)
       values (p_device_id, me, p_platform, p_app_version, voip, push, now())
  on conflict (device_id) do update
     set user_id = me, platform = excluded.platform, app_version = excluded.app_version, updated_at = now(),
         -- No token sent: the same person keeps the one we have. A new person starts without the old one.
         voip_token = coalesce(excluded.voip_token, case when d.user_id = me then d.voip_token end),
         push_token = coalesce(excluded.push_token, case when d.user_id = me then d.push_token end);
end $$;
revoke all on function public.register_group_call_device(text, text, text, text, text) from public, anon;
grant execute on function public.register_group_call_device(text, text, text, text, text) to authenticated;

notify pgrst, 'reload schema';
