create table app_user (
    username      text primary key,
    password_hash text not null,
    created_at    timestamptz not null default now()
);
