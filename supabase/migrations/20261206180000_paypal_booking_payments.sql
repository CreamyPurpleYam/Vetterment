-- PayPal booking payment (Sandbox first, live by Edge Function config only).
--
-- STATUS: NOT YET APPLIED to the live database. Review, then run it in
-- Supabase Dashboard -> SQL Editor. Safe to re-run (idempotent where practical).
-- Requires 20261206010000_daily_booking_limit.sql to have been run first, or
-- this file re-creates its trigger function anyway (see section 4).
--
-- What it does:
--   1. appointments: payment_status ('NOT_REQUIRED' | 'UNPAID' | 'PAID') and
--      payment_hold_expires_at.
--   2. BEFORE INSERT trigger: a pet owner's booking is always PENDING + UNPAID
--      with a 15-minute hold; staff-made bookings (vet follow-ups) never need
--      payment.
--   3. BEFORE UPDATE trigger: only the server (service role, i.e. the PayPal
--      Edge Functions) may change payment fields or move an UNPAID owner
--      booking past PENDING. Owners can still cancel.
--   4. release_expired_payment_holds(): an UNPAID booking whose hold expired is
--      CANCELLED with note 'Payment not completed', which frees its slot. It runs
--      inside the daily-limit trigger and the slot-count RPC, and every minute
--      through pg_cron when that extension is enabled.
--   5. appointment_payments: one row per PayPal order. Written only by the Edge
--      Functions (service role); owners read their own rows, staff read all.
--   6. Legacy payment_attempts: its WITH CHECK (true) insert/update policies are
--      dropped (they let any signed-in user write payment rows).
--
-- Fees: the PayPal charge is a small booking fee (default PHP 1.00, set by the
-- Edge Function env BOOKING_FEE_AMOUNT). The doctor's fee (PHP 400 / 700) is
-- still payable at the clinic. Refunds are handled manually at the clinic.
--
-- Assumes public.get_my_role() and public.is_staff(uuid) exist (they are used
-- by the RLS scripts in this folder).

begin;

-- ============================================================================
-- 1. APPOINTMENTS: payment columns
-- ============================================================================
alter table public.appointments
    add column if not exists payment_status text not null default 'NOT_REQUIRED',
    add column if not exists payment_hold_expires_at timestamptz null;

do $$
begin
    if not exists (
        select 1 from pg_constraint
        where conname = 'appointments_payment_status_check'
          and conrelid = 'public.appointments'::regclass
    ) then
        alter table public.appointments
            add constraint appointments_payment_status_check
            check (payment_status in ('NOT_REQUIRED', 'UNPAID', 'PAID'));
    end if;
end;
$$;

create index if not exists idx_appointments_unpaid_hold
    on public.appointments (appointment_date, payment_hold_expires_at)
    where payment_status = 'UNPAID';

-- True when the current statement runs as the server: the service-role key
-- (Edge Functions) or a SECURITY DEFINER function owned by postgres.
-- The trigger functions below are SECURITY INVOKER on purpose, so current_user
-- is the real caller (authenticated for app requests).
create or replace function public.is_payment_server()
returns boolean
language sql
stable
set search_path = public
as $$
    select coalesce(auth.role(), '') = 'service_role'
        or current_user in ('postgres', 'service_role', 'supabase_admin');
$$;

-- ============================================================================
-- 2. BEFORE INSERT: owner bookings start PENDING + UNPAID with a 15-min hold
--    Named "appointments_00_..." so it fires before appointments_daily_limit
--    (BEFORE triggers fire in name order) and the limit sees the forced status.
-- ============================================================================
create or replace function public.appointments_payment_defaults()
returns trigger
language plpgsql
security invoker
set search_path = public
as $$
begin
    if public.is_payment_server() then
        return new;
    end if;

    if public.get_my_role() = 'pet_owner' then
        new.status := 'PENDING';
        new.payment_status := 'UNPAID';
        new.payment_hold_expires_at := now() + interval '15 minutes';
        new.owner_id := auth.uid();
    else
        -- Staff-made bookings (vet follow-ups) skip PayPal.
        new.payment_status := 'NOT_REQUIRED';
        new.payment_hold_expires_at := null;
    end if;
    return new;
