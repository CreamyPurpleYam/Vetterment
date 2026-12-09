-- Missed-visit expiry, rescheduling and PayPal refund requests.
--
-- STATUS: NOT YET APPLIED to the live database. Review, then run it in
-- Supabase Dashboard -> SQL Editor. Safe to re-run.
-- Requires 20261206180000_paypal_booking_payments.sql (payment columns,
-- appointment_payments, is_payment_server()) to have been run first.
--
-- Rules (agreed with the clinic):
--   * PetHub is walk-in, first-come-first-served, until 4:45 PM (Asia/Manila).
--     A booking still PENDING or CONFIRMED at 4:45 PM on its date becomes
--     EXPIRED. Vet follow-ups (payment NOT_REQUIRED) expire too. Unpaid
--     15-minute PayPal holds are skipped: they already auto-cancel.
--   * An EXPIRED booking can be rescheduled by the pet's owner or by clinic
--     staff (head vet, vet, clinical staff) within 7 days of expiring. The
--     same row is kept, the PayPal payment carries over (no second charge),
--     the status goes back to PENDING for staff to approve, and the 10-per-day
--     limit applies to the new date.
--   * Not rescheduled within 7 days -> CANCELLED ("Not rescheduled within 7
--     days"). The owner or staff can also cancel an EXPIRED booking.
--   * When an EXPIRED booking that was PAID gets cancelled (either way), its
--     payment_status becomes REFUND_REQUESTED. Staff send the refund from the
--     app through the refund-paypal-payment Edge Function, which sets REFUNDED.
--     Only EXPIRED bookings use this refund flow; cancelling a PENDING or
--     CONFIRMED booking is unchanged (refund handled at the clinic).
--
-- What it adds:
--   1. appointments: expired_at, reschedule_deadline, reschedule_count,
--      previous_appointment_date, cancellation_reason; status EXPIRED and
--      payment_status REFUND_REQUESTED / REFUNDED.
--   2. appointment_payments: refund_status, paypal_refund_id, refund_amount,
--      refund_requested_at, refunded_at, refunded_by, refund_failure_reason,
--      refund_attempts.
--   3. A BEFORE UPDATE guard: apps can't set/clear EXPIRED or edit the new
--      columns directly; they go through the functions below.
--   4. enforce_daily_booking_limit() / appointment_slots_taken(): EXPIRED rows
--      no longer take a slot.
--   5. expire_overdue_appointments(), reschedule_appointment(),
--      cancel_expired_appointment() (SECURITY DEFINER, callable by the app).
--   6. pg_cron job every 15 minutes, only if pg_cron is enabled. Without it the
--      app calls expire_overdue_appointments() whenever it loads appointments.

begin;

-- ============================================================================
-- 1. APPOINTMENTS: new columns and allowed values
-- ============================================================================
alter table public.appointments
    add column if not exists expired_at timestamptz null,
    add column if not exists reschedule_deadline timestamptz null,
    add column if not exists reschedule_count int not null default 0,
    add column if not exists previous_appointment_date date null,
    -- There was no cancellation-reason column (the app writes free text to
    -- notes); this one is set only by the functions in this file.
    add column if not exists cancellation_reason text null;

create index if not exists idx_appointments_expiry_open
    on public.appointments (appointment_date)
    where status in ('PENDING', 'CONFIRMED', 'RESCHEDULED');
create index if not exists idx_appointments_expired_deadline
    on public.appointments (reschedule_deadline)
    where status = 'EXPIRED';

-- payment_status: add the two refund states.
alter table public.appointments drop constraint if exists appointments_payment_status_check;
alter table public.appointments
    add constraint appointments_payment_status_check
    check (payment_status in ('NOT_REQUIRED', 'UNPAID', 'PAID', 'REFUND_REQUESTED', 'REFUNDED'));

-- status: the repo has no record of a CHECK on appointments.status. If the
-- live table has one, replace it with one that also allows EXPIRED. Added
-- NOT VALID so existing rows are never re-checked.
do $$
declare
    c record;
    had_check boolean := false;
begin
    for c in
        select conname
        from pg_constraint
        where conrelid = 'public.appointments'::regclass
          and contype = 'c'
          and pg_get_constraintdef(oid) ~* '\mstatus\M'
          and pg_get_constraintdef(oid) !~* 'payment_status'
          and pg_get_constraintdef(oid) ~* 'CONFIRMED'
    loop
        execute format('alter table public.appointments drop constraint %I', c.conname);
        had_check := true;
    end loop;

    if had_check then
        alter table public.appointments
            add constraint appointments_status_check
            check (status in ('PENDING', 'CONFIRMED', 'RESCHEDULED', 'CHECKED_IN', 'IN_PROGRESS',
                              'COMPLETED', 'CANCELLED', 'NO_SHOW', 'EXPIRED'))
            not valid;
    end if;
end;
$$;

-- ============================================================================
-- 2. APPOINTMENT_PAYMENTS: refund fields (written by the server only)
-- ============================================================================
alter table public.appointment_payments
    add column if not exists refund_status text null,
    add column if not exists paypal_refund_id text null,
    add column if not exists refund_amount numeric(10,2) null,
    add column if not exists refund_requested_at timestamptz null,
    add column if not exists refunded_at timestamptz null,
    add column if not exists refunded_by uuid null,
    add column if not exists refund_failure_reason text null,
    -- Bumped after a definite PayPal rejection so the next try uses a new
    -- PayPal-Request-Id (PayPal replays the stored answer for a reused id).
    add column if not exists refund_attempts int not null default 0;

alter table public.appointment_payments drop constraint if exists appointment_payments_refund_status_check;
alter table public.appointment_payments
    add constraint appointment_payments_refund_status_check
    check (refund_status is null or refund_status in ('REQUESTED', 'PENDING', 'COMPLETED', 'FAILED'));

-- ============================================================================
-- 3. Helpers
-- ============================================================================

-- Clinic staff who may reschedule or cancel for an owner (same roles the app
-- treats as staff, Roles.isStaff: head_vet, vet, clinical_staff + legacy).
create or replace function public.is_clinic_staff()
returns boolean
language sql
stable
security definer
set search_path = public
as $$
    select exists (
        select 1 from public.profiles
        where id = auth.uid()
          and role in ('head_vet', 'vet', 'clinical_staff', 'branch_manager', 'nurse', 'assistant_vet')
    );
$$;

revoke all on function public.is_clinic_staff() from public, anon;
grant execute on function public.is_clinic_staff() to authenticated;

-- 4:45 PM Manila on a date, the moment a booking for that date expires.
create or replace function public.appointment_cutoff(p_date date)
returns timestamptz
language sql
stable
as $$
    select (p_date + time '16:45') at time zone 'Asia/Manila';
$$;

-- Marks the captured PayPal payment of a cancelled EXPIRED booking for refund.
-- Internal: called only by the functions below.
create or replace function public.request_appointment_refund(p_appointment_id uuid)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
    update public.appointments
       set payment_status = 'REFUND_REQUESTED'
     where id = p_appointment_id
       and payment_status = 'PAID';

    update public.appointment_payments
       set refund_status = 'REQUESTED',
           refund_requested_at = coalesce(refund_requested_at, now()),
           refund_failure_reason = null
     where appointment_id = p_appointment_id
       and status = 'CAPTURED'
       and coalesce(refund_status, 'REQUESTED') in ('REQUESTED', 'FAILED');
end;
$$;

revoke all on function public.request_appointment_refund(uuid) from public, anon, authenticated;

-- ============================================================================
-- 4. BEFORE UPDATE guard: EXPIRED and the new columns are function-only
--    "appointments_01_..." runs after appointments_00_payment_guard.
-- ============================================================================
create or replace function public.appointments_expiry_guard()
returns trigger
language plpgsql
security invoker
set search_path = public
as $$
begin
    -- SECURITY DEFINER functions (owner postgres) and the service role.
    if public.is_payment_server() then
        return new;
    end if;

    if new.status is distinct from old.status
       and (new.status = 'EXPIRED' or old.status = 'EXPIRED') then
        raise exception 'USE_RESCHEDULE_OR_CANCEL'
            using errcode = 'P0021',
                  hint = 'Expired bookings change only through reschedule_appointment() or cancel_expired_appointment().';
    end if;

    if new.expired_at is distinct from old.expired_at
       or new.reschedule_deadline is distinct from old.reschedule_deadline
       or new.reschedule_count is distinct from old.reschedule_count
       or new.previous_appointment_date is distinct from old.previous_appointment_date
       or new.cancellation_reason is distinct from old.cancellation_reason then
        raise exception 'EXPIRY_FIELDS_READ_ONLY'
            using errcode = 'P0022';
    end if;

    return new;
end;
$$;

drop trigger if exists appointments_01_expiry_guard on public.appointments;
create trigger appointments_01_expiry_guard
    before update on public.appointments
    for each row execute function public.appointments_expiry_guard();

-- ============================================================================
-- 5. Daily limit: EXPIRED rows free their slot
--    Same as 20261206180000 except: EXPIRED is not counted, and a row coming
--    back from CANCELLED or EXPIRED (or changing date) is re-checked.
--    The trigger already fires on UPDATE OF appointment_date, status, so a
--    reschedule (new date + status PENDING) is checked under the same lock.
-- ============================================================================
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
    if new.status in ('CANCELLED', 'EXPIRED') then
        return new;
    end if;

    if tg_op = 'UPDATE'
       and new.appointment_date = old.appointment_date
       and old.status not in ('CANCELLED', 'EXPIRED') then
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
      and status not in ('CANCELLED', 'EXPIRED')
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
      and status not in ('CANCELLED', 'EXPIRED');
    return taken;
end;
$$;

revoke all on function public.appointment_slots_taken(date) from public, anon;
grant execute on function public.appointment_slots_taken(date) to authenticated;

-- ============================================================================
-- 6. expire_overdue_appointments()
--    Deterministic and idempotent, so any signed-in user may call it (the app
--    calls it before loading appointment lists). Returns
--    {"expired": n, "cancelled": m}.
--    expired_at is the 4:45 PM cut-off itself and the deadline is 7 days after
--    it, so a late run (no pg_cron) never gives extra days.
-- ============================================================================
create or replace function public.expire_overdue_appointments()
returns jsonb
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
    n_expired int := 0;
    n_cancelled int := 0;
    lapsed record;
begin
    update public.appointments
       set status = 'EXPIRED',
           expired_at = public.appointment_cutoff(appointment_date),
           reschedule_deadline = public.appointment_cutoff(appointment_date) + interval '7 days'
     where status in ('PENDING', 'CONFIRMED', 'RESCHEDULED')
       and payment_status <> 'UNPAID'
       and public.appointment_cutoff(appointment_date) <= now();
    get diagnostics n_expired = row_count;

    for lapsed in
        update public.appointments
           set status = 'CANCELLED',
               cancellation_reason = 'Not rescheduled within 7 days'
         where status = 'EXPIRED'
           and reschedule_deadline is not null
           and reschedule_deadline < now()
        returning id
    loop
        perform public.request_appointment_refund(lapsed.id);
        n_cancelled := n_cancelled + 1;
    end loop;

    return jsonb_build_object('expired', n_expired, 'cancelled', n_cancelled);
end;
$$;

revoke all on function public.expire_overdue_appointments() from public, anon;
grant execute on function public.expire_overdue_appointments() to authenticated, service_role;

-- ============================================================================
-- 7. reschedule_appointment(p_appointment_id, p_new_date)
--    Errors (message text, the app matches on it):
--      NOT_FOUND (P0020), NOT_ALLOWED (P0023), NOT_EXPIRED (P0024),
--      EXPIRED_DEADLINE_PASSED (P0025), INVALID_DATE (P0026),
--      DAILY_LIMIT_REACHED (P0010, from the trigger).
-- ============================================================================
create or replace function public.reschedule_appointment(p_appointment_id uuid, p_new_date date)
returns public.appointments
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
    appt public.appointments;
    tomorrow date := (now() at time zone 'Asia/Manila')::date + 1;
begin
    perform public.expire_overdue_appointments();

    select * into appt from public.appointments where id = p_appointment_id for update;
    if not found then
        raise exception 'NOT_FOUND' using errcode = 'P0020';
    end if;

    if not (appt.owner_id::text = auth.uid()::text or public.is_clinic_staff()) then
        raise exception 'NOT_ALLOWED' using errcode = 'P0023';
    end if;

    if appt.status = 'CANCELLED' and appt.cancellation_reason = 'Not rescheduled within 7 days' then
        raise exception 'EXPIRED_DEADLINE_PASSED' using errcode = 'P0025';
    end if;
    if appt.status <> 'EXPIRED' then
        raise exception 'NOT_EXPIRED' using errcode = 'P0024';
    end if;
    if appt.reschedule_deadline is not null and now() > appt.reschedule_deadline then
        raise exception 'EXPIRED_DEADLINE_PASSED' using errcode = 'P0025';
    end if;
    if p_new_date is null or p_new_date < tomorrow then
        raise exception 'INVALID_DATE'
            using errcode = 'P0026', hint = 'Choose tomorrow or a later date.';
    end if;

    -- The daily-limit trigger fires on this update (date and status change)
    -- and raises DAILY_LIMIT_REACHED if the new date is full.
    update public.appointments
       set previous_appointment_date = appt.appointment_date,
           appointment_date = p_new_date,
           status = 'PENDING',
           confirmed_by = null,
           reschedule_count = appt.reschedule_count + 1,
           expired_at = null,
           reschedule_deadline = null
     where id = p_appointment_id
    returning * into appt;

    return appt;
end;
$$;

revoke all on function public.reschedule_appointment(uuid, date) from public, anon;
grant execute on function public.reschedule_appointment(uuid, date) to authenticated;

-- ============================================================================
-- 8. cancel_expired_appointment(p_appointment_id)
--    Owner of the booking or clinic staff. A PAID booking becomes
--    REFUND_REQUESTED for staff to send back through PayPal.
-- ============================================================================
create or replace function public.cancel_expired_appointment(p_appointment_id uuid)
returns public.appointments
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
    appt public.appointments;
    is_owner boolean;
begin
    perform public.expire_overdue_appointments();

    select * into appt from public.appointments where id = p_appointment_id for update;
    if not found then
        raise exception 'NOT_FOUND' using errcode = 'P0020';
    end if;

    is_owner := appt.owner_id::text = auth.uid()::text;
    if not (is_owner or public.is_clinic_staff()) then
        raise exception 'NOT_ALLOWED' using errcode = 'P0023';
    end if;
    if appt.status <> 'EXPIRED' then
        raise exception 'NOT_EXPIRED' using errcode = 'P0024';
    end if;

    update public.appointments
       set status = 'CANCELLED',
           cancellation_reason = case when is_owner
                                      then 'Cancelled by owner after missed visit'
                                      else 'Cancelled by clinic after missed visit' end
     where id = p_appointment_id;

    perform public.request_appointment_refund(p_appointment_id);

    select * into appt from public.appointments where id = p_appointment_id;
    return appt;
end;
$$;

revoke all on function public.cancel_expired_appointment(uuid) from public, anon;
grant execute on function public.cancel_expired_appointment(uuid) to authenticated;

-- ============================================================================
-- 9. pg_cron: every 15 minutes, only if the extension is enabled.
-- ============================================================================
do $$
begin
    if exists (select 1 from pg_extension where extname = 'pg_cron') then
        execute $cron$
            select cron.schedule(
                'expire-overdue-appointments',
                '*/15 * * * *',
                'select public.expire_overdue_appointments()'
            )
        $cron$;
    end if;
end;
$$;

commit;

-- Checks after running:
-- select public.expire_overdue_appointments();
-- select id, appointment_date, status, expired_at, reschedule_deadline, payment_status
--   from public.appointments where status in ('EXPIRED') or payment_status like 'REFUND%';
-- select tgname from pg_trigger where tgrelid = 'public.appointments'::regclass and not tgisinternal;
-- select * from cron.job where jobname = 'expire-overdue-appointments';  -- only with pg_cron
