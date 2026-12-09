-- ==============================================================================
-- VETterment: triage vitals at check-in, case lock, clinical-staff pickup
-- ==============================================================================
-- NOT APPLIED automatically. Run in Supabase Dashboard -> SQL Editor.
-- Safe to run more than once. Needs public.get_my_role (20261114000000) and the
-- visit-detail columns on cases (20261206020000).
--
-- A) TRIAGE VITALS
--    Clinical staff, vets and the head vet can record weight, temperature,
--    heart rate, breathing rate and chief complaint on a CHECKED_IN
--    appointment. They are saved on the appointment (triage_* columns), not as
--    a medical record, so owners never see a half-done visit as completed. The
--    vet's Record Visit opens prefilled from them and saves the real visit
--    record (findings, diagnosis, plan) as before. Staff still cannot write
--    findings / diagnosis / plan (guard_case_visit_details is unchanged).
--    The triage columns can only be written through save_triage_vitals().
--
-- B) CASE LOCK
--    Once a case is claimed, only the claiming vet or the head vet can change
--    it, add its progress entries, or write prescriptions linked to it.
--    Claiming an unclaimed case is unchanged (a vet claims it for themself).
--    The head vet can move a claimed case to another active vet with
--    reassign_case(), which is logged in the case's progress history.
--    While a pet has an active case claimed by another vet, other vets cannot
--    add or change the pet's unlinked (pet-level) prescriptions either, so the
--    Patient Details screen follows the same rule as the case screen.
--
-- C) PICKUP
--    Any active staff member (including clinical staff) can record pickup on a
--    claimed, DISCHARGED case: setting actual_discharge_date is the only change
--    allowed to someone who is not the claiming vet or head vet.
-- ==============================================================================

BEGIN;

-- ------------------------------------------------------------------------------
-- A1. Triage columns on appointments
-- ------------------------------------------------------------------------------
ALTER TABLE public.appointments
  ADD COLUMN IF NOT EXISTS triage_weight_kg        numeric(6,2),
  ADD COLUMN IF NOT EXISTS triage_temperature_c    numeric(4,1),
  ADD COLUMN IF NOT EXISTS triage_heart_rate_bpm   integer,
  ADD COLUMN IF NOT EXISTS triage_respiratory_rate integer,
  ADD COLUMN IF NOT EXISTS triage_chief_complaint  text,
  ADD COLUMN IF NOT EXISTS triage_recorded_by      uuid REFERENCES public.profiles(id),
  ADD COLUMN IF NOT EXISTS triage_recorded_at      timestamptz;

ALTER TABLE public.appointments DROP CONSTRAINT IF EXISTS appointments_triage_range;
ALTER TABLE public.appointments ADD CONSTRAINT appointments_triage_range CHECK (
  (triage_weight_kg IS NULL OR triage_weight_kg > 0)
  AND (triage_temperature_c IS NULL OR triage_temperature_c BETWEEN 30 AND 45)
  AND (triage_heart_rate_bpm IS NULL OR triage_heart_rate_bpm BETWEEN 1 AND 400)
  AND (triage_respiratory_rate IS NULL OR triage_respiratory_rate BETWEEN 1 AND 200)
);

