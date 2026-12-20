-- NOT APPLIED. Web push subscriptions for the web app (incoming calls / messages while the
-- Let Talk tab is closed). Pairs with NOT_APPLIED_04_web_push.md.
-- push_tokens today allows kind IN ('apns','voip') with one row per (user_id, kind);
-- a browser subscription is a JSON object, and a user can have several browsers.

create table if not exists public.web_push_subscriptions (
    id          uuid primary key default gen_random_uuid(),
    user_id     text not null references public.profiles(id) on delete cascade,
    endpoint    text not null unique,
    p256dh      text not null,
    auth        text not null,
    user_agent  text,
    created_at  timestamptz not null default now()
);
alter table public.web_push_subscriptions enable row level security;
create policy "own web push subs" on public.web_push_subscriptions for all
    using (auth.uid()::text = user_id) with check (auth.uid()::text = user_id);
