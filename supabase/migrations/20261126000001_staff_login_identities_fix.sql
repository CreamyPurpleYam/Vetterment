-- ==============================================================================
-- VETterment: staff login fix, part 2 — auth.identities rows (schema-adaptive)
-- ==============================================================================
-- SUPERSEDES 20261126000000_recreate_staff_account_rpc.sql (running this alone
-- is enough; it is safe even if that file was never run).
--
-- Why: accounts created by inserting directly into auth.users via SQL may also
-- need a matching row in auth.identities to pass password sign-in. The app's
-- pet-owner registrations go through the Auth API, which manages identity
-- rows itself; SQL-created staff accounts have none.
--
-- History of this script (why it looks defensive):
--   * attempt 1 failed: column "identity_id" does not exist
--   * attempt 2 failed: identity_data NOT NULL violation — the row dump
--     revealed this project's real column set (modern layout minus
--     identity_id, and "email" positioned between provider_id and provider)
-- This version:
--   * detects the identity_id column and writes the matching layout
--   * derives provider_id / identity_data conventions from an EXISTING
--     identity row created by the Auth API (the ground truth for this
--     project), instead of assuming them
--   * wraps each backfilled user in its own exception handler, so a stray
--     legacy account can never abort the whole run (skips are reported via
--     NOTICE lines in the query result)
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- Then re-create the affected staff accounts in the app (same email; if the
-- app reports "already registered", use the password-reset block at the
-- bottom), and log in as them.
-- ==============================================================================

-- ── 1. Helper: insert the email identity row for a user if it is missing ────
create or replace function public.ensure_email_identity(p_user_id uuid)
returns void
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    v_has_identity_id boolean;
    u record;
    t record;
    v_provider_id text;
    v_identity_data jsonb;
begin
    -- Already has an email identity? Nothing to do (the "provider" column
    -- holds 'email' in every known schema version).
    if exists (
        select 1 from auth.identities
        where user_id = p_user_id and provider = 'email'
    ) then
        return;
    end if;

    select * into u from auth.users where id = p_user_id;
    if not found then
        return;
    end if;

    -- Which layout does this project's auth.identities use?
    select exists (
        select 1 from information_schema.columns
        where table_schema = 'auth'
          and table_name = 'identities'
          and column_name = 'identity_id'
    ) into v_has_identity_id;

    if v_has_identity_id then
        -- Current Supabase layout: provider_id = provider name,
        -- identity_id = the provider-side user id ("sub").
        insert into auth.identities (
            user_id, provider_id, identity_id, provider,
            last_sign_in_at, created_at, updated_at,
            email, identity_data
        ) values (
            u.id, 'email', u.id::text, 'email',
            coalesce(u.last_sign_in_at, u.created_at), u.created_at, u.updated_at,
            u.email,
            jsonb_build_object(
                'sub', u.id::text,
                'email', u.email,
                'email_verified', (u.email_confirmed_at is not null)
            )
        )
        on conflict do nothing;
        return;
    end if;

    -- Layout without identity_id (this project). Mirror the conventions of an
    -- existing identity row created by the Auth API for a working account.
    select * into t from auth.identities where provider = 'email' limit 1;

    if found then
        if t.provider_id = t.user_id::text then
            v_provider_id := u.id::text;    -- convention: provider_id holds the user's sub
        else
            v_provider_id := t.provider_id; -- convention: provider_id holds the provider name
        end if;
        if v_provider_id is null then
            v_provider_id := 'email';
        end if;

        v_identity_data := coalesce(
            t.identity_data,
            '{"sub":null,"email":null,"email_verified":false}'::jsonb
        );
        v_identity_data := jsonb_set(v_identity_data, '{sub}', to_jsonb(u.id::text));
        v_identity_data := jsonb_set(v_identity_data, '{email}', to_jsonb(u.email));
        v_identity_data := jsonb_set(
            v_identity_data,
            '{email_verified}',
            to_jsonb(u.email_confirmed_at is not null)
        );
    else
        -- No existing identity rows at all: use the modern shape.
        v_provider_id := 'email';
        v_identity_data := jsonb_build_object(
            'sub', u.id::text,
            'email', u.email,
            'email_verified', (u.email_confirmed_at is not null)
        );
    end if;

    insert into auth.identities (
        user_id, provider_id, email, provider,
        last_sign_in_at, created_at, updated_at, identity_data
    ) values (
        u.id, v_provider_id, u.email, 'email',
        coalesce(u.last_sign_in_at, u.created_at), u.created_at, u.updated_at,
        v_identity_data
    )
    on conflict do nothing;
end;
$$;

-- ── 2. Backfill: every auth user missing an email identity row ──────────────
-- Each user is isolated: one odd legacy account raises a NOTICE and the run
-- continues instead of aborting the whole script.
do $backfill$
declare
    u record;
