-- Hosted rollout draft. Apply only this change after approval.
begin;

create table public.pet_body_models (
  id uuid primary key default gen_random_uuid(),
  pet_id uuid not null references public.pets(id),
  object_path text not null unique,
  created_at timestamptz not null default now()
);

create table public.case_visualizations (
  case_id uuid primary key references public.cases(id),
  body_model_id uuid not null references public.pet_body_models(id)
);

alter table public.pet_body_models enable row level security;
alter table public.case_visualizations enable row level security;
revoke all on public.pet_body_models, public.case_visualizations from public, anon, authenticated;
grant select on public.pet_body_models, public.case_visualizations to authenticated;

create policy "Read linked case visualizations" on public.case_visualizations
  for select to authenticated using (
    (select public.get_my_role()) in ('vet', 'head_vet')
    or ((select public.get_my_role()) = 'pet_owner' and exists (
      select 1 from public.cases c join public.pets p on p.id = c.pet_id
      where c.id = case_visualizations.case_id and p.owner_id = (select auth.uid())
    ))
  );

create policy "Read reusable or linked body models" on public.pet_body_models
  for select to authenticated using (
    (select public.get_my_role()) in ('vet', 'head_vet')
    or ((select public.get_my_role()) = 'pet_owner' and exists (
      select 1 from public.case_visualizations v where v.body_model_id = pet_body_models.id
    ))
  );

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('patient-models', 'patient-models', false, 20971520, array['model/gltf-binary']);

create policy "Vets can upload immutable body models" on storage.objects
  for insert to authenticated with check (
    bucket_id = 'patient-models'
    and (select public.get_my_role()) in ('vet', 'head_vet')
    and name ~ '^[0-9a-f-]{36}/[0-9a-f]{64}[.]glb$'
    and exists (select 1 from public.pets p where p.id::text = (storage.foldername(name))[1])
  );

create policy "Read authorized body model files" on storage.objects
  for select to authenticated using (
    bucket_id = 'patient-models' and (
      (select public.get_my_role()) in ('vet', 'head_vet')
      or ((select public.get_my_role()) = 'pet_owner' and exists (
        select 1 from public.pet_body_models m where m.object_path = storage.objects.name
      ))
    )
  );

create function public.save_case_visualization(
  p_case_id uuid, p_object_path text default null, p_model_id uuid default null
) returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  target_pet uuid;
  chosen_model uuid;
begin
  if coalesce(public.get_my_role(), '') not in ('vet', 'head_vet') then
    raise exception 'Veterinarian access required';
  end if;
  if (p_object_path is null) = (p_model_id is null) then
    raise exception 'Supply one body model';
  end if;
  select c.pet_id into target_pet from public.cases c where c.id = p_case_id for update;
  if target_pet is null then
    raise exception 'Case not found';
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

commit;
