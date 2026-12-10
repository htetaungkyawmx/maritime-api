-- Behaviour worth a second look in ships' AIS tracks, backed by satellite pictures where there are any.
create table vessel_event (
    id          uuid primary key,
    kind        text not null check (kind in ('AIS_GAP', 'LOITERING', 'MEETING', 'POSITION_JUMP', 'IDENTITY_CHANGE')),
    mmsi        bigint not null,
    other_mmsi  bigint,
    name        text,
    started_at  timestamptz not null,
    ended_at    timestamptz not null,
    lat         double precision not null check (lat between -90 and 90),
    lon         double precision not null check (lon between -180 and 180),
    confidence  double precision not null check (confidence between 0 and 1),
    explanation jsonb not null,
    created_at  timestamptz not null
);
-- the same behaviour found again, when the same AIS is loaded or analysed twice, is kept once
create unique index on vessel_event (kind, mmsi, started_at, coalesce(other_mmsi, 0));
create index on vessel_event (mmsi, started_at);
create index on vessel_event (other_mmsi) where other_mmsi is not null;
create index on vessel_event (started_at);

-- an alert is about something seen in a picture, or about behaviour in a track
alter table alert alter column detection_id drop not null;
alter table alert add column event_id uuid references vessel_event on delete cascade;
alter table alert drop constraint alert_kind_check;
alter table alert add constraint alert_kind_check check (kind in ('HAZARD', 'DARK_VESSEL', 'SUSPICIOUS'));
alter table alert add constraint alert_about_something check (detection_id is not null or event_id is not null);
create unique index on alert (event_id) where event_id is not null;