begin
    for u in select id from auth.users
    loop
        begin
            perform public.ensure_email_identity(u.id);
        exception when others then
            raise notice 'identity backfill skipped user %: %', u.id, sqlerrm;
        end;
    end loop;
end;
$backfill$;

-- ── 3. Re-create the RPC (now also writes the identity row) ─────────────────
create extension if not exists pgcrypto with schema extensions;

do $drop$
declare
    r record;
begin
    for r in
        select p.oid::regprocedure as sig
        from pg_proc p
        join pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'public'
          and p.proname = 'create_staff_account'
    loop
        execute format('drop function %s', r.sig);
    end loop;
end
$drop$;

create function public.create_staff_account(
    p_email text,
    p_password text,
    p_full_name text,
    p_role text
)
returns text
language plpgsql
security definer
set search_path = public, extensions
as $$
declare
    v_auth_id uuid;
    v_profile_id uuid;
    v_email text;
begin
    -- ── Authorization: head veterinarian or admin only ──────────────────────
    if not exists (
        select 1
        from public.profiles
        where id = auth.uid()
          and role in ('head_vet', 'admin', 'branch_manager')
    ) then
        raise exception 'Not authorized';
    end if;

    -- ── Normalize / validate input (mirrors the app's checks) ───────────────
    v_email := lower(trim(p_email));
    if v_email is null or v_email = '' or position('@' in v_email) = 0 then
        raise exception 'Invalid email';
    end if;
    if p_password is null or length(p_password) < 8 then
        raise exception 'Password must be at least 8 characters';
    end if;
    if p_full_name is null or length(trim(p_full_name)) = 0 then
        raise exception 'Full name is required';
    end if;
    if p_role not in ('head_vet', 'vet', 'clinical_staff') then
        raise exception 'Invalid role';
    end if;

    -- ── Look up any leftovers from the old (broken) function ────────────────
    select u.id into v_auth_id
    from auth.users u
    where u.email = v_email
    limit 1;

    select pr.id into v_profile_id
    from public.profiles pr
    where lower(pr.email) = v_email
    limit 1;

    if v_auth_id is not null and v_profile_id is not null then
        raise exception 'User already registered';
    end if;

    if v_auth_id is null and v_profile_id is not null then
        -- Old function wrote the profile but never created the auth user:
        -- remove the orphan profile and create a fresh, complete account.
        delete from public.profiles where id = v_profile_id;
        v_profile_id := null;
    end if;

    if v_auth_id is not null and v_profile_id is null then
        -- Old function created the auth user but the profile insert failed:
        -- repair in place. Set the given password (properly hashed), confirm
        -- the email, and create the profile for the existing auth id.
        update auth.users
        set encrypted_password = crypt(p_password, gen_salt('bf')),
            email_confirmed_at = coalesce(email_confirmed_at, now()),
            aud = 'authenticated',
            role = 'authenticated',
            raw_app_meta_data = '{"provider":"email","providers":["email"]}',
            updated_at = now()
        where id = v_auth_id;

        insert into public.profiles (id, full_name, email, role)
        values (v_auth_id, trim(p_full_name), v_email, p_role)
        on conflict (id) do update
            set full_name = excluded.full_name,
                email = excluded.email,
                role = excluded.role;

        perform public.ensure_email_identity(v_auth_id);
        return v_auth_id::text;
    end if;

    -- ── Fresh account ───────────────────────────────────────────────────────
    insert into auth.users (
        id, aud, role, email,
        encrypted_password,
        email_confirmed_at,
        created_at, updated_at,
        raw_app_meta_data, raw_user_meta_data
    ) values (
        gen_random_uuid(),
        'authenticated',
        'authenticated',
        v_email,
        crypt(p_password, gen_salt('bf')),
        now(),
        now(), now(),
        '{"provider":"email","providers":["email"]}',
        '{}'
    )
    returning id into v_auth_id;

    insert into public.profiles (id, full_name, email, role)
    values (v_auth_id, trim(p_full_name), v_email, p_role)
    on conflict (id) do update
        set full_name = excluded.full_name,
            email = excluded.email,
            role = excluded.role;

    perform public.ensure_email_identity(v_auth_id);
    return v_auth_id::text;
end;
$$;

-- Only logged-in staff should be able to call this; the function itself
-- verifies the caller's role.
revoke execute on function public.create_staff_account(text, text, text, text) from anon;
grant execute on function public.create_staff_account(text, text, text, text) to authenticated;

-- ==============================================================================
-- OPTIONAL REPAIR — only needed if re-creating an email reports
-- "already registered" (auth user AND profile both exist but the stored hash
-- is broken). Replace the email and the new password, then run:
--
-- update auth.users
-- set encrypted_password = crypt('NewPassword123', gen_salt('bf')),
--     email_confirmed_at = coalesce(email_confirmed_at, now())
-- where email = 'employee@example.com';
--
-- select public.ensure_email_identity(id) from auth.users where email = 'employee@example.com';
-- ==============================================================================
