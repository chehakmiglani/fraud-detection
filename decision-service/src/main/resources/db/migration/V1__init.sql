-- One row per payment, forever. The primary key is what makes a retry harmless.
create table decisions (
    payment_id       text primary key,
    request_hash     text        not null,
    event_time       timestamptz not null,
    orig_account     text        not null,
    dest_account     text        not null,
    type             text        not null,
    amount_cents     bigint      not null,
    decision         text        not null check (decision in ('APPROVE', 'REVIEW', 'BLOCK')),
    score            real        not null,
    model_version    text        not null,
    reasons          jsonb       not null,
    features         jsonb       not null,
    history_available boolean    not null,
    received_at      timestamptz not null,
    decided_at       timestamptz not null
);
create index decisions_open_reviews on decisions (decided_at) where decision = 'REVIEW';

-- The audit record cannot be edited or removed through ordinary SQL.
create function refuse_change() returns trigger language plpgsql as $$
begin
    raise exception 'decisions is append-only';
end $$;
create trigger decisions_append_only before update or delete on decisions
    for each row execute function refuse_change();

-- Written in the same transaction as the decision, published to Kafka afterwards.
create table outbox (
    id         bigint generated always as identity primary key,
    payment_id text  not null,
    payload    jsonb not null
);

-- Same payment ID, different contents: never a harmless retry.
create table payment_conflicts (
    payment_id   text        not null,
    request_hash text        not null,
    payload      jsonb       not null,
    seen_at      timestamptz not null default now(),
    primary key (payment_id, request_hash)
);
