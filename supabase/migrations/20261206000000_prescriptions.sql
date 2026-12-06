-- ==============================================================================
-- VETterment: prescriptions table (replaces the old per-case "medications" list)
-- ==============================================================================
-- One row = one medicine prescribed to one pet.
--
--   medicine_name   typed freely by the vet
--   dose            e.g. "250 mg", "1 tablet", "0.5 ml"
--   frequency       e.g. "Twice daily", "As needed"
--   dose_times      the times of day the owner gives it ("08:00", "20:00");
--                   empty for "As needed". The app's in-app reminders use these.
--   duration_days   number of days to give it; NULL = until the vet stops it
--   start_date      first day
--   end_date        computed: start_date + duration_days - 1 (NULL if ongoing)
--   instructions    e.g. "Give with food"
--   case_id         the medical case it was prescribed under (optional:
--                   consultations / follow-ups prescribe from the pet profile)
--   is_active       false once the vet stops (discontinues) it
--
-- WHO CAN DO WHAT
--   - Veterinarian / Head Veterinarian: prescribe (insert), edit and stop (update).
--   - Clinical Staff / Admin: view only.
--   - Pet Owner: view prescriptions of their own pets only.
--   - Nobody deletes prescriptions from the app; they are stopped instead,
--     so the pet's prescription history stays complete.
--
-- The old public.medications table is NOT dropped. Step 4 copies its rows
-- into prescriptions once (skipped if already copied). The app no longer
-- reads or writes medications.
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- Safe to run more than once.
-- ==============================================================================

BEGIN;

-- ------------------------------------------------------------------------------
-- 1. Helper: is the user a veterinarian-level role? (same as the vaccinations
--    migration; repeated here so this file also works on its own)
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
CREATE TABLE IF NOT EXISTS public.prescriptions (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  pet_id          uuid NOT NULL REFERENCES public.pets(id) ON DELETE CASCADE,
  case_id         uuid REFERENCES public.cases(id) ON DELETE SET NULL,
  medicine_name   text NOT NULL CHECK (length(trim(medicine_name)) > 0),
  dose            text NOT NULL CHECK (length(trim(dose)) > 0),
  frequency       text NOT NULL CHECK (length(trim(frequency)) > 0),
  dose_times      text[] NOT NULL DEFAULT '{}',
  duration_days   integer CHECK (duration_days IS NULL OR duration_days BETWEEN 1 AND 365),
  start_date      date NOT NULL DEFAULT current_date,
  end_date        date GENERATED ALWAYS AS (start_date + (duration_days - 1)) STORED,
  instructions    text,
  prescribed_by   uuid REFERENCES public.profiles(id) ON DELETE SET NULL,
  is_active       boolean NOT NULL DEFAULT true,
  stopped_at      timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now(),
  -- Copied from public.medications (step 4); NULL for new prescriptions.
  legacy_medication_id uuid UNIQUE
);

CREATE INDEX IF NOT EXISTS prescriptions_pet_id_idx
  ON public.prescriptions (pet_id, start_date DESC);
CREATE INDEX IF NOT EXISTS prescriptions_case_id_idx
  ON public.prescriptions (case_id);

CREATE OR REPLACE FUNCTION public.set_prescriptions_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  NEW.updated_at = now();
  IF NEW.is_active = false AND OLD.is_active = true THEN
    NEW.stopped_at = now();
  ELSIF NEW.is_active = true THEN
    NEW.stopped_at = NULL;
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS prescriptions_set_updated_at ON public.prescriptions;
CREATE TRIGGER prescriptions_set_updated_at
BEFORE UPDATE ON public.prescriptions
FOR EACH ROW EXECUTE FUNCTION public.set_prescriptions_updated_at();

-- ------------------------------------------------------------------------------
-- 3. Row-level security
-- ------------------------------------------------------------------------------
ALTER TABLE public.prescriptions ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS "Staff can view prescriptions" ON public.prescriptions;
DROP POLICY IF EXISTS "Owners can view prescriptions of their pets" ON public.prescriptions;
DROP POLICY IF EXISTS "Vets can prescribe" ON public.prescriptions;
DROP POLICY IF EXISTS "Vets can edit prescriptions" ON public.prescriptions;

CREATE POLICY "Staff can view prescriptions"
ON public.prescriptions FOR SELECT
TO authenticated
USING (public.is_staff(auth.uid()));

CREATE POLICY "Owners can view prescriptions of their pets"
ON public.prescriptions FOR SELECT
TO authenticated
USING (
  EXISTS (
    SELECT 1 FROM public.pets
    WHERE pets.id = prescriptions.pet_id
      AND pets.owner_id::text = auth.uid()::text
  )
);

-- The prescribing vet is always the signed-in user.
CREATE POLICY "Vets can prescribe"
ON public.prescriptions FOR INSERT
TO authenticated
WITH CHECK (
  public.is_vet_level(auth.uid())
  AND prescribed_by = auth.uid()
);

CREATE POLICY "Vets can edit prescriptions"
ON public.prescriptions FOR UPDATE
TO authenticated
USING (public.is_vet_level(auth.uid()))
WITH CHECK (public.is_vet_level(auth.uid()));

-- No DELETE policy on purpose: prescriptions are stopped, never removed.

-- ------------------------------------------------------------------------------
-- 4. One-time copy of the old per-case medications (skipped if the medications
--    table doesn't exist; rows already copied are skipped).
-- ------------------------------------------------------------------------------
DO $$
BEGIN
  IF to_regclass('public.medications') IS NOT NULL THEN
    INSERT INTO public.prescriptions (
      pet_id, case_id, medicine_name, dose, frequency, dose_times,
      duration_days, start_date, instructions, prescribed_by, is_active,
      created_at, legacy_medication_id
    )
    SELECT
      c.pet_id,
      m.case_id::uuid,
      m.name,
      coalesce(nullif(trim(m.dosage), ''), 'As directed'),
      coalesce(nullif(trim(m.frequency), ''), 'Once daily'),
      CASE lower(trim(m.frequency))
        WHEN 'once daily' THEN ARRAY['08:00']
        WHEN 'twice daily' THEN ARRAY['08:00', '20:00']
        WHEN 'three times daily' THEN ARRAY['08:00', '14:00', '20:00']
        WHEN 'four times daily' THEN ARRAY['07:00', '12:00', '17:00', '22:00']
        ELSE ARRAY[]::text[]
      END,
      CASE
        WHEN m.end_date IS NULL OR m.end_date::date < m.start_date::date THEN NULL
        ELSE least((m.end_date::date - m.start_date::date) + 1, 365)
      END,
      m.start_date::date,
      m.special_instructions,
      (SELECT p.id FROM public.profiles p WHERE p.id::text = m.prescribed_by::text),
      m.is_active,
      coalesce(m.created_at::timestamptz, now()),
      m.id::uuid
    FROM public.medications m
    JOIN public.cases c ON c.id::text = m.case_id::text
    ON CONFLICT (legacy_medication_id) DO NOTHING;
  END IF;
END;
$$;

COMMIT;

-- Verify afterwards:
-- select policyname, cmd from pg_policies where tablename = 'prescriptions';
-- select medicine_name, dose, frequency, dose_times, start_date, end_date, is_active from public.prescriptions order by created_at desc limit 20;
