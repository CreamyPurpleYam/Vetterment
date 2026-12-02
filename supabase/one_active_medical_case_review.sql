-- Apply only after approval. Existing active cases and their links stay intact.
begin;

create function public.enforce_one_active_medical_case()
returns trigger
language plpgsql volatile security definer set search_path = ''
as $$
begin
  if new.current_status in ('COMPLETED', 'CANCELLED')
      or (new.current_status = 'DISCHARGED' and new.actual_discharge_date is not null) then
    return null;
  end if;

  -- Allow ongoing work on existing cases, including legacy conflicts.
  if tg_op = 'UPDATE' then
    if old.pet_id = new.pet_id
        and old.current_status not in ('COMPLETED', 'CANCELLED')
        and (old.current_status <> 'DISCHARGED' or old.actual_discharge_date is null) then
      return null;
    end if;
  end if;

  -- The lookup after acquiring the lock must see a fresh snapshot.
  if pg_catalog.current_setting('transaction_isolation') not in ('read committed', 'read uncommitted') then
    raise exception using errcode = '40001',
        message = 'Active case creation requires a read committed transaction.';
  end if;
  perform pg_catalog.pg_advisory_xact_lock(
      pg_catalog.hashtextextended('vetterment:active-case:' || new.pet_id::text, 0));
  if exists (
    select 1 from public.cases c
    where c.pet_id = new.pet_id and c.id <> new.id
      and c.current_status not in ('COMPLETED', 'CANCELLED')
      and (c.current_status <> 'DISCHARGED' or c.actual_discharge_date is null)
  ) then
    raise exception using errcode = '23505',
        message = 'Patient already has an active medical case.',
        constraint = 'one_active_medical_case_per_patient';
  end if;
  return null;
end;
$$;

revoke all on function public.enforce_one_active_medical_case() from public, anon, authenticated;

create trigger one_active_medical_case_per_patient
  after insert or update of pet_id, current_status, actual_discharge_date on public.cases
  for each row execute function public.enforce_one_active_medical_case();

commit;