end;
$$;

drop trigger if exists appointments_00_payment_defaults on public.appointments;
create trigger appointments_00_payment_defaults
    before insert on public.appointments
    for each row execute function public.appointments_payment_defaults();

-- ============================================================================
-- 3. BEFORE UPDATE: payment fields and UNPAID bookings are server-controlled
-- ============================================================================
create or replace function public.appointments_payment_guard()
returns trigger
language plpgsql
security invoker
set search_path = public
as $$
begin
    if public.is_payment_server() then
        return new;
    end if;

    if new.payment_status is distinct from old.payment_status
       or new.payment_hold_expires_at is distinct from old.payment_hold_expires_at then
        raise exception 'PAYMENT_FIELDS_READ_ONLY'
            using errcode = 'P0011',
                  hint = 'Payment status is set by the server after PayPal verification.';
    end if;

    -- An unpaid owner booking can only be cancelled; confirming, checking in,
    -- completing or restoring it waits for a verified payment.
    if old.payment_status = 'UNPAID'
       and new.status is distinct from old.status
       and new.status <> 'CANCELLED' then
        raise exception 'PAYMENT_REQUIRED'
            using errcode = 'P0012',
                  hint = 'This booking is waiting for its PayPal payment.';
    end if;

    return new;
end;
$$;

drop trigger if exists appointments_00_payment_guard on public.appointments;
create trigger appointments_00_payment_guard
    before update on public.appointments
    for each row execute function public.appointments_payment_guard();

-- ============================================================================
-- 4. Releasing expired holds
-- ============================================================================
create or replace function public.release_expired_payment_holds(p_date date default null)
returns int
language plpgsql
security definer
set search_path = public
as $$
declare
    released int;
begin
    update public.appointments
       set status = 'CANCELLED',
           notes = 'Payment not completed'
     where payment_status = 'UNPAID'
       and status = 'PENDING'
       and payment_hold_expires_at is not null
       and payment_hold_expires_at < now()
       and (p_date is null or appointment_date = p_date);
    get diagnostics released = row_count;
    return released;
end;
$$;

revoke all on function public.release_expired_payment_holds(date) from public, anon, authenticated;
grant execute on function public.release_expired_payment_holds(date) to service_role;

-- Re-created from 20261206010000_daily_booking_limit.sql (same lock, limit and
-- P0010 error) with one addition: expired payment holds on the date are
-- released before counting, so they never block a new booking.
create or replace function public.enforce_daily_booking_limit()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
    daily_limit constant int := 10;
    taken int;
begin
    if new.status = 'CANCELLED' then
        return new;
    end if;

    if tg_op = 'UPDATE'
       and new.appointment_date = old.appointment_date
       and old.status <> 'CANCELLED' then
        return new;
    end if;

    perform pg_advisory_xact_lock(
        hashtext('appointments_daily_limit'),
        (new.appointment_date - date '2000-01-01')
    );

    perform public.release_expired_payment_holds(new.appointment_date);

    select count(*) into taken
    from public.appointments
    where appointment_date = new.appointment_date
      and status <> 'CANCELLED'
      and id <> new.id;

    if taken >= daily_limit then
        raise exception 'DAILY_LIMIT_REACHED'
            using errcode = 'P0010',
                  detail = format('%s already has %s of %s slots taken.',
                                  new.appointment_date, taken, daily_limit),
                  hint = 'This day is now full, please pick another date.';
    end if;

    return new;
end;
$$;

drop trigger if exists appointments_daily_limit on public.appointments;
create trigger appointments_daily_limit
    before insert or update of appointment_date, status on public.appointments
    for each row execute function public.enforce_daily_booking_limit();

revoke all on function public.enforce_daily_booking_limit() from public, anon, authenticated;

