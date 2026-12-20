-- NOT APPLIED. Adds the billing plan to profiles. The web app already reads profiles.plan
-- (missing column / null = "free"). Only the server (Stripe webhook, service role) may change it.

alter table public.profiles add column if not exists plan text not null default 'free';
alter table public.profiles add column if not exists plan_renews_at timestamptz;
alter table public.profiles add column if not exists stripe_customer_id text;

do $$ begin
  alter table public.profiles add constraint profiles_plan_check
    check (plan in ('free', 'pro', 'teams', 'business'));
exception when duplicate_object then null; end $$;

-- Users must not be able to give themselves a plan with a normal profile update.
create or replace function public.profiles_guard_plan() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is not null and (
       new.plan is distinct from old.plan
    or new.plan_renews_at is distinct from old.plan_renews_at
    or new.stripe_customer_id is distinct from old.stripe_customer_id) then
    raise exception 'plan fields are managed by billing';
  end if;
  return new;
end $$;

drop trigger if exists profiles_guard_plan on public.profiles;
create trigger profiles_guard_plan before update on public.profiles
  for each row execute function public.profiles_guard_plan();

-- Optional: real waitlist instead of the app's mailto link.
create table if not exists public.plan_waitlist (
  user_id text not null references public.profiles(id) on delete cascade,
  plan text not null check (plan in ('pro', 'teams', 'business')),
  created_at timestamptz not null default now(),
  primary key (user_id, plan)
);
alter table public.plan_waitlist enable row level security;
create policy "own waitlist" on public.plan_waitlist for all
  using (auth.uid()::text = user_id) with check (auth.uid()::text = user_id);

notify pgrst, 'reload schema';
