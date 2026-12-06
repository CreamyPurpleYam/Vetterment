-- ==============================================================================
-- VETterment: 3D case visualization access rules and model pins
-- ==============================================================================
-- Builds on the hosted 3D rollout (supabase/case_visualization_review.sql,
-- case_visualization_generation_review.sql, case_visualization_thumbnails.sql,
-- case_visualization_upload_fix.sql), which is already live.
--
-- WHO CAN DO WHAT
--   - Veterinarian / Head Veterinarian: view every model. Only the vet who
--     CLAIMED the case (cases.assigned_vet_id) can add or change the case's
--     model and its pins, and only on Confinement and Surgery cases, and only
--     while their account is not deactivated. Head vets follow the same rule:
--     the app has no head-vet override for case editing.
--   - Clinical Staff: view-only. They see models that are linked to a case
--     (and the pins on them), never unapplied generated versions.
--   - Pet Owner: view-only, for cases of their own pets (unchanged).
--
-- PINS
--   case_model_pins: a vet taps a point on the 3D model and attaches a label,
--   a colour and an optional note. x/y/z are in the model file's own
--   coordinates, so a pin stays on the same spot however the model is turned.
--   Each pin belongs to the body model it was placed on: when the case's
--   model is replaced, the old pins stay in the table but the app only
--   shows pins for the model currently linked to the case.
--   All writes go through save_case_model_pin / delete_case_model_pin.
--
-- Review before applying. Do not apply without approval.
-- ==============================================================================

begin;

-- ── 1. Read access: add Clinical Staff ───────────────────────────────────────
-- Supersedes supabase/case_visualization_clinical_staff_view.sql, whose separate
-- policies let staff read every model (including unapplied versions). If that
-- file was applied, its policies are removed here; if not, do not apply it.
drop policy if exists "Clinical staff read case visualizations" on public.case_visualizations;
drop policy if exists "Clinical staff read body models" on public.pet_body_models;
drop policy if exists "Clinical staff read body model files" on storage.objects;

alter policy "Read linked case visualizations" on public.case_visualizations using (
  (select public.get_my_role()) in ('vet', 'head_vet', 'clinical_staff')
  or ((select public.get_my_role()) = 'pet_owner' and exists (
    select 1 from public.cases c join public.pets p on p.id = c.pet_id
    where c.id = case_visualizations.case_id and p.owner_id = (select auth.uid())
  ))
);

-- Owners and staff only see models that are linked to a case they can read
-- (the subquery is itself filtered by the case_visualizations policy above).
alter policy "Read reusable or linked body models" on public.pet_body_models using (
  (select public.get_my_role()) in ('vet', 'head_vet')
  or ((select public.get_my_role()) in ('pet_owner', 'clinical_staff') and exists (
    select 1 from public.case_visualizations v where v.body_model_id = pet_body_models.id
  ))
);

alter policy "Read authorized body model files" on storage.objects using (
  bucket_id = 'patient-models' and (
    (select public.get_my_role()) in ('vet', 'head_vet')
    or ((select public.get_my_role()) in ('pet_owner', 'clinical_staff') and exists (
      select 1 from public.pet_body_models m
      where m.object_path = storage.objects.name
        or left(m.object_path, -4) || '.png' = storage.objects.name
    ))
  )
);

-- ── 2. Who may edit a case's model and pins ──────────────────────────────────
-- Raises a readable error, or returns the case's pet id. Locks the case row.

create or replace function public.assert_case_visualization_editor(p_case_id uuid)
returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  target_pet uuid;
  target_type text;
  target_vet uuid;
begin
  if coalesce(public.get_my_role(), '') not in ('vet', 'head_vet') then
    raise exception 'Veterinarian access required';
  end if;
  if exists (
    select 1 from public.profiles p
    where p.id = (select auth.uid()) and p.deactivated_at is not null
  ) then
    raise exception 'This account is deactivated';
  end if;
  select c.pet_id, c.case_type, c.assigned_vet_id
    into target_pet, target_type, target_vet
    from public.cases c where c.id = p_case_id for update;
  if target_pet is null then
    raise exception 'Case not found';
  end if;
  if upper(coalesce(target_type, '')) not in ('CONFINEMENT', 'SURGERY') then
    raise exception '3D models are only available for Confinement and Surgery cases';
  end if;
  if target_vet is distinct from (select auth.uid()) then
    raise exception 'Only the veterinarian who claimed this case can change its 3D model';
  end if;
  return target_pet;
end;
$$;

-- Internal helper: only the security definer functions below call it.
revoke execute on function public.assert_case_visualization_editor(uuid) from public, anon, authenticated;

-- ── 3. Link a model to a case (same signature as before) ─────────────────────

create or replace function public.save_case_visualization(
  p_case_id uuid, p_object_path text default null, p_model_id uuid default null
) returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  target_pet uuid;
  chosen_model uuid;
begin
  target_pet := public.assert_case_visualization_editor(p_case_id);
  if (p_object_path is null) = (p_model_id is null) then
    raise exception 'Supply one body model';
  end if;

  if p_model_id is not null then
    select m.id into chosen_model from public.pet_body_models m
    where m.id = p_model_id and m.pet_id = target_pet and exists (
      select 1 from storage.objects o where o.bucket_id = 'patient-models' and o.name = m.object_path
    );
  else
    if p_object_path !~ ('^' || target_pet::text || '/[0-9a-f]{64}[.]glb$')
      or not exists (
        select 1 from storage.objects o where o.bucket_id = 'patient-models' and o.name = p_object_path
      ) then
      raise exception 'Model file is missing or belongs to another pet';
    end if;
    insert into public.pet_body_models (pet_id, object_path) values (target_pet, p_object_path)
    on conflict (object_path) do nothing;
    select m.id into chosen_model from public.pet_body_models m
    where m.object_path = p_object_path and m.pet_id = target_pet;
  end if;
  if chosen_model is null then
    raise exception 'Model unavailable for this pet';
  end if;
  insert into public.case_visualizations (case_id, body_model_id) values (p_case_id, chosen_model)
  on conflict (case_id) do update set body_model_id = excluded.body_model_id;
  return chosen_model;
