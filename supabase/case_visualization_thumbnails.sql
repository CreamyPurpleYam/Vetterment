begin;

update storage.buckets
set allowed_mime_types = array['model/gltf-binary', 'image/png']
where id = 'patient-models' and not public;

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

commit;
