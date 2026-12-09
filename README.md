# Maritime API

The backend of the maritime safety dashboard. It brings in real satellite radar pictures, finds ships and hazards
in them, checks every ship against AIS to flag ships that do not report themselves, predicts where objects drift,
and raises alerts.

> **Not a trained AI model yet.** Ships in satellite radar are found with CFAR, the standard method in operational
> ship detection; other objects and oil slicks are found with rules on brightness, size and shape. Drift uses a
> simple wind-and-current model. Check results before acting on them, and do not use this for real rescue
> decisions until it has been validated.

## Real data it uses

| Data | Source | Notes |
|---|---|---|
| Radar pictures | Sentinel-1 (Copernicus, ESA), terrain-corrected (RTC), from [Microsoft Planetary Computer](https://planetarycomputer.microsoft.com/dataset/sentinel-1-rtc) | Free, no account. 10 m pixels, through cloud, day and night. Each place every few days, about a day after it is taken. Credit: "Contains modified Copernicus Sentinel data [year]". |
| AIS ship positions | [Danish Maritime Authority](https://www.dma.dk/safety-at-sea/navigational-information/ais-data) ([files](http://aisdata.ais.dk/)) | Free, Danish waters only. One ZIP per day, about 600 MB. Fetched for one picture at a time; only ships near it are kept. |
| AIS ship positions | Your own CSV or ZIP | NOAA MarineCadastre and Danish files work as they are. For other places, from your AIS provider. |
| Wind, waves, currents | [Open-Meteo](https://open-meteo.com/) | CC BY 4.0. The free service is for non-commercial use only. |
| Coastline | The earth-lands-500m map of the geo-maps project, packed by [tools/build_coastline.py](tools/build_coastline.py) | About 500 m accurate: harbours and piers are often missing. |

### What it found on real pictures

Single checks, not a validation:

- **Singapore Strait off Changi, 8 Dec 2026 11:24 UTC** (Sentinel-1D, 22 km × 18 km): 169 objects, almost all of them
  ships at anchor or in the traffic lanes. There is no free AIS history for Singapore, so they could not be checked.
- **Skagen, Denmark, 6 Dec 2026 16:53 UTC** (Sentinel-1D, 24 km × 22 km), with the Danish authority's AIS for that hour:
  26 ships found, and 8 smaller returns. All 11 large, bright ones (28 dB or more above the sea) matched an AIS ship, 30 to 440 m from its
  reported position. Of the 15 fainter ones, 6 matched and 9 did not: small boats that need not carry AIS, a barge
  next to a tug, objects in Skagen harbour, or false alarms. That is what operators review.

## Run

Needs Java 21, Maven and PostgreSQL.

```bash
createdb maritime
```

```bash
mvn spring-boot:run
```

The first run creates the tables. The API is listed at <http://localhost:8080/swagger-ui.html>; sign in to the
dashboard first to try it there.

## Sign in

A new database gets one account, `root`, with a random password written to `data/first-login.txt`.

| Endpoint | What it does |
|---|---|
| `POST /auth/login` | Signs in with `username` and `password` (form) |
| `GET /auth/me` | Who is signed in |
| `POST /auth/logout` | Signs out |

Every `POST` and `PATCH` must send the value of the `XSRF-TOKEN` cookie back in an `X-XSRF-TOKEN` header.

## Tests

The tests empty every table, so they use a database of their own. They never call outside services.

```bash
createdb maritime_test
```

```bash
mvn test
```

## How it works

1. Find pictures of an area: `GET /sentinel/scenes?bbox=minLon,minLat,maxLon,maxLat&days=14`
2. Bring one in: `POST /sentinel/imports` with `{"sceneId", "minLon", "minLat", "maxLon", "maxLat"}`. The area is cut
   out at 10 m per pixel, at most 20 km across. Or upload your own picture with `POST /images`.
3. Analyse it: `POST /jobs` with `{"imageId"}` returns a job at once; ask `GET /jobs/{id}` until it is `SUCCEEDED`.
4. Get the results: `GET /detections?imageId=...`
5. Check the ships against AIS: in Danish waters `POST /images/{id}/ais/danish`; anywhere else upload a file with
   `POST /ais`. Then `GET /images/{id}/ais`. Ships with no AIS raise alerts.

## API

Every path starts with `/api/v1`.

| Endpoint | What it does |
|---|---|
| `GET /sentinel/scenes?bbox=&days=` | Sentinel-1 pictures of the area from the last `days` days (1 to 60), newest first, with how much of the area each covers |
| `POST /sentinel/imports` | Cuts the area out of one picture and adds it as an image |
| `POST /images` | Uploads a picture (GeoTIFF, PNG, JPG) |
| `GET /images`, `GET /images/{id}` | Pictures |
| `GET /images/{id}/preview` | A small PNG to lay on the map; radar is shown in decibels |
| `POST /jobs` | Analyses a picture |
| `GET /jobs/{id}` | Whether a job is done, and how long it took |
| `POST /searches` | Searches a picture by text or by example pictures (up to 5) |
| `GET /detections` | Results as GeoJSON |
| `GET /detections/{id}` | One result |
| `PATCH /detections/{id}` | An operator marks a result `CONFIRMED` or `REJECTED` |
| `POST /detections/{id}/drift` | Predicts where the object drifts, up to 72 hours |
| `GET /detections/{id}/drift` | Earlier predictions |
| `GET /detections/{id}/sea?at=now` | Wind, waves, current, water and air temperature and visibility at the object (Open-Meteo; by default at the time the picture was taken; cached 30 minutes) |
| `GET /detections/{id}/closeup?size=320&color=ff7a3d` | The picture around the object, enlarged, with corner marks and a scale bar (PNG) |
| `POST /ais` | Loads AIS positions from a CSV or ZIP (`file`), then checks the pictures they reach for dark vessels |
| `POST /images/{id}/ais/danish` | Fetches the Danish Maritime Authority's AIS for the hour around the picture; takes a few minutes |
| `GET /ais` | AIS files loaded |
| `GET /images/{id}/ais` | Each ship in the picture with its AIS verdict (`MATCHED`, `DARK`, `NO_AIS_DATA`), and the AIS ships in the picture |
| `GET /alerts` | Alerts (`kind`: `HAZARD` or `DARK_VESSEL`) |
| `POST /alerts/{id}/ack` | Marks an alert as seen |
| `GET /reports/{imageId}` | A report on one picture |
| `GET /metrics` | Processing times and false-alarm rate |

Alerts as they happen: WebSocket at `ws://localhost:8080/ws/alerts`

`GET /detections` filters: `bbox=minLon,minLat,maxLon,maxLat`, `lat` + `lon` + `radiusKm`, `label`,
`minConfidence`, `status`, `jobId`, `imageId`, `from`, `to`, `limit`

**Note:** GeoJSON coordinates are `[lon, lat]`. Wind is the direction it comes **from** (`windFromDeg`); current
is the direction it flows **toward** (`currentTowardDeg`).

## Detection

| `AI_ENGINE` | What it does |
|---|---|
| `rules` (default) | Satellite radar: [SarShipDetector](src/main/java/com/mdt/maritime/ai/SarShipDetector.java). Close-ups and optical pictures: [RuleBasedDetector](src/main/java/com/mdt/maritime/ai/RuleBasedDetector.java). |
| `mock` | Random results, for tests |

**Satellite radar** (sensor `SAR`, pixels of 5 m or more, such as Sentinel-1):

- Each pixel is compared, in decibels, with the sea in a ring 300 to 900 m around it (CFAR). It is a ship candidate
  if it is at least 5 standard deviations and 9 dB brighter. A single pixel must be 15 dB brighter. Comparing with
  the sea close by means that wind, rain and the radar's viewing angle, which change the sea's brightness across a
  picture, do not matter.
- Land and 800 m along the coast are left out: coasts, harbours and piers are bright in radar too.
- Bright ships smear into a cross of sidelobes. A return 13 dB fainter than a ship within 1.2 km of it is taken as
  that ship's sidelobe.
- Size is measured on the pixels within 15 dB of the brightest, less the radar's 20 m blur.
- 15 m long or more: `vessel`. Smaller: `unknown_object` (a small boat, a buoy or something else too small to tell
  apart), at most 65% confidence, below the 70% alert level.
- Confidence grows with brightness: 55% at 9 dB above the sea, 97% at 25 dB or more.
- Dark, smooth patches of 0.02 km² or more, 5 standard deviations darker than the sea: `oil_spill`. Calm water in
  low wind looks the same.

**Close-ups** (pixels under 5 m, or optical pictures): bright objects are sorted by size and shape:

| Length | Length ÷ width | Label |
|---|---|---|
| Up to 8 m | Under 2.5 | `life_raft` |
| Up to 20 m | 2.5 or more | `container` |
| Up to 25 m | Under 2.5 | `capsized_boat` |
| Over 25 m | 3 or more | `vessel` (no alert) |
| Anything else | | `unknown_object` |
| Dark patch over 0.02 km² | | `oil_spill` |

[DemoScene.java](src/test/java/com/mdt/maritime/ai/DemoScene.java) makes a synthetic close-up with each kind of
object, for the tests.

**To plug in a trained model**, write a class that implements
[AiEngine.java](src/main/java/com/mdt/maritime/ai/AiEngine.java), for example one that calls a Python service over
HTTP. Nothing else needs to change.

## Dark vessels (AIS)

Ships broadcast their position over AIS. [AisMatcher.java](src/main/java/com/mdt/maritime/ais/AisMatcher.java) checks
each `vessel` in a picture against where the AIS ships were when the picture was taken:

- From AIS reports up to 60 minutes either side, it works out where each ship was at that moment: between two
  reports it interpolates; with a report on one side only, it moves the ship on or back by its speed and course.
- How close is close enough grows with how much is guessed: 250 m, plus 10 to 15% of the distance estimated, plus,
  in radar, the shift that a moving ship's Doppler effect causes (115 s × speed, at most 1 km). Never more than 3 km.
- Each AIS ship explains one ship in the picture, the nearest first.
- A ship with no AIS ship close enough is `DARK` and raises one MEDIUM alert. The explanation names the nearest AIS
  ship, says when that is a tug that may be towing it, and names an oil slick within 5 km.
- With no AIS data for the place and time, the verdict is `NO_AIS_DATA`: nothing is called dark.
- AIS ships that should be in the picture but are not found are listed too: `NOT_SEEN` (the AIS may be false), or
  `NEAR_SHORE` where the detector does not look (800 m from the coast in satellite radar, 300 m in close-ups).

AIS files need MMSI, time, latitude and longitude columns. Times without a zone are read as UTC. Only ships are
kept: aids to navigation, search and rescue aircraft, distress beacons and coast stations are left out. Pictures are
checked again after every analysis and every AIS load.

**Danish AIS** (`POST /images/{id}/ais/danish`): the authority's day file is read as it downloads, and only positions
within 0.2° of the picture and an hour of it are kept; nothing else is stored. A picture near midnight reads both
days. The import counts as covering that whole area and hour, so a ship with no AIS there is dark, not unknown.

## Drift

With `{"hours": 24}` only, `POST /detections/{id}/drift` takes hourly wind and current from
[Open-Meteo](https://open-meteo.com/): first at the starting point, then again every 8 km along the track, up to 4
times. Give all four wind and current values to use them as constant instead. `conditionsSource` says where they came
from. Without Open-Meteo the answer is `503`.

[DriftEnsemble](src/main/java/com/mdt/maritime/drift/DriftEnsemble.java) also runs 500 tracks with wind, current,
leeway and starting point varied within their likely error. For every hour it gives the **smallest areas holding
50% and 90% of the runs** (`spread.hours[].zone50/zone90`, km²) and the share of runs that reached the shore. The
dashboard draws them as a cloud that can be played at ×1, ×2 and ×4. Reports leave `spread` out because it is large.

### Checked against real drifting buoys

[DriftHindcast.java](src/test/java/com/mdt/maritime/drift/DriftHindcast.java) predicts from 248 starts of 41 NOAA
[Global Drifter Program](https://www.aoml.noaa.gov/phod/gdp/) buoys in the western Pacific and eastern Indian Ocean
(15°S–25°N, 90–150°E, September–October 2022, hourly positions) with the same code the server uses, and compares
with where each buoy really went. A buoy with its drogue (a sea anchor 15 m down) moves with the water; one that has
lost it floats at the surface like a person in the water, so it is predicted as `person`. Wind is Open-Meteo's
archive of past forecasts, current the same marine model the server uses. 208 starts got an answer from Open-Meteo.

| After | Buoy moved | Prediction off by (median) | "Stays where seen" off by | Area for 90% held the buoy | Area for 50% held it |
|---|---|---|---|---|---|
| 6 h | 7 km | 4 km | 7 km | 88% | 47% |
| 12 h | 13 km | 7 km | 13 km | 88% | 52% |
| 24 h | 25 km | 14 km | 25 km | 89% | 54% |
| 48 h | 48 km | 26 km | 48 km | 89% | 55% |

- The predicted track is off by about half the distance moved, and beats "it stays where it was seen" in 7 or 8
  starts out of 10. Most of the error is the forecast current, which is often wrong by 0.1–0.3 m/s for days.
- **Before this check the areas were far too small**: the 90% area held the buoy only about half the time and the
  "search radius" about 3 times in 10. The error sizes were then fitted on every other start and checked on the
  others: the 90% area now holds the buoy 87–90% of the time there (was 52–57%), the 50% area 41–56% (was 16–22%).
  The search radius grows by 0.3 m/s instead of 0.1 and now holds the buoy about 9 times in 10.
- The price is size: after 24 h half the runs lie within about 700 km² and nine tenths within about 2,400 km².
- For buoys without drogue a leeway of 0.5–1% of wind fitted best, close to the 1.2% used for a person; for those
  with drogue 0%, as expected.
- Only one region and season, far from coasts. Near coasts, in straits like Singapore's and in storms the errors
  may be larger. Not tested for a real rescue.

To run it again, download tracks from `https://erddap.aoml.noaa.gov/gdp/erddap/tabledap/drifter_hourly_qc.csv`
(columns `ID,time,latitude,longitude,drogue_lost_date`, before 2022-11), then run the class with
`<tracks.csv> <out.csv> <cache-dir> [max starts] [sweep]` on the test classpath. It takes about 20 minutes because
Open-Meteo allows only so many requests a minute.

## Before putting it on a shared server

- **No HTTPS yet.** That is why only this computer can reach it (`SERVER_ADDRESS`).
- Wrong passwords are not limited yet, and there is no screen to add users.
- Drift stops at the shore (`ashoreHour`), but the coastline can be about 500 m off.
- Pictures must be GeoTIFF, PNG or JPG. NetCDF (`.nc`) is not read yet.
- **Open-Meteo's free service is for non-commercial use only.** For commercial use, buy a key, set
  `WEATHER_API_KEY` and switch both URLs to the ones starting with `customer-`. The data is CC BY 4.0: keep the
  "Open-Meteo.com" credit.
- Predicting drift sends the object's position to Open-Meteo. Set `WEATHER_ENABLED=false` to stop that.
- Current data is on an 8 km grid and less reliable near coasts. The forecast service reaches back about 3 months;
  for older pictures, give wind and current by hand.
- Searching for pictures sends the area to Microsoft Planetary Computer; fetching Danish AIS downloads about 600 MB
  per day from the Danish Maritime Authority. Set `SENTINEL_ENABLED=false` or `DANISH_AIS_ENABLED=false` to stop
  either.
- Planetary Computer cuts out at most 2048 pixels a side, which is why areas are at most 20 km across.
- It is written to run as one server.

## Settings

`DB_URL`, `DB_USER`, `DB_PASSWORD`, `PORT`, `SERVER_ADDRESS`, `UPLOAD_DIR`, `FIRST_LOGIN_FILE`, `AI_ENGINE`,
`WEATHER_ENABLED`, `WEATHER_API_KEY`, `WEATHER_FORECAST_URL`, `WEATHER_MARINE_URL`,
`SENTINEL_ENABLED`, `SENTINEL_STAC_URL`, `SENTINEL_DATA_URL`, `DANISH_AIS_ENABLED`, `DANISH_AIS_URL`