end;
$$;

revoke execute on function public.save_case_visualization(uuid, text, uuid) from public, anon, authenticated;
grant execute on function public.save_case_visualization(uuid, text, uuid) to authenticated;

-- ── 4. Register a generated model (laptop worker) ────────────────────────────
-- Same rules as above, so paid generation is refused early for a vet who
-- cannot edit the case. The worker's start-up probe (null path) still gets
-- 'Model file is missing or belongs to another pet' on an editable case.

create or replace function public.register_patient_body_model(p_case_id uuid, p_object_path text)
returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  target_pet uuid;
  model_id uuid;
begin
  target_pet := public.assert_case_visualization_editor(p_case_id);
  if p_object_path is null or
      p_object_path !~ ('^' || target_pet::text || '/[0-9a-f]{64}[.]glb$') or
      not exists (
        select 1 from storage.objects o
        where o.bucket_id = 'patient-models' and o.name = p_object_path
      ) then
    raise exception 'Model file is missing or belongs to another pet';
  end if;
  insert into public.pet_body_models (pet_id, object_path)
    values (target_pet, p_object_path) on conflict (object_path) do nothing;
  select m.id into strict model_id from public.pet_body_models m
    where m.object_path = p_object_path and m.pet_id = target_pet;
  return model_id;
end;
$$;

revoke execute on function public.register_patient_body_model(uuid, text) from public, anon, authenticated;
grant execute on function public.register_patient_body_model(uuid, text) to authenticated;

-- ── 5. Pins on the 3D model ──────────────────────────────────────────────────

create table public.case_model_pins (
  id uuid primary key default gen_random_uuid(),
  case_id uuid not null references public.cases(id),
  body_model_id uuid not null references public.pet_body_models(id),
  x double precision not null,
  y double precision not null,
  z double precision not null,
  label text not null check (char_length(label) between 1 and 60),
  color text not null check (color ~ '^#[0-9A-F]{6}$'),
  note text check (note is null or char_length(note) <= 500),
  created_by uuid not null references public.profiles(id),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create index case_model_pins_case_model_idx on public.case_model_pins (case_id, body_model_id);

alter table public.case_model_pins enable row level security;
revoke all on public.case_model_pins from public, anon, authenticated;
grant select on public.case_model_pins to authenticated;

create policy "Read pins on visible case models" on public.case_model_pins
  for select to authenticated using (
    (select public.get_my_role()) in ('vet', 'head_vet', 'clinical_staff')
    or ((select public.get_my_role()) = 'pet_owner' and exists (
      select 1 from public.cases c join public.pets p on p.id = c.pet_id
      where c.id = case_model_pins.case_id and p.owner_id = (select auth.uid())
    ))
  );

-- Add a pin (p_pin_id null) or edit one, on the model currently linked to the case.
create function public.save_case_model_pin(
  p_case_id uuid,
  p_x double precision, p_y double precision, p_z double precision,
  p_label text, p_color text, p_note text default null, p_pin_id uuid default null
) returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  current_model uuid;
  clean_label text := btrim(coalesce(p_label, ''));
  clean_note text := nullif(btrim(coalesce(p_note, '')), '');
  saved_id uuid;
begin
  perform public.assert_case_visualization_editor(p_case_id);
  select v.body_model_id into current_model
    from public.case_visualizations v where v.case_id = p_case_id;
  if current_model is null then
    raise exception 'Add a 3D model to this case first';
  end if;
  -- NaN compares greater than every number in Postgres, so this also rejects it.
  if not (abs(p_x) < 1e6 and abs(p_y) < 1e6 and abs(p_z) < 1e6) then
    raise exception 'Invalid pin position';
  end if;
  if char_length(clean_label) not between 1 and 60 then
    raise exception 'Pin label must be 1 to 60 characters';
  end if;

  if p_pin_id is null then
    insert into public.case_model_pins (case_id, body_model_id, x, y, z, label, color, note, created_by)
    values (p_case_id, current_model, p_x, p_y, p_z, clean_label, upper(p_color), clean_note, (select auth.uid()))
    returning id into saved_id;
  else
    update public.case_model_pins
      set x = p_x, y = p_y, z = p_z, label = clean_label, color = upper(p_color),
          note = clean_note, updated_at = now()
      where id = p_pin_id and case_id = p_case_id and body_model_id = current_model
      returning id into saved_id;
    if saved_id is null then
      raise exception 'Pin not found on this case''s current model';
    end if;
  end if;
  return saved_id;
end;
$$;

revoke execute on function public.save_case_model_pin(uuid, double precision, double precision, double precision, text, text, text, uuid) from public, anon, authenticated;
grant execute on function public.save_case_model_pin(uuid, double precision, double precision, double precision, text, text, text, uuid) to authenticated;

create function public.delete_case_model_pin(p_pin_id uuid)
returns boolean
language plpgsql security definer set search_path = ''
as $$
declare
  target_case uuid;
begin
  select p.case_id into target_case from public.case_model_pins p where p.id = p_pin_id;
  if target_case is null then
    raise exception 'Pin not found';
  end if;
  perform public.assert_case_visualization_editor(target_case);
  delete from public.case_model_pins where id = p_pin_id;
  return true;
end;
$$;

revoke execute on function public.delete_case_model_pin(uuid) from public, anon, authenticated;
grant execute on function public.delete_case_model_pin(uuid) to authenticated;

commit;
