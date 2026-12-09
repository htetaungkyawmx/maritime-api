-- Wind and current can now change every hour, so they are kept as a list.
alter table drift_prediction add column conditions jsonb, add column conditions_source text;

update drift_prediction
set conditions = jsonb_build_array(jsonb_build_object(
        'windSpeedMps', wind_speed_mps, 'windFromDeg', wind_from_deg,
        'currentSpeedMps', current_speed_mps, 'currentTowardDeg', current_toward_deg)),
    conditions_source = 'Entered by the operator; held constant';

alter table drift_prediction
    alter column conditions set not null,
    alter column conditions_source set not null,
    drop column wind_speed_mps,
    drop column wind_from_deg,
    drop column current_speed_mps,
    drop column current_toward_deg;
