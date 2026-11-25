-- ==============================================================================
-- VETterment: Let pet owners read veterinarian profiles
-- ==============================================================================
-- WHY THIS EXISTS:
--
-- The booking screen shows "Veterinarians on Duty" by joining vet_schedules
-- with profiles. vet_schedules already grants pet owners SELECT
-- (20261120000000_vet_schedules.sql). Whether pet owners can also read the
-- vet PROFILE rows depends on which scripts have been applied:
--
--   - 20261119000000's "Users can view staff profiles" policy already grants
--     every authenticated user read access to staff-role profiles, so this
--     script is redundant (but harmless) if that one has been run.
--   - With only the base RLS script (20261114000000) applied, profiles
--     allows "own row" + staff reads, so the owner's roster join came back
--     empty and the duty list rendered as "No vet schedule has been posted
--     for this day yet." even when schedules existed. This script is the
--     narrow fix for that case.
--
-- It grants a read-only policy: a pet owner may SELECT profiles rows whose
-- role is veterinarian level ('vet', 'head_vet') or the legacy
-- 'branch_manager' — the same set the app's Roles.isVetLevel() accepts.
-- Owners still cannot read other owners' profiles or write anything.
--
-- STANDALONE / IDEMPOTENT: inlines its own copy of public.is_pet_owner()
-- (identical to 20261120000000_vet_schedules.sql) so this script also works
-- if that migration has not been applied yet.
--
-- HOW TO RUN: Supabase Dashboard -> SQL Editor -> paste -> Run.
-- ==============================================================================

BEGIN;

-- Same definition as 20261120000000_vet_schedules.sql (SECURITY DEFINER so it
-- can read profiles without recursing through RLS).
CREATE OR REPLACE FUNCTION public.is_pet_owner(user_id uuid)
RETURNS boolean
LANGUAGE sql
SECURITY DEFINER
STABLE
AS $$
  SELECT EXISTS (
    SELECT 1 FROM public.profiles
    WHERE id = user_id
      AND role = 'pet_owner'
  );
$$;

DROP POLICY IF EXISTS "Pet owners can view veterinarian profiles" ON public.profiles;

CREATE POLICY "Pet owners can view veterinarian profiles"
ON public.profiles FOR SELECT
TO authenticated
USING (
  public.is_pet_owner(auth.uid())
  AND role IN ('vet', 'head_vet', 'branch_manager')
);

COMMIT;

-- Verify afterwards:
-- select policyname, cmd from pg_policies where tablename = 'profiles';
