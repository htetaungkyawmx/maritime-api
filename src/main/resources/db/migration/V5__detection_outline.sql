-- The shape of what was found, as [[lon, lat], ...], so the map can draw a slick or a ship, not just a dot.
alter table detection add column outline jsonb;