-- A2. Triage columns change only through save_triage_vitals (requests without
--     a signed-in user, e.g. the SQL editor, are not limited).
CREATE OR REPLACE FUNCTION public.guard_appointment_triage()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF auth.uid() IS NULL OR current_setting('vetterment.triage_write', true) = 'on' THEN
    RETURN NEW;
  END IF;

  IF TG_OP = 'INSERT' THEN
    IF NEW.triage_weight_kg IS NOT NULL OR NEW.triage_temperature_c IS NOT NULL
       OR NEW.triage_heart_rate_bpm IS NOT NULL OR NEW.triage_respiratory_rate IS NOT NULL
       OR NEW.triage_chief_complaint IS NOT NULL OR NEW.triage_recorded_by IS NOT NULL
       OR NEW.triage_recorded_at IS NOT NULL THEN
      RAISE EXCEPTION 'NOT_ALLOWED: Vitals are recorded after check-in.' USING errcode = '42501';
    END IF;
  ELSIF NEW.triage_weight_kg IS DISTINCT FROM OLD.triage_weight_kg
     OR NEW.triage_temperature_c IS DISTINCT FROM OLD.triage_temperature_c
     OR NEW.triage_heart_rate_bpm IS DISTINCT FROM OLD.triage_heart_rate_bpm
     OR NEW.triage_respiratory_rate IS DISTINCT FROM OLD.triage_respiratory_rate
     OR NEW.triage_chief_complaint IS DISTINCT FROM OLD.triage_chief_complaint
     OR NEW.triage_recorded_by IS DISTINCT FROM OLD.triage_recorded_by
     OR NEW.triage_recorded_at IS DISTINCT FROM OLD.triage_recorded_at THEN
    RAISE EXCEPTION 'NOT_ALLOWED: Use Record vitals to change triage vitals.' USING errcode = '42501';
  END IF;
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS appointments_02_triage_guard ON public.appointments;
CREATE TRIGGER appointments_02_triage_guard
BEFORE INSERT OR UPDATE ON public.appointments
FOR EACH ROW EXECUTE FUNCTION public.guard_appointment_triage();

-- A3. Record (or correct) triage vitals on a checked-in appointment.
CREATE OR REPLACE FUNCTION public.save_triage_vitals(
  p_appointment_id   uuid,
  p_weight_kg        numeric DEFAULT NULL,
  p_temperature_c    numeric DEFAULT NULL,
  p_heart_rate_bpm   integer DEFAULT NULL,
  p_respiratory_rate integer DEFAULT NULL,
  p_chief_complaint  text    DEFAULT NULL
)
RETURNS public.appointments
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_role text := public.get_my_role();   -- null for deactivated accounts
  v_appt public.appointments;
  v_complaint text := nullif(btrim(coalesce(p_chief_complaint, '')), '');
BEGIN
  IF auth.uid() IS NULL OR v_role IS NULL OR v_role NOT IN ('clinical_staff', 'vet', 'head_vet') THEN
    RAISE EXCEPTION 'NOT_ALLOWED: Only active clinic staff can record vitals.' USING errcode = '42501';
  END IF;

  SELECT * INTO v_appt FROM public.appointments WHERE id = p_appointment_id FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'NOT_FOUND: Appointment not found.' USING errcode = 'P0002';
  END IF;
  IF v_appt.status <> 'CHECKED_IN' THEN
    RAISE EXCEPTION 'NOT_CHECKED_IN: Vitals can only be recorded for a checked-in pet.' USING errcode = 'P0001';
  END IF;
  IF p_weight_kg IS NULL AND p_temperature_c IS NULL AND p_heart_rate_bpm IS NULL
     AND p_respiratory_rate IS NULL AND v_complaint IS NULL THEN
    RAISE EXCEPTION 'EMPTY: Fill in at least one vital sign or the chief complaint.' USING errcode = 'P0001';
  END IF;

  PERFORM set_config('vetterment.triage_write', 'on', true);
  UPDATE public.appointments SET
    triage_weight_kg        = p_weight_kg,
    triage_temperature_c    = p_temperature_c,
    triage_heart_rate_bpm   = p_heart_rate_bpm,
    triage_respiratory_rate = p_respiratory_rate,
    triage_chief_complaint  = v_complaint,
    triage_recorded_by      = auth.uid(),
    triage_recorded_at      = now()
  WHERE id = p_appointment_id
  RETURNING * INTO v_appt;
  PERFORM set_config('vetterment.triage_write', 'off', true);

  RETURN v_appt;
END;
$$;

