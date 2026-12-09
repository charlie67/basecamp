-- Peaks from OpenStreetMap, for the summits layer. Fetched from Overpass a tile at a
-- time and kept, as peaks barely change, so moving the map round an area already
-- seen asks nothing of Overpass.
create table summit (
    osm_id               bigint           primary key,
    lat                  double precision not null,
    lon                  double precision not null,
    name                 text,
    elevation_m          double precision,
    elevation_estimated  boolean          not null default false
);

create index summit_lat_lon on summit (lat, lon);

comment on column summit.elevation_m is
    'From the peak''s ele tag, or where it has none, the terrain height there once the peak has been shown. Null until then.';
comment on column summit.elevation_estimated is
    'True when elevation_m came from a terrain model rather than from OpenStreetMap.';

-- Which half-degree tiles have had their peaks fetched, and when. A tile with no row,
-- or an old one, is fetched again before its peaks are shown.
create table summit_tile (
    lat_index   integer     not null,
    lon_index   integer     not null,
    fetched_at  timestamptz not null,
    primary key (lat_index, lon_index)
);

-- The weather behind the summits, one row per twentieth-of-a-degree cell, as Open-Meteo
-- sent it: the ground's own weather and that at the pressure levels around the summits
-- in the cell, which each summit's is worked out from at its own height.
create table summit_weather (
    lat_hundredths  integer     not null,
    lon_hundredths  integer     not null,
    fetched_at      timestamptz not null,
    model           text        not null,
    forecast        jsonb       not null,
    primary key (lat_hundredths, lon_hundredths)
);

comment on column summit_weather.model is
    'The weather model the forecast was fetched for; a row fetched for a different one is treated as stale.';

-- Areas whose peaks are fetched ahead of being looked at, as added on the site. Their
-- tiles are kept fresh in the background; anywhere else is fetched when first viewed.
create table summit_preload_area (
    id          bigint generated always as identity primary key,
    name        text             not null,
    south       double precision not null,
    west        double precision not null,
    north       double precision not null,
    east        double precision not null,
    created_at  timestamptz      not null
);
