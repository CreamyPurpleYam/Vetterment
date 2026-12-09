alter table public.appointment_payments
    add column capture_started boolean not null default false;

-- Reserve a single order before calling PayPal. Keep the reservation on ambiguous
-- failures so retries use the same order and PayPal request ID.
create unique index appointment_payments_capture_reservation
    on public.appointment_payments (appointment_id)
    where capture_started;

-- Reserve existing captures and payments already flagged for reconciliation.
with reserved as (
    select distinct on (appointment_id) id
      from public.appointment_payments
     where status in ('CAPTURED', 'NEEDS_REVIEW')
     order by appointment_id, (status = 'CAPTURED') desc, created_at desc, id
)
update public.appointment_payments as p
   set capture_started = true
  from reserved
 where p.id = reserved.id;

create function public.confirm_paypal_booking(
    p_order_id text, p_environment text, p_capture_id text, p_payer_email text
)
returns boolean
language plpgsql
security invoker
set search_path = ''
as $$
declare
    payment public.appointment_payments%rowtype;
begin
    select * into payment
      from public.appointment_payments
     where paypal_order_id = p_order_id and environment = p_environment
       and capture_started
     for update;
    if not found then
        return false;
    end if;
    if payment.status = 'CAPTURED' then
        if payment.paypal_capture_id is distinct from p_capture_id then
            return false;
        end if;
        if exists (
            select 1 from public.appointments
             where id = payment.appointment_id and payment_status = 'PAID'
        ) then
            return true;
        end if;
    elsif payment.status <> 'CREATED' then
        return false;
    end if;

    update public.appointments
       set payment_status = 'PAID', status = 'CONFIRMED', payment_hold_expires_at = null
     where id = payment.appointment_id and payment_status = 'UNPAID'
       and (status = 'PENDING' or (status = 'CANCELLED' and notes = 'Payment not completed'));
    if not found then
        return false;
    end if;

    update public.appointment_payments
       set status = 'CAPTURED', paypal_capture_id = p_capture_id,
           payer_email = p_payer_email, captured_at = now(), failure_reason = null
     where id = payment.id;
    return true;
end;
$$;

revoke all on function public.confirm_paypal_booking(text, text, text, text) from public, anon, authenticated;
grant execute on function public.confirm_paypal_booking(text, text, text, text) to service_role;

alter table public.appointments drop constraint appointments_payment_status_check;
alter table public.appointments add constraint appointments_payment_status_check
    check (payment_status in ('NOT_REQUIRED', 'UNPAID', 'PAID', 'REFUND_REQUESTED', 'REFUNDED', 'SANDBOX'));

create table public.paypal_live_cutover (
    completed boolean primary key default false
);
insert into public.paypal_live_cutover (completed) values (false);
alter table public.paypal_live_cutover enable row level security;
revoke all on public.paypal_live_cutover from public, anon, authenticated, service_role;
grant select on public.paypal_live_cutover to service_role;

-- Run explicitly at cutover, with checkout and booking paused. At that point
-- unpaid holds without a payment row also belong to the pre-Live period.
create function public.retire_paypal_sandbox_bookings()
returns bigint
language plpgsql
security invoker
set search_path = ''
as $$
declare
    retired bigint;
begin
    lock table public.appointment_payments in share row exclusive mode;
    if (select completed from public.paypal_live_cutover) then
        return 0;
    end if;
    if exists (select 1 from public.appointment_payments where environment = 'live') then
        raise exception 'Sandbox cutover must run before the first Live order';
    end if;

    update public.appointments as a
       set payment_status = 'SANDBOX',
           payment_hold_expires_at = null,
           status = case when a.status in ('PENDING', 'CONFIRMED', 'EXPIRED', 'CHECKED_IN')
                                or (a.appointment_date >= current_date and a.status <> 'CANCELLED')
                         then 'CANCELLED' else a.status end,
           cancellation_reason = case when a.status in ('PENDING', 'CONFIRMED', 'EXPIRED', 'CHECKED_IN')
                                           or (a.appointment_date >= current_date and a.status <> 'CANCELLED')
                                      then 'PayPal Sandbox booking retired' else a.cancellation_reason end
     where (a.payment_status = 'UNPAID' and a.status in ('PENDING', 'CANCELLED', 'EXPIRED'))
        or (a.payment_status in ('PAID', 'REFUND_REQUESTED', 'REFUNDED')
            and exists (
                select 1 from public.appointment_payments as p
                 where p.appointment_id = a.id and p.environment = 'sandbox'
            ));
    get diagnostics retired = row_count;
    update public.paypal_live_cutover set completed = true;
    return retired;
end;
$$;

revoke all on function public.retire_paypal_sandbox_bookings() from public, anon, authenticated, service_role;