REVOKE ALL ON FUNCTION public.save_triage_vitals(uuid, numeric, numeric, integer, integer, text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.save_triage_vitals(uuid, numeric, numeric, integer, integer, text) TO authenticated;

-- ------------------------------------------------------------------------------
-- B1. Case lock on cases (with the C pickup exception)
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.guard_case_lock()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid  uuid := auth.uid();
  v_role text;
BEGIN
  IF v_uid IS NULL THEN
    RETURN NEW;
  END IF;
  v_role := public.get_my_role();

  -- Claiming or moving the case to another vet
  IF NEW.assigned_vet_id IS DISTINCT FROM OLD.assigned_vet_id THEN
    IF OLD.assigned_vet_id IS NULL THEN
      IF v_role IS DISTINCT FROM 'head_vet'
         AND NOT (v_role = 'vet' AND NEW.assigned_vet_id = v_uid) THEN
        RAISE EXCEPTION 'CASE_LOCKED: A veterinarian can only claim a case for themself.' USING errcode = '42501';
      END IF;
    ELSIF v_role IS DISTINCT FROM 'head_vet' THEN
      RAISE EXCEPTION 'CASE_LOCKED: Only the head veterinarian can reassign a claimed case.' USING errcode = '42501';
    END IF;
  END IF;

  -- Unclaimed cases keep their existing staff access; the claimant and the
  -- head vet can change a claimed case.
  IF OLD.assigned_vet_id IS NULL OR OLD.assigned_vet_id = v_uid OR v_role = 'head_vet' THEN
    RETURN NEW;
  END IF;

  -- Pickup: any active staff member may set the pickup date on a discharged
  -- case, and change nothing else.
  IF v_role IN ('clinical_staff', 'vet')
     AND OLD.current_status = 'DISCHARGED'
     AND OLD.actual_discharge_date IS NULL
     AND NEW.actual_discharge_date IS NOT NULL
     AND (to_jsonb(NEW) - 'actual_discharge_date' - 'updated_at')
         = (to_jsonb(OLD) - 'actual_discharge_date' - 'updated_at') THEN
    RETURN NEW;
  END IF;

  RAISE EXCEPTION 'CASE_LOCKED: Only the veterinarian who claimed this case can change it.' USING errcode = '42501';
END;
$$;

DROP TRIGGER IF EXISTS cases_guard_case_lock ON public.cases;
CREATE TRIGGER cases_guard_case_lock
BEFORE UPDATE ON public.cases
FOR EACH ROW EXECUTE FUNCTION public.guard_case_lock();

-- ------------------------------------------------------------------------------
-- B2. Progress entries on a claimed case: claimant or head vet only
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.guard_case_progress_lock()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_vet uuid;
BEGIN
  IF auth.uid() IS NULL THEN
    RETURN NEW;
  END IF;
  SELECT assigned_vet_id INTO v_vet FROM public.cases WHERE id = NEW.case_id;
  IF v_vet IS NULL OR v_vet = auth.uid() OR public.get_my_role() = 'head_vet' THEN
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'CASE_LOCKED: Only the veterinarian who claimed this case can update its progress.' USING errcode = '42501';
END;
$$;

DROP TRIGGER IF EXISTS case_progress_guard_case_lock ON public.case_progress;
CREATE TRIGGER case_progress_guard_case_lock
BEFORE INSERT OR UPDATE ON public.case_progress
FOR EACH ROW EXECUTE FUNCTION public.guard_case_progress_lock();

-- ------------------------------------------------------------------------------
-- B3. Prescriptions: linked to a claimed case -> claimant or head vet only.
--     Unlinked (pet-level) prescriptions -> blocked for other vets while the pet
--     has an active case claimed by someone else.
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.guard_prescription_case_lock()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR public.get_my_role() = 'head_vet' THEN
    RETURN NEW;
  END IF;

  IF EXISTS (
    SELECT 1 FROM public.cases c
    WHERE c.id IN (NEW.case_id, CASE WHEN TG_OP = 'UPDATE' THEN OLD.case_id END)
      AND c.assigned_vet_id IS NOT NULL
      AND c.assigned_vet_id <> v_uid
  ) THEN
    RAISE EXCEPTION 'CASE_LOCKED: Only the veterinarian who claimed this case can prescribe for it.' USING errcode = '42501';
  END IF;

  IF NEW.case_id IS NULL AND EXISTS (
    SELECT 1 FROM public.cases c
    WHERE c.pet_id = NEW.pet_id
      AND c.current_status NOT IN ('COMPLETED', 'CANCELLED')
      AND (c.current_status <> 'DISCHARGED' OR c.actual_discharge_date IS NULL)
      AND c.assigned_vet_id IS NOT NULL
      AND c.assigned_vet_id <> v_uid
  ) THEN
    RAISE EXCEPTION 'CASE_LOCKED: This patient''s active case is claimed by another veterinarian.' USING errcode = '42501';
  END IF;

  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS prescriptions_guard_case_lock ON public.prescriptions;
CREATE TRIGGER prescriptions_guard_case_lock
BEFORE INSERT OR UPDATE ON public.prescriptions
FOR EACH ROW EXECUTE FUNCTION public.guard_prescription_case_lock();

-- ------------------------------------------------------------------------------
-- B4. Head vet: reassign a case to another active vet (logged in progress)
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.reassign_case(p_case_id uuid, p_vet_id uuid)
RETURNS public.cases
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_case     public.cases;
  v_new_name text;
  v_old_name text;
  v_by_name  text;
BEGIN
  IF auth.uid() IS NULL OR public.get_my_role() IS DISTINCT FROM 'head_vet' THEN
    RAISE EXCEPTION 'NOT_ALLOWED: Only the head veterinarian can reassign a case.' USING errcode = '42501';
  END IF;

  SELECT * INTO v_case FROM public.cases WHERE id = p_case_id FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'NOT_FOUND: Case not found.' USING errcode = 'P0002';
  END IF;
  IF v_case.current_status IN ('COMPLETED', 'CANCELLED')
     OR (v_case.current_status = 'DISCHARGED' AND v_case.actual_discharge_date IS NOT NULL) THEN
    RAISE EXCEPTION 'CASE_CLOSED: This case is already closed.' USING errcode = 'P0001';
  END IF;
  IF v_case.assigned_vet_id IS NOT DISTINCT FROM p_vet_id THEN
    RAISE EXCEPTION 'SAME_VET: The case is already assigned to this veterinarian.' USING errcode = 'P0001';
  END IF;

  SELECT full_name INTO v_new_name FROM public.profiles
  WHERE id = p_vet_id AND role IN ('vet', 'head_vet') AND deactivated_at IS NULL;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'INVALID_VET: Choose an active veterinarian.' USING errcode = 'P0001';
  END IF;
  SELECT full_name INTO v_old_name FROM public.profiles WHERE id = v_case.assigned_vet_id;
  SELECT full_name INTO v_by_name  FROM public.profiles WHERE id = auth.uid();

  UPDATE public.cases SET assigned_vet_id = p_vet_id
  WHERE id = p_case_id
  RETURNING * INTO v_case;

  INSERT INTO public.case_progress (case_id, status, notes, recorded_by)
  VALUES (
    p_case_id,
    v_case.current_status,
    CASE WHEN v_old_name IS NULL
      THEN format('Assigned to Dr. %s by Dr. %s.', v_new_name, coalesce(v_by_name, 'Head Veterinarian'))
      ELSE format('Reassigned from Dr. %s to Dr. %s by Dr. %s.', v_old_name, v_new_name, coalesce(v_by_name, 'Head Veterinarian'))
    END,
    auth.uid()
  );

  RETURN v_case;
END;
$$;

REVOKE ALL ON FUNCTION public.reassign_case(uuid, uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.reassign_case(uuid, uuid) TO authenticated;

COMMIT;

-- Verify afterwards:
-- select tgname from pg_trigger where tgrelid in
--   ('public.cases'::regclass, 'public.case_progress'::regclass,
--    'public.prescriptions'::regclass, 'public.appointments'::regclass) and not tgisinternal;
-- select proname from pg_proc where proname in ('save_triage_vitals', 'reassign_case');
