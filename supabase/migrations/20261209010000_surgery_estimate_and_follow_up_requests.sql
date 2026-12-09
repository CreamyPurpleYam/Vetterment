-- ==============================================================================
-- Surgery estimate + follow-up visit requests (2026-12-09)
--
-- 1. cases.surgery_type / cases.surgery_minutes
--    The claiming vet picks the procedure on a Surgery case; the app suggests
--    an estimated duration for it (editable). Owners and staff see the
--    estimate and, during the Surgery stage, the expected finish time.
--    The existing case lock (guard_case_lock) already limits who can change them.
--
-- 2. follow_up_requests
--    A vet or head vet asks the pet owner to bring the pet back for a recovery
--    check. It only shows inside the app (owner home screen and case screen);
--    nothing is booked automatically and no slot is reserved.
--
-- Follow-up case links reuse the existing cases.previous_case_id / root_case_id
-- columns; nothing is added for them here.
--
-- Safe to run more than once.
-- ==============================================================================

BEGIN;

-- ------------------------------------------------------------------------------
-- 1. Surgery procedure and estimated duration
-- ------------------------------------------------------------------------------
ALTER TABLE public.cases
  ADD COLUMN IF NOT EXISTS surgery_type    text,
  ADD COLUMN IF NOT EXISTS surgery_minutes integer;

ALTER TABLE public.cases DROP CONSTRAINT IF EXISTS cases_surgery_minutes_range;
ALTER TABLE public.cases ADD CONSTRAINT cases_surgery_minutes_range CHECK (
  surgery_minutes IS NULL OR surgery_minutes BETWEEN 5 AND 720
);

-- ------------------------------------------------------------------------------
-- 2. Follow-up visit requests
-- ------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.follow_up_requests (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  case_id         uuid NOT NULL REFERENCES public.cases(id) ON DELETE CASCADE,
  pet_id          uuid NOT NULL REFERENCES public.pets(id) ON DELETE CASCADE,
  owner_id        uuid NOT NULL,
  requested_by    uuid,
  due_date        date,
  message         text,
  status          text NOT NULL DEFAULT 'REQUESTED'
                  CHECK (status IN ('REQUESTED', 'ACKNOWLEDGED', 'CANCELLED')),
  acknowledged_at timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now(),
  updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS follow_up_requests_owner_idx ON public.follow_up_requests (owner_id, status);
CREATE INDEX IF NOT EXISTS follow_up_requests_case_idx  ON public.follow_up_requests (case_id);

ALTER TABLE public.follow_up_requests ENABLE ROW LEVEL SECURITY;

-- Pet and owner always come from the case; the requester is the signed-in vet.
-- Owners may only acknowledge; vets may only cancel. Nothing else changes.
CREATE OR REPLACE FUNCTION public.guard_follow_up_request()
RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_uid   uuid := auth.uid();
  v_pet   uuid;
  v_owner uuid;
BEGIN
  IF TG_OP = 'INSERT' THEN
    SELECT c.pet_id, p.owner_id INTO v_pet, v_owner
    FROM public.cases c JOIN public.pets p ON p.id = c.pet_id
    WHERE c.id = NEW.case_id;
    IF v_pet IS NULL OR v_owner IS NULL THEN
      RAISE EXCEPTION 'Case not found.' USING errcode = '23503';
    END IF;
    NEW.pet_id := v_pet;
    NEW.owner_id := v_owner;
    IF v_uid IS NOT NULL THEN
      IF NOT public.is_vet_level(v_uid) THEN
        RAISE EXCEPTION 'Only a veterinarian can request a follow-up visit.' USING errcode = '42501';
      END IF;
      NEW.requested_by := v_uid;
    END IF;
    NEW.status := 'REQUESTED';
    NEW.acknowledged_at := NULL;
    NEW.created_at := now();
    NEW.updated_at := now();
    RETURN NEW;
  END IF;

  -- UPDATE
  IF NEW.case_id IS DISTINCT FROM OLD.case_id
     OR NEW.pet_id IS DISTINCT FROM OLD.pet_id
     OR NEW.owner_id IS DISTINCT FROM OLD.owner_id
     OR NEW.requested_by IS DISTINCT FROM OLD.requested_by
     OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
    RAISE EXCEPTION 'This follow-up request cannot be moved.' USING errcode = '42501';
  END IF;
  IF v_uid IS NOT NULL THEN
    IF v_uid = OLD.owner_id AND NOT public.is_vet_level(v_uid) THEN
      IF OLD.status <> 'REQUESTED' OR NEW.status <> 'ACKNOWLEDGED'
         OR NEW.due_date IS DISTINCT FROM OLD.due_date
         OR NEW.message IS DISTINCT FROM OLD.message THEN
        RAISE EXCEPTION 'You can only mark this request as seen.' USING errcode = '42501';
      END IF;
      NEW.acknowledged_at := now();
    ELSIF public.is_vet_level(v_uid) THEN
      IF NEW.status IS DISTINCT FROM OLD.status AND NEW.status <> 'CANCELLED' THEN
        RAISE EXCEPTION 'A veterinarian can only cancel a follow-up request.' USING errcode = '42501';
      END IF;
      NEW.acknowledged_at := OLD.acknowledged_at;
    ELSE
      RAISE EXCEPTION 'You cannot change this follow-up request.' USING errcode = '42501';
    END IF;
  END IF;
  NEW.updated_at := now();
  RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS follow_up_requests_guard ON public.follow_up_requests;
CREATE TRIGGER follow_up_requests_guard
BEFORE INSERT OR UPDATE ON public.follow_up_requests
FOR EACH ROW EXECUTE FUNCTION public.guard_follow_up_request();

DROP POLICY IF EXISTS "Staff can view follow-up requests" ON public.follow_up_requests;
CREATE POLICY "Staff can view follow-up requests" ON public.follow_up_requests
  FOR SELECT TO authenticated USING (public.is_staff(auth.uid()));

DROP POLICY IF EXISTS "Owners can view their follow-up requests" ON public.follow_up_requests;
CREATE POLICY "Owners can view their follow-up requests" ON public.follow_up_requests
  FOR SELECT TO authenticated USING (owner_id = auth.uid());

DROP POLICY IF EXISTS "Vets can request follow-ups" ON public.follow_up_requests;
CREATE POLICY "Vets can request follow-ups" ON public.follow_up_requests
  FOR INSERT TO authenticated WITH CHECK (public.is_vet_level(auth.uid()));

DROP POLICY IF EXISTS "Vets can cancel follow-ups" ON public.follow_up_requests;
CREATE POLICY "Vets can cancel follow-ups" ON public.follow_up_requests
  FOR UPDATE TO authenticated
  USING (public.is_vet_level(auth.uid()))
  WITH CHECK (public.is_vet_level(auth.uid()));

DROP POLICY IF EXISTS "Owners can acknowledge follow-ups" ON public.follow_up_requests;
CREATE POLICY "Owners can acknowledge follow-ups" ON public.follow_up_requests
  FOR UPDATE TO authenticated
  USING (owner_id = auth.uid())
  WITH CHECK (owner_id = auth.uid());

GRANT SELECT, INSERT, UPDATE ON public.follow_up_requests TO authenticated;

COMMIT;
