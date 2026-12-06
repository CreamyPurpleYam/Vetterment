-- SUPERSEDED by supabase/migrations/20261206030000_case_visualization_access_and_pins.sql
-- (staff see only case-linked models there). Do not apply this file.
--
-- Clinical Staff: view-only access to 3D patient models.
-- Run once in the Supabase SQL editor after the other case_visualization_*.sql files.
--
-- Adds SELECT policies only. Creating, replacing and applying models stays
-- limited to Vet and Head Vet: the upload policies, save_case_visualization and
-- register_patient_body_model are unchanged, and Clinical Staff get no INSERT,
-- UPDATE or DELETE rights. Policies are permissive, so these are OR-ed with the
-- existing vet and pet-owner read policies.
begin;

drop policy if exists "Clinical staff read case visualizations" on public.case_visualizations;
create policy "Clinical staff read case visualizations" on public.case_visualizations
  for select to authenticated using (
    (select public.get_my_role()) = 'clinical_staff'
  );

drop policy if exists "Clinical staff read body models" on public.pet_body_models;
create policy "Clinical staff read body models" on public.pet_body_models
  for select to authenticated using (
    (select public.get_my_role()) = 'clinical_staff'
  );

-- Model files (.glb) and their preview images (.png) in the private bucket.
drop policy if exists "Clinical staff read body model files" on storage.objects;
create policy "Clinical staff read body model files" on storage.objects
  for select to authenticated using (
    bucket_id = 'patient-models'
    and (select public.get_my_role()) = 'clinical_staff'
  );

commit;
