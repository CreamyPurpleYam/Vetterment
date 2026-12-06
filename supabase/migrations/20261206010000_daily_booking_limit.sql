-- Clinic-wide daily booking limit: at most 10 non-cancelled appointments per date.
--
-- * Counts every appointment type (Consultation, Confinement, Surgery, follow-ups).
-- * CANCELLED appointments free their slot. Every other status (PENDING, CONFIRMED,
--   RESCHEDULED, CHECKED_IN, COMPLETED, NO_SHOW) keeps it.
-- * Enforced atomically: the trigger takes a transaction-level advisory lock per
--   date before counting, so two owners booking the last slot at the same time
--   are serialized and the second one is rejected.
-- * Applies to new bookings, moving an appointment to another date (reschedule),
--   and un-cancelling an appointment.
-- * Error raised: SQLSTATE 'P0010', message 'DAILY_LIMIT_REACHED'. The app matches
--   on the message text.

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
    -- Cancelled rows never take a slot.
    if new.status = 'CANCELLED' then
        return new;
    end if;

    -- On update, only re-check when the row starts taking a slot on a date:
    -- its date changed, or it was cancelled and is being restored.
    if tg_op = 'UPDATE'
       and new.appointment_date = old.appointment_date
       and old.status <> 'CANCELLED' then
        return new;
    end if;

    -- Serialize concurrent bookings for the same date (lock released at commit).
    perform pg_advisory_xact_lock(
        hashtext('appointments_daily_limit'),
        (new.appointment_date - date '2000-01-01')
    );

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

-- Slots taken on a date, readable by any signed-in user. Pet owners can only
-- SELECT their own appointments under RLS, so the booking screen needs this
-- SECURITY DEFINER count. It returns a number only, never appointment rows.
create or replace function public.appointment_slots_taken(p_date date)
returns int
language sql
stable
security definer
set search_path = public
as $$
    select count(*)::int
    from public.appointments
    where appointment_date = p_date
      and status <> 'CANCELLED';
$$;

revoke all on function public.appointment_slots_taken(date) from public, anon;
grant execute on function public.appointment_slots_taken(date) to authenticated;
revoke all on function public.enforce_daily_booking_limit() from public, anon, authenticated;

-- Optional check after running: dates that are already over the limit
-- (existing rows are not removed; they just block further bookings that day).
-- select appointment_date, count(*) from public.appointments
-- where status <> 'CANCELLED' group by 1 having count(*) > 10;
