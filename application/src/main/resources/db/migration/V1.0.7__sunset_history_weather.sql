-- The weather behind the score for a sunset or sunrise on a day already past, one
-- row per grid cell, event and local day. Laid out like sunset_weather, which holds
-- the forecast for the days to come.
--
-- A past day's weather never changes, so rows are kept for good and never
-- refetched, unless the configured models change. Rows are only made for days
-- somebody has asked about, so the table stays small.
create table sunset_history_weather (
    lat_tenths  integer     not null,
    lon_tenths  integer     not null,
    event       text        not null,
    date        date        not null,
    fetched_at  timestamptz not null,
    models      text        not null,
    forecast    jsonb       not null,
    path        jsonb       not null,
    aerosols    jsonb,
    primary key (lat_tenths, lon_tenths, event, date)
);

comment on column sunset_history_weather.date is
    'The local day at the cell that the sunset or sunrise is on.';
comment on column sunset_history_weather.models is
    'Comma-separated weather models the responses were fetched for; a row fetched for a different list is treated as stale.';

-- The same for the map overlay: one row per lattice point and past day, laid out
-- like sunset_map_weather and kept for good like the rows above. The weather at a
-- point is the same for the sunset and the sunrise, so one row serves both.
create table sunset_map_history_weather (
    lat_hundredths  integer     not null,
    lon_hundredths  integer     not null,
    date            date        not null,
    fetched_at      timestamptz not null,
    model           text        not null,
    forecast        jsonb       not null,
    primary key (lat_hundredths, lon_hundredths, date)
);

comment on column sunset_map_history_weather.date is
    'The local day at the point that the scores are for.';
comment on column sunset_map_history_weather.model is
    'The weather model the forecast was fetched for; a row fetched for a different one is treated as stale.';