-- Slot count for the booking screen; releases expired holds first so the
-- number shown matches what the trigger will allow.
create or replace function public.appointment_slots_taken(p_date date)
returns int
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
    taken int;
begin
    perform public.release_expired_payment_holds(p_date);
    select count(*)::int into taken
    from public.appointments
    where appointment_date = p_date
      and status <> 'CANCELLED';
    return taken;
end;
$$;

revoke all on function public.appointment_slots_taken(date) from public, anon;
grant execute on function public.appointment_slots_taken(date) to authenticated;

-- Every minute via pg_cron, only if the extension is enabled. To enable it:
-- Dashboard -> Database -> Extensions -> pg_cron, then re-run this block.
-- Without it, holds are still released lazily by the trigger/RPC above.
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        execute $cron$
            select cron.schedule(
                'release-expired-payment-holds',
                '* * * * *',
                'select public.release_expired_payment_holds()'
            )
        $cron$;
    end if;
end;
$$;

-- ============================================================================
-- 5. APPOINTMENT_PAYMENTS: one row per PayPal order (server-written only)
-- ============================================================================
create table if not exists public.appointment_payments (
    id                uuid primary key default gen_random_uuid(),
    appointment_id    uuid not null references public.appointments(id) on delete restrict,
    owner_id          uuid not null,
    paypal_order_id   text not null unique,
    paypal_capture_id text,
    amount            numeric(10,2) not null,
    currency          text not null default 'PHP',
    status            text not null default 'CREATED'
                      check (status in ('CREATED', 'CAPTURED', 'FAILED', 'NEEDS_REVIEW')),
    environment       text not null default 'sandbox'
                      check (environment in ('sandbox', 'live')),
    payer_email       text,
    failure_reason    text,
    created_at        timestamptz not null default now(),
    captured_at       timestamptz
);

create index if not exists idx_appointment_payments_appointment
    on public.appointment_payments (appointment_id);
create index if not exists idx_appointment_payments_owner
    on public.appointment_payments (owner_id);

-- At most one captured payment per appointment.
create unique index if not exists idx_appointment_payments_one_capture
    on public.appointment_payments (appointment_id)
    where status = 'CAPTURED';

alter table public.appointment_payments enable row level security;

drop policy if exists "Owners can view own appointment payments" on public.appointment_payments;
create policy "Owners can view own appointment payments"
on public.appointment_payments for select
to authenticated
using (owner_id = auth.uid());

drop policy if exists "Staff can view appointment payments" on public.appointment_payments;
create policy "Staff can view appointment payments"
on public.appointment_payments for select
to authenticated
using (public.is_staff(auth.uid()));

-- No insert/update/delete policies: only the Edge Functions (service role) write.
revoke insert, update, delete on public.appointment_payments from anon, authenticated;

-- ============================================================================
-- 6. Legacy payment_attempts: remove the open write policies
--    "payment_attempts_service_insert/update" used WITH CHECK (true), which
--    applies to every signed-in user, not just the service role. The service
--    role bypasses RLS anyway, so the policies are not needed. Table is kept.
-- ============================================================================
do $$
begin
    if to_regclass('public.payment_attempts') is not null then
        execute 'drop policy if exists "payment_attempts_service_insert" on public.payment_attempts';
        execute 'drop policy if exists "payment_attempts_service_update" on public.payment_attempts';
        execute 'revoke insert, update, delete on public.payment_attempts from anon, authenticated';
    end if;
end;
$$;

commit;

-- Checks after running:
-- select column_name, data_type, column_default from information_schema.columns
--   where table_name = 'appointments' and column_name like 'payment%';
-- select tgname from pg_trigger where tgrelid = 'public.appointments'::regclass and not tgisinternal;
-- select policyname, cmd from pg_policies where tablename in ('appointment_payments', 'payment_attempts');
-- select * from cron.job where jobname = 'release-expired-payment-holds';  -- only with pg_cron
