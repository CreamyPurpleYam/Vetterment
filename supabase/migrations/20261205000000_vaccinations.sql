-- ==============================================================================
-- VETterment: vaccinations table (vaccination cards + reminders)
-- ==============================================================================
-- One row = one vaccine dose given to one pet.
--
-- WHO CAN DO WHAT
--   - Veterinarian / Head Veterinarian: record (insert) and edit (update) doses.
--   - Clinical Staff / Admin: view only.
--   - Pet Owner: view doses of their own pets only.
--   - Nobody deletes doses from the app; wrong entries are corrected by editing,
--     so the vaccination history stays complete.
--
-- next_due_date is filled in by the app from a standard interval
-- (VaccineSchedule.kt) and may be changed by the vet before saving. It is NULL
-- for a final dose with no booster.
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- Safe to run more than once.
-- ==============================================================================

BEGIN;

-- ------------------------------------------------------------------------------
-- 1. Helper: is the user a veterinarian-level role? (vet, head vet, legacy
--    branch_manager) — mirrors Roles.isVetLevel() in the app.
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.is_vet_level(user_id uuid)
RETURNS boolean
LANGUAGE sql
SECURITY DEFINER
STABLE
SET search_path = public
AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.profiles
    WHERE id = user_id
      AND role IN ('vet', 'head_vet', 'branch_manager')
  );
$$;

-- ------------------------------------------------------------------------------
-- 2. Table
-- ------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.vaccinations (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  pet_id           uuid NOT NULL REFERENCES public.pets(id) ON DELETE CASCADE,
  vaccine_name     text NOT NULL CHECK (length(trim(vaccine_name)) > 0),
  dose_number      integer NOT NULL DEFAULT 1 CHECK (dose_number >= 1),
  date_given       date NOT NULL DEFAULT current_date,
  next_due_date    date,
  batch_number     text,
  manufacturer     text,
  administered_by  uuid REFERENCES public.profiles(id) ON DELETE SET NULL,
  notes            text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT vaccinations_due_after_given
    CHECK (next_due_date IS NULL OR next_due_date > date_given)
);

CREATE INDEX IF NOT EXISTS vaccinations_pet_id_idx
  ON public.vaccinations (pet_id, date_given DESC);

CREATE OR REPLACE FUNCTION public.set_vaccinations_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS vaccinations_set_updated_at ON public.vaccinations;
CREATE TRIGGER vaccinations_set_updated_at
BEFORE UPDATE ON public.vaccinations
FOR EACH ROW EXECUTE FUNCTION public.set_vaccinations_updated_at();

-- ------------------------------------------------------------------------------
-- 3. Row-level security
-- ------------------------------------------------------------------------------
ALTER TABLE public.vaccinations ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Staff can view vaccinations" ON public.vaccinations;
DROP POLICY IF EXISTS "Owners can view vaccinations of their pets" ON public.vaccinations;
DROP POLICY IF EXISTS "Vets can record vaccinations" ON public.vaccinations;
DROP POLICY IF EXISTS "Vets can edit vaccinations" ON public.vaccinations;

CREATE POLICY "Staff can view vaccinations"
ON public.vaccinations FOR SELECT
TO authenticated
USING (public.is_staff(auth.uid()));

CREATE POLICY "Owners can view vaccinations of their pets"
ON public.vaccinations FOR SELECT
TO authenticated
USING (
  EXISTS (
    SELECT 1 FROM public.pets
    WHERE pets.id = vaccinations.pet_id
      AND pets.owner_id::text = auth.uid()::text
  )
);

-- The recording vet is always the signed-in user.
CREATE POLICY "Vets can record vaccinations"
ON public.vaccinations FOR INSERT
TO authenticated
WITH CHECK (
  public.is_vet_level(auth.uid())
  AND administered_by = auth.uid()
);

CREATE POLICY "Vets can edit vaccinations"
ON public.vaccinations FOR UPDATE
TO authenticated
USING (public.is_vet_level(auth.uid()))
WITH CHECK (public.is_vet_level(auth.uid()));

-- No DELETE policy on purpose: doses are corrected, never removed.

COMMIT;

-- Verify afterwards:
-- select policyname, cmd from pg_policies where tablename = 'vaccinations';
-- select column_name, data_type from information_schema.columns where table_name = 'vaccinations';
