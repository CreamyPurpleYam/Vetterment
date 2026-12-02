-- ==============================================================================
-- VETterment: recreate the create_staff_account RPC (fixes staff login bug)
-- ==============================================================================
-- Problem: staff accounts created via Create Staff Account show the success
-- dialog but can never log in ("Invalid login credentials"). The old
-- function's body lives only in the cloud DB and was never verified. The
-- symptoms point to one of three defects inside it:
--   1. the auth.users row was never created (profile-only account), or
--   2. the password was stored unhashed (no password can ever match), or
--   3. the auth user was created but the profile row insert failed
--      (account exists, login impossible).
--
-- This script REPLACES the function with a verified version that:
--   * allows only head veterinarian / admin (legacy branch_manager included)
--   * validates the role against what the app can create
--   * stores the password as a real bcrypt hash (pgcrypto crypt + gen_salt)
--   * marks the auth user email-confirmed immediately (project setting
--     "Confirm email" is OFF / mailer_autoconfirm: true, verified 2026-11-26)
--   * self-heals accounts broken by the old function when the same email is
--     re-created through the app:
--       - profile exists but no auth user -> orphan profile removed, fresh
--         account created
--       - auth user exists but no profile -> password set to the new one,
--         profile created for the existing auth id
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- Afterwards, re-create the affected employee in the app (same email and
-- password), then log in as that employee.
-- ==============================================================================

-- pgcrypto provides crypt()/gen_salt(); Supabase installs extensions into the
-- "extensions" schema. No-op if already present.
create extension if not exists pgcrypto with schema extensions;

-- Drop every existing overload first so the app's rpc("create_staff_account",
-- { p_email, p_password, p_full_name, p_role }) call resolves to the new one.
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
        values (v_auth_id, trim(p_full_name), v_email, p_role);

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
    values (v_auth_id, trim(p_full_name), v_email, p_role);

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
-- ==============================================================================
