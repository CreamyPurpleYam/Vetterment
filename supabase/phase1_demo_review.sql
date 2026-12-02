-- Approval draft for the current hosted project. Do not replay the November 26 drafts.
begin;

alter table public.profiles add column deactivated_at timestamptz;
alter table public.profiles alter column role set default 'pet_owner';
update public.profiles set role = 'vet' where role = 'veterinarian ';
update public.profiles set role = 'clinical_staff' where role in ('nurse', 'assistant_vet');
update public.profiles set role = 'head_vet' where role = 'branch_manager';
alter table public.profiles add constraint profiles_official_role_check
  check (role in ('admin', 'head_vet', 'vet', 'clinical_staff', 'pet_owner'));

drop policy "Head vet can insert staff profiles" on public.profiles;
drop policy "Head vet can update staff profiles" on public.profiles;
drop policy "Head vet can delete staff profiles" on public.profiles;
drop policy "Users can insert their own profile" on public.profiles;
drop policy "Users can update own profile" on public.profiles;
drop policy "Users can update their own profile" on public.profiles;
revoke insert, update, delete, truncate on public.profiles from public, anon, authenticated;
grant insert (id, full_name, email, role), update (full_name) on public.profiles to authenticated;
create policy "Owners can create their own profile" on public.profiles
  for insert to authenticated with check (id = auth.uid() and role = 'pet_owner');
create policy "Users can update their own name" on public.profiles
  for update to authenticated using (id = auth.uid() and deactivated_at is null)
  with check (id = auth.uid() and deactivated_at is null);

create or replace function public.get_my_role()
returns text language sql stable security definer set search_path = ''
as $$
  select role from public.profiles where id = auth.uid() and deactivated_at is null;
$$;

create or replace function public.is_staff(user_id uuid)
returns boolean language sql stable security definer set search_path = ''
as $$
  select user_id = auth.uid() and coalesce(
    public.get_my_role() in ('head_vet', 'vet', 'clinical_staff'), false);
$$;

alter policy "Head vet can manage vet schedules" on public.vet_schedules
  using (public.get_my_role() = 'head_vet')
  with check (public.get_my_role() = 'head_vet');

drop policy "Staff can create appointments" on public.appointments;
drop policy "Staff can create cases" on public.cases;
drop policy "Staff can view case progress" on public.case_progress;
drop policy "Staff can view pet owner profiles" on public.profiles;
drop policy "Staff can insert medications" on public.medications;
drop policy "Staff can update medications" on public.medications;
alter policy "Staff can manage medications" on public.medications to authenticated
  using (public.get_my_role() in ('head_vet', 'vet'))
  with check (public.get_my_role() in ('head_vet', 'vet'));

drop policy "Owners can request appointments" on public.appointments;
alter policy "Owners can create own appointments" on public.appointments
  with check (owner_id = auth.uid() and public.get_my_role() = 'pet_owner');
alter policy "Owners can cancel own appointments" on public.appointments
  using (owner_id = auth.uid() and public.get_my_role() = 'pet_owner'
    and status in ('PENDING', 'CONFIRMED', 'RESCHEDULED'))
  with check (owner_id = auth.uid() and public.get_my_role() = 'pet_owner'
    and status = 'CANCELLED');
alter policy "Owners can create own pets" on public.pets
  with check (owner_id = auth.uid() and public.get_my_role() = 'pet_owner');
alter policy "Owners can update own pets" on public.pets
  using (owner_id = auth.uid() and public.get_my_role() = 'pet_owner')
  with check (owner_id = auth.uid() and public.get_my_role() = 'pet_owner');

alter policy "Users can view staff profiles" on public.profiles
  using (public.get_my_role() is not null
    and role in ('head_vet', 'vet', 'clinical_staff', 'admin'));
alter view public.patient_list set (security_invoker = true);
alter view public.appointments_with_payment set (security_invoker = true);

revoke execute on function public.ensure_email_identity(uuid),
  public.is_head_vet_or_admin(uuid) from public, anon, authenticated, service_role;
revoke execute on function public.get_my_role(), public.is_staff(uuid),
  public.is_pet_owner(uuid) from public, anon;

-- Temporary demo provisioning. Uses the hosted schema verified in the audit.
-- New accounts only. Recovery never resets an existing account's password.
create or replace function public.create_staff_account(
  p_email text, p_password text, p_full_name text, p_role text
) returns text language plpgsql security definer set search_path = ''
as $$
declare
  new_id uuid := gen_random_uuid();
  email_address text := lower(trim(p_email));
