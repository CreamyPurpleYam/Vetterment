-- ==============================================================================
-- VETterment: interactive organs on the 3D patient model
-- ==============================================================================
-- Builds on 20261206030000_case_visualization_access_and_pins.sql (uses
-- public.assert_case_visualization_editor and public.get_my_role()).
--
-- The app draws simple, generic organs (heart, lungs, liver, stomach, kidneys,
-- intestines, bladder) inside the semi-transparent 3D body. Tapping an organ
-- opens a panel with two kinds of information:
--
--   1. organ_reference: ONE shared general description per organ, the same on
--      every case. Seeded below. Any active Veterinarian or Head Veterinarian
--      can edit it. Everyone who can view case models can read it (vets, head
--      vets, clinical staff, pet owners). Admin has no access.
--
--   2. case_organ_findings: per case, per organ part: whether the organ is
--      highlighted as affected, plus an optional case note. ONLY the vet who
--      claimed the case (Confinement/Surgery only, active account) can change
--      it, through save_case_organ_finding. Head vets who did not claim the
--      case, clinical staff and the pet's owner read it. Admin has no access.
--
-- organ_key values used by the app:
--   organ_reference:     heart, lungs, liver, stomach, kidneys, intestines, bladder
--   case_organ_findings: heart, lung_left, lung_right, liver, stomach,
--                        kidney_left, kidney_right, intestines, bladder
--
-- The visualization is a simplified illustration to help explain the vet's
-- findings. It is not a diagnosis.
--
-- Review before applying. Do not apply without approval.
-- ==============================================================================

begin;

-- ── 1. Shared organ descriptions ─────────────────────────────────────────────

create table public.organ_reference (
  organ_key text primary key check (organ_key ~ '^[a-z_]{1,40}$'),
  display_name text not null check (char_length(display_name) between 1 and 60),
  description text not null check (char_length(description) between 1 and 2000),
  updated_by uuid references public.profiles(id),
  updated_at timestamptz not null default now()
);

alter table public.organ_reference enable row level security;
revoke all on public.organ_reference from public, anon, authenticated;
grant select on public.organ_reference to authenticated;

create policy "Read organ reference" on public.organ_reference
  for select to authenticated using (
    (select public.get_my_role()) in ('vet', 'head_vet', 'clinical_staff', 'pet_owner')
  );

insert into public.organ_reference (organ_key, display_name, description) values
  ('heart', 'Heart',
   'The heart pumps blood through the body, carrying oxygen and nutrients to every organ. It sits in the chest between the lungs, slightly towards the left side.'),
  ('lungs', 'Lungs',
   'The two lungs fill most of the chest. They take in oxygen when your pet breathes in and remove carbon dioxide when it breathes out.'),
  ('liver', 'Liver',
   'The liver is a large organ just behind the diaphragm. It filters the blood, processes nutrients and medicines, stores energy and makes bile to help digest fat.'),
  ('stomach', 'Stomach',
   'The stomach holds food after eating and starts digesting it with acid and enzymes before passing it on to the intestines.'),
  ('kidneys', 'Kidneys',
   'The two kidneys sit near the spine, under the lower back. They filter waste from the blood, balance water and salts, and produce urine.'),
  ('intestines', 'Intestines',
   'The small and large intestines fill much of the belly. They absorb nutrients and water from food and carry waste out of the body.'),
  ('bladder', 'Urinary bladder',
   'The bladder sits at the back of the belly. It stores urine from the kidneys until your pet urinates.')
on conflict (organ_key) do nothing;

-- Any active vet or head vet edits a shared description.
create function public.save_organ_reference(p_organ_key text, p_description text)
returns text
language plpgsql security definer set search_path = ''
as $$
declare
  clean_description text := btrim(coalesce(p_description, ''));
  saved_key text;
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
  if char_length(clean_description) not between 1 and 2000 then
    raise exception 'Description must be 1 to 2000 characters';
  end if;
  update public.organ_reference
    set description = clean_description, updated_by = (select auth.uid()), updated_at = now()
    where organ_key = p_organ_key
    returning organ_key into saved_key;
  if saved_key is null then
    raise exception 'Unknown organ';
  end if;
  return saved_key;
end;
$$;

revoke execute on function public.save_organ_reference(text, text) from public, anon, authenticated;
grant execute on function public.save_organ_reference(text, text) to authenticated;

-- ── 2. Per-case organ findings ───────────────────────────────────────────────

create table public.case_organ_findings (
  id uuid primary key default gen_random_uuid(),
  case_id uuid not null references public.cases(id),
  organ_key text not null check (organ_key in (
    'heart', 'lung_left', 'lung_right', 'liver', 'stomach',
    'kidney_left', 'kidney_right', 'intestines', 'bladder'
  )),
  highlighted boolean not null default false,
  notes text check (notes is null or char_length(notes) <= 1000),
  updated_by uuid not null references public.profiles(id),
  updated_at timestamptz not null default now(),
  unique (case_id, organ_key)
);

alter table public.case_organ_findings enable row level security;
revoke all on public.case_organ_findings from public, anon, authenticated;
grant select on public.case_organ_findings to authenticated;

-- Same readers as case_model_pins.
create policy "Read organ findings on visible cases" on public.case_organ_findings
  for select to authenticated using (
    (select public.get_my_role()) in ('vet', 'head_vet', 'clinical_staff')
    or ((select public.get_my_role()) = 'pet_owner' and exists (
      select 1 from public.cases c join public.pets p on p.id = c.pet_id
      where c.id = case_organ_findings.case_id and p.owner_id = (select auth.uid())
    ))
  );

-- Highlight/unhighlight an organ and set its case note (claiming vet only).
create function public.save_case_organ_finding(
  p_case_id uuid, p_organ_key text, p_highlighted boolean, p_notes text default null
) returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  clean_notes text := nullif(btrim(coalesce(p_notes, '')), '');
  saved_id uuid;
begin
  perform public.assert_case_visualization_editor(p_case_id);
  if p_organ_key is null or p_organ_key not in (
    'heart', 'lung_left', 'lung_right', 'liver', 'stomach',
    'kidney_left', 'kidney_right', 'intestines', 'bladder'
  ) then
    raise exception 'Unknown organ';
  end if;
  if clean_notes is not null and char_length(clean_notes) > 1000 then
    raise exception 'Case note must be at most 1000 characters';
  end if;
  insert into public.case_organ_findings (case_id, organ_key, highlighted, notes, updated_by)
  values (p_case_id, p_organ_key, coalesce(p_highlighted, false), clean_notes, (select auth.uid()))
  on conflict (case_id, organ_key) do update
    set highlighted = excluded.highlighted, notes = excluded.notes,
        updated_by = excluded.updated_by, updated_at = now()
  returning id into saved_id;
  return saved_id;
end;
$$;

revoke execute on function public.save_case_organ_finding(uuid, text, boolean, text) from public, anon, authenticated;
grant execute on function public.save_case_organ_finding(uuid, text, boolean, text) to authenticated;

commit;
