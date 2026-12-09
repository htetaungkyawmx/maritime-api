-- Ship positions broadcast over AIS, loaded from files, to tell ships that report themselves from "dark" ones.
create table ais_import (
    id          uuid primary key,
    filename    text not null,
    positions   integer not null,
    skipped     integer not null,
    ships       integer not null,
    first_at    timestamptz,
    last_at     timestamptz,
    min_lat     double precision,
    min_lon     double precision,
    max_lat     double precision,
    max_lon     double precision,
    imported_by text not null,
    created_at  timestamptz not null
);

create table ais_position (
    mmsi        bigint not null,
    seen_at     timestamptz not null,
    lat         double precision not null,
    lon         double precision not null,
    sog_kn      double precision,
    cog_deg     double precision,
    heading_deg double precision,
    name        text,
    ship_type   text,
    import_id   uuid not null references ais_import on delete cascade,
    -- the same report loaded twice is kept once
    primary key (mmsi, seen_at)
);
create index on ais_position (seen_at);

alter table alert add column kind text not null default 'HAZARD' check (kind in ('HAZARD', 'DARK_VESSEL'));
-- one "no AIS" alert per vessel, however often it is checked
create unique index on alert (detection_id) where kind = 'DARK_VESSEL';