begin
  if public.get_my_role() is distinct from 'admin' then
    raise exception 'Admin access required';
  end if;
  if p_role is null or p_role not in ('head_vet', 'vet', 'clinical_staff') then
    raise exception 'Invalid role';
  end if;
  if coalesce(email_address, '') !~ '^[^[:space:]@]+@[^[:space:]@]+[.][^[:space:]@]+$'
     or coalesce(trim(p_full_name), '') = ''
     or coalesce(length(p_password), 0) < 8 or octet_length(p_password) > 72 then
    raise exception 'Invalid name, email, or password';
  end if;
  if exists (select 1 from auth.users where lower(email) = email_address)
     or exists (select 1 from public.profiles where lower(email) = email_address) then
    raise exception 'Email already registered';
  end if;

  insert into auth.users (
    instance_id, id, aud, role, email, encrypted_password,
    email_confirmed_at, created_at, updated_at, raw_app_meta_data, raw_user_meta_data,
    confirmation_token, recovery_token, email_change_token_new, email_change
  ) values (
    '00000000-0000-0000-0000-000000000000', new_id, 'authenticated', 'authenticated',
    email_address, extensions.crypt(p_password, extensions.gen_salt('bf')),
    now(), now(), now(), '{"provider":"email","providers":["email"]}', '{}',
    '', '', '', ''
  );
  insert into auth.identities (user_id, provider_id, provider, identity_data, created_at, updated_at)
  values (new_id, new_id::text, 'email',
    jsonb_build_object('sub', new_id::text, 'email', email_address, 'email_verified', true),
    now(), now());
  insert into public.profiles (id, full_name, email, role)
  values (new_id, trim(p_full_name), email_address, p_role);
  return new_id::text;
exception when unique_violation then
  raise exception 'Email already registered';
end;
$$;

create function public.edit_staff_account(p_id uuid, p_full_name text, p_role text)
returns boolean language plpgsql security definer set search_path = ''
as $$
begin
  if public.get_my_role() is distinct from 'admin' then
    raise exception 'Admin access required';
  end if;
  if p_role is null or p_role not in ('head_vet', 'vet', 'clinical_staff')
     or coalesce(trim(p_full_name), '') = '' then
    raise exception 'Invalid name or role';
  end if;
  update public.profiles set full_name = trim(p_full_name), role = p_role
  where id = p_id and role in ('head_vet', 'vet', 'clinical_staff') and deactivated_at is null;
  return found;
end;
$$;

create function public.deactivate_staff_account(p_id uuid)
returns boolean language plpgsql security definer set search_path = ''
as $$
begin
  if public.get_my_role() is distinct from 'admin' then
    raise exception 'Admin access required';
  end if;
  update public.profiles set deactivated_at = coalesce(deactivated_at, now())
  where id = p_id and role in ('head_vet', 'vet', 'clinical_staff');
  if not found then return false; end if;
  update auth.users set banned_until = greatest(banned_until, now() + interval '100 years')
  where id = p_id;
  return true;
end;
$$;

revoke execute on function public.create_staff_account(text, text, text, text),
  public.edit_staff_account(uuid, text, text), public.deactivate_staff_account(uuid)
  from public, anon, authenticated;
grant execute on function public.create_staff_account(text, text, text, text),
  public.edit_staff_account(uuid, text, text), public.deactivate_staff_account(uuid)
  to authenticated;

-- Repair only the known shape of the broken employee accounts. Keep the existing
-- password, Auth UUID, profile, references, and Auth confirmation timestamp.
with repaired as (
  update auth.users u
  set instance_id = '00000000-0000-0000-0000-000000000000',
      confirmation_token = coalesce(u.confirmation_token, ''),
      recovery_token = coalesce(u.recovery_token, ''),
      email_change_token_new = coalesce(u.email_change_token_new, ''),
      email_change = coalesce(u.email_change, ''),
      updated_at = now()
  from public.profiles p
  where p.id = u.id and lower(p.email) = lower(u.email)
    and p.role in ('head_vet', 'vet', 'clinical_staff')
    and u.instance_id is null and u.last_sign_in_at is null
    and u.email_confirmed_at is not null and coalesce(u.encrypted_password, '') <> ''
    and not exists (select 1 from auth.identities i where i.user_id = u.id)
  returning u.id, u.email
)
insert into auth.identities (user_id, provider_id, provider, identity_data, created_at, updated_at)
select id, id::text, 'email',
       jsonb_build_object('sub', id::text, 'email', email, 'email_verified', true),
       now(), now()
from repaired;

commit;

-- After approval, create and verify a dedicated Auth email user in the Dashboard.
-- Run this separately with the verified UUID. Do not promote an existing clinic user.
-- insert into public.profiles (id, full_name, email, role)
-- select id, 'Clinic Administrator', email, 'admin'
-- from auth.users u where id = '<verified-admin-auth-uuid>'::uuid
--   and email_confirmed_at is not null
--   and exists (select 1 from auth.identities i where i.user_id = u.id and i.provider = 'email')
-- returning id, role;

-- Read-only verification after rollout. Expected results are false and zero.
-- select has_column_privilege('authenticated', 'public.profiles', 'role', 'UPDATE');
-- select has_function_privilege('anon', 'public.create_staff_account(text,text,text,text)', 'EXECUTE');
-- select count(*) from public.profiles p join auth.users u on u.id = p.id
-- where p.role in ('head_vet', 'vet', 'clinical_staff')
--   and not exists (select 1 from auth.identities i where i.user_id = u.id and i.provider = 'email');
