-- ==============================================================================
-- VETterment: visit details on cases (every visit is a case)
-- ==============================================================================
-- Every visit is recorded as a row in public.cases, with the vet's visit
-- details on it: weight, temperature, heart rate, respiratory rate, chief
-- complaint and exam findings. Diagnosis and plan use the existing
-- cases.diagnosis and cases.treatment_plan columns; the visit date is
-- cases.admission_date.
--
--   - Confinement / Surgery: unchanged. Created at check-in, claimed by a vet,
--     advanced through their 3-stage timeline. The vet can add visit details.
--   - Any other visit (e.g. Consultation): a simple case the app saves already
--     COMPLETED. No timeline, no claiming, no Advance. Because it is COMPLETED
--     it is never "active care" and the one-active-case trigger ignores it.
--
-- WHO CAN DO WHAT
--   - Veterinarian / Head Veterinarian: record and edit visit details, and
--     create simple visit cases.
--   - Clinical Staff / Admin: unchanged case access, but cannot write the visit
--     detail columns or create simple visit cases (trigger below).
--   - Pet Owner: read-only, as before ("Owners can view cases of their pets").
--
-- WEIGHT
--   Saving a case with a weight copies the latest weighed visit to
--   pets.weight, so the pet's current weight always follows the latest visit.
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- Safe to run more than once. Needs public.is_staff (20261114000000).
-- ==============================================================================

BEGIN;

-- ------------------------------------------------------------------------------
-- 1. Helper: is the user a veterinarian-level role? (also defined by the
--    vaccinations SQL; repeated so this file runs on its own)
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
-- 2. Visit detail columns
-- ------------------------------------------------------------------------------
ALTER TABLE public.cases
  ADD COLUMN IF NOT EXISTS weight_kg        numeric(6,2),
  ADD COLUMN IF NOT EXISTS temperature_c    numeric(4,1),
  ADD COLUMN IF NOT EXISTS heart_rate_bpm   integer,
  ADD COLUMN IF NOT EXISTS respiratory_rate integer,
  ADD COLUMN IF NOT EXISTS chief_complaint  text,
  ADD COLUMN IF NOT EXISTS exam_findings    text;

ALTER TABLE public.cases DROP CONSTRAINT IF EXISTS cases_visit_vitals_range;
ALTER TABLE public.cases ADD CONSTRAINT cases_visit_vitals_range CHECK (
  (weight_kg IS NULL OR weight_kg > 0)
  AND (temperature_c IS NULL OR temperature_c BETWEEN 30 AND 45)
  AND (heart_rate_bpm IS NULL OR heart_rate_bpm BETWEEN 1 AND 400)
  AND (respiratory_rate IS NULL OR respiratory_rate BETWEEN 1 AND 200)
);

-- ------------------------------------------------------------------------------
-- 3. Only vets write visit details or create simple visit cases.
--    (Existing "Staff can insert/update cases" policies stay, so clinical
--    staff keep their current case access.) Requests without a signed-in user
--    (SQL editor, service role) are not limited.
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.guard_case_visit_details()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF auth.uid() IS NULL OR public.is_vet_level(auth.uid()) THEN
    RETURN NEW;
  END IF;

  IF TG_OP = 'INSERT' THEN
    IF NEW.case_type NOT IN ('CONFINEMENT', 'SURGERY', 'EMERGENCY') THEN
      RAISE EXCEPTION 'Only a veterinarian can record a visit.' USING errcode = '42501';
    END IF;
    IF NEW.weight_kg IS NOT NULL OR NEW.temperature_c IS NOT NULL
       OR NEW.heart_rate_bpm IS NOT NULL OR NEW.respiratory_rate IS NOT NULL
       OR NEW.chief_complaint IS NOT NULL OR NEW.exam_findings IS NOT NULL THEN
      RAISE EXCEPTION 'Only a veterinarian can record visit details.' USING errcode = '42501';
    END IF;
  ELSIF NEW.weight_kg IS DISTINCT FROM OLD.weight_kg
     OR NEW.temperature_c IS DISTINCT FROM OLD.temperature_c
     OR NEW.heart_rate_bpm IS DISTINCT FROM OLD.heart_rate_bpm
     OR NEW.respiratory_rate IS DISTINCT FROM OLD.respiratory_rate
     OR NEW.chief_complaint IS DISTINCT FROM OLD.chief_complaint
     OR NEW.exam_findings IS DISTINCT FROM OLD.exam_findings THEN
    RAISE EXCEPTION 'Only a veterinarian can record visit details.' USING errcode = '42501';
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS cases_guard_visit_details ON public.cases;
CREATE TRIGGER cases_guard_visit_details
BEFORE INSERT OR UPDATE ON public.cases
FOR EACH ROW EXECUTE FUNCTION public.guard_case_visit_details();

-- ------------------------------------------------------------------------------
-- 4. Keep pets.weight in step with the latest weighed visit
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.sync_pet_weight_from_case()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  latest_weight numeric;
BEGIN
  IF NEW.weight_kg IS NULL THEN
    RETURN NULL;
  END IF;

  SELECT weight_kg INTO latest_weight
  FROM public.cases
  WHERE pet_id = NEW.pet_id
    AND weight_kg IS NOT NULL
    AND current_status <> 'CANCELLED'
  ORDER BY coalesce(admission_date, created_at::date) DESC, created_at DESC
  LIMIT 1;

  IF latest_weight IS NOT NULL THEN
    UPDATE public.pets SET weight = latest_weight WHERE id = NEW.pet_id;
  END IF;
  RETURN NULL;
END;
$$;

DROP TRIGGER IF EXISTS cases_sync_pet_weight ON public.cases;
CREATE TRIGGER cases_sync_pet_weight
AFTER INSERT OR UPDATE OF weight_kg, admission_date ON public.cases
FOR EACH ROW EXECUTE FUNCTION public.sync_pet_weight_from_case();

COMMIT;

-- Verify afterwards:
-- select column_name, data_type from information_schema.columns
--   where table_name = 'cases' and column_name in
--   ('weight_kg','temperature_c','heart_rate_bpm','respiratory_rate','chief_complaint','exam_findings');
-- select tgname from pg_trigger where tgrelid = 'public.cases'::regclass and not tgisinternal;
