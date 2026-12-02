-- Review and approve before applying. Depends on the existing private
-- patient-models bucket, model tables and save_case_visualization RPC.
begin;

update storage.buckets
set allowed_mime_types = array['model/gltf-binary', 'image/png']
where id = 'patient-models' and not public;

drop policy if exists "Vets can upload body model thumbnails" on storage.objects;
create policy "Vets can upload body model thumbnails" on storage.objects
  for insert to authenticated with check (
    bucket_id = 'patient-models'
    and (select public.get_my_role()) in ('vet', 'head_vet')
    and exists (
      select 1 from public.pet_body_models m
      where left(m.object_path, -4) || '.png' = storage.objects.name
    )
  );

alter policy "Read authorized body model files" on storage.objects using (
  bucket_id = 'patient-models' and (
    (select public.get_my_role()) in ('vet', 'head_vet')
    or ((select public.get_my_role()) = 'pet_owner' and exists (
      select 1 from public.pet_body_models m
      where m.object_path = storage.objects.name
        or left(m.object_path, -4) || '.png' = storage.objects.name
    ))
  )
);

-- Register a version for veterinary review without publishing it to a case.
create function public.register_patient_body_model(p_case_id uuid, p_object_path text)
returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  target_pet uuid;
  model_id uuid;
begin
  if coalesce(public.get_my_role(), '') not in ('vet', 'head_vet') then
    raise exception 'Veterinarian access required';
  end if;
  select c.pet_id into target_pet from public.cases c where c.id = p_case_id;
  if target_pet is null or p_object_path is null or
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

commit;
