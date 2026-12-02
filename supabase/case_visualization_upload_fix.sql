alter policy "Vets can upload immutable body models" on storage.objects with check (
  bucket_id = 'patient-models'
  and (select public.get_my_role()) in ('vet', 'head_vet')
  and name ~ '^[0-9a-f-]{36}/[0-9a-f]{64}[.]glb$'
  and exists (
    select 1 from public.pets p
    where p.id::text = (storage.foldername(storage.objects.name))[1]
  )
);
