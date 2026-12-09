create table satellite_image (
    id              uuid primary key,
    filename        text not null,
    stored_path     text not null,
    size_bytes      bigint not null,
    sensor          text not null check (sensor in ('EO', 'SAR', 'THERMAL')),
    provider        text,
    cloud_cover_pct double precision check (cloud_cover_pct between 0 and 100),
    captured_at     timestamptz not null,
    min_lon         double precision not null,
    min_lat         double precision not null,
    max_lon         double precision not null,
    max_lat         double precision not null,
    created_at      timestamptz not null,
    check (min_lon < max_lon and min_lat < max_lat)
);

create table job (
    id              uuid primary key,
    image_id        uuid not null references satellite_image,
    type            text not null check (type in ('DETECT', 'SEARCH')),
    status          text not null check (status in ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    query_text      text,
    reference_paths jsonb not null,
    error           text,
    created_at      timestamptz not null,
    started_at      timestamptz,
    finished_at     timestamptz
);
create index on job (image_id);
create index on job (status);

create table detection (
    id          uuid primary key,
    job_id      uuid not null references job,
    image_id    uuid not null references satellite_image,
    label       text not null,
    confidence  double precision not null check (confidence between 0 and 1),
    lat         double precision not null check (lat between -90 and 90),
    lon         double precision not null check (lon between -180 and 180),
    explanation jsonb not null,
    model       text not null,
    status      text not null check (status in ('UNVERIFIED', 'CONFIRMED', 'REJECTED')),
    reviewed_by text,
    review_note text,
    reviewed_at timestamptz,
    captured_at timestamptz not null,
    created_at  timestamptz not null
);
create index on detection (lat, lon);
create index on detection (captured_at);
create index on detection (image_id);
create index on detection (job_id);

create table drift_prediction (
    id                 uuid primary key,
    detection_id       uuid not null references detection,
    start_time         timestamptz not null,
    hours              integer not null,
    wind_speed_mps     double precision not null,
    wind_from_deg      double precision not null,
    current_speed_mps  double precision not null,
    current_toward_deg double precision not null,
    path               jsonb not null,
    confidence         double precision not null check (confidence between 0 and 1),
    explanation        jsonb not null,
    model              text not null,
    created_at         timestamptz not null
);
create index on drift_prediction (detection_id);

create table alert (
    id              uuid primary key,
    detection_id    uuid not null references detection,
    severity        text not null check (severity in ('HIGH', 'MEDIUM')),
    message         text not null,
    created_at      timestamptz not null,
    acknowledged_by text,
    acknowledged_at timestamptz
);
create index on alert (detection_id);

-- Great-circle distance. The only distance calculation in the system:
-- to move to PostGIS, replace this body with ST_Distance on geography.
create function distance_km(lat1 double precision, lon1 double precision,
                            lat2 double precision, lon2 double precision)
    returns double precision
    language sql immutable
as $$
    select 2 * 6371.0088 * asin(least(1.0, sqrt(
        power(sin(radians(lat2 - lat1) / 2), 2)
        + cos(radians(lat1)) * cos(radians(lat2)) * power(sin(radians(lon2 - lon1) / 2), 2)
    )))
$$;
