# Maritime API

The backend of the maritime safety dashboard. It brings in real, free satellite pictures (radar, optical and
thermal), finds ships and hazards in them, finds what an operator describes in words or shows in an example picture,
checks every ship against AIS to flag ships that do not report themselves, finds suspicious behaviour in ships' AIS
tracks backed by the pictures, predicts where objects drift, and raises alerts.

> **No model trained for this project.** Ships are found with CFAR, the standard method in operational ship
> detection, on radar, optical and thermal pictures alike; other objects and oil slicks with rules on brightness,
> size and shape. Search by description or example uses RemoteCLIP, a published model, as it is. Drift uses a
> wind-and-current model checked against real drifting buoys. Check results before acting on them, and do not use
> this for real rescue decisions until it has been validated at sea.

## Real data it uses

| Data | Source | Notes |
|---|---|---|
| Radar pictures | Sentinel-1 (Copernicus, ESA), terrain-corrected (RTC), from [Microsoft Planetary Computer](https://planetarycomputer.microsoft.com/dataset/sentinel-1-rtc) | Free, no account. 10 m pixels, through cloud, day and night. Each place every few days, about a day after it is taken. Credit: "Contains modified Copernicus Sentinel data [year]". |
| Optical pictures | Sentinel-2 L2A true colour (Copernicus, ESA), from [Microsoft Planetary Computer](https://planetarycomputer.microsoft.com/dataset/sentinel-2-l2a) | Free, no account. 10 m pixels, by day; clouds hide the sea. Each place every 5 days. Same credit as Sentinel-1. |
| Thermal pictures | Landsat 8 and 9 Collection 2 surface temperature, band 10 (USGS), from [Microsoft Planetary Computer](https://planetarycomputer.microsoft.com/dataset/landsat-c2-l2) | Free, public domain. Measured at 100 m, delivered at 30 m. Each place every 8 days. Kelvin = value × 0.00341802 + 149. |
| Search by words or pictures | [RemoteCLIP](https://github.com/ChenDelong1999/RemoteCLIP) ViT-B-32 | Apache-2.0. Runs on this computer through [ai-service](ai-service/README.md); optional. |
| AIS ship positions | [Danish Maritime Authority](https://www.dma.dk/safety-at-sea/navigational-information/ais-data) ([files](http://aisdata.ais.dk/)) | Free, Danish waters only. One ZIP per day, about 600 MB. Fetched for one picture at a time, or a whole day for one area; only ships there are kept. |
| AIS ship positions | Your own CSV or ZIP | NOAA MarineCadastre and Danish files work as they are. For other places, from your AIS provider. |
| Wind, waves, currents | [Open-Meteo](https://open-meteo.com/) | CC BY 4.0. The free service is for non-commercial use only. |
| Coastline | The earth-lands-500m map of the geo-maps project, packed by [tools/build_coastline.py](tools/build_coastline.py) | About 500 m accurate: harbours and piers are often missing. |
| Ports, for naming port calls | Harbours and towns from [GeoNames](https://www.geonames.org/) (Denmark, Singapore, Malaysia) and every [UN/LOCODE](https://unece.org/trade/uncefact/unlocode) port with a position, packed by [tools/build_ports.py](tools/build_ports.py) | GeoNames: CC BY 4.0. UN/LOCODE: free to use; positions to the nearest minute (about 1.8 km), and many ports have none. Harbour positions with no sea within 3 km are dropped. |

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

### With Docker

Only Docker is needed. Clone the `maritime-web` repository next to this folder, then:

```bash
echo "DB_PASSWORD=$(openssl rand -hex 16)" > .env
```

```bash
docker compose up --build
```

The dashboard is at <http://localhost:8081> and the API at <http://localhost:8080>, both on this computer only; set
`WEB_PORT` or `API_PORT` in `.env` if those ports are taken. The first sign-in password is in the API's data volume:

```bash
docker compose exec api cat /data/first-login.txt
```

**To let others use it over HTTPS**, point a domain at the server, open ports 80 and 443, put `DOMAIN=<the domain>`
in `.env` and add `--profile https`. [Caddy](https://caddyserver.com/) gets and renews a Let's Encrypt certificate
and passes everything to the dashboard ([Caddyfile](Caddyfile)). Sign in as `root` first and change its password.
Plain `http://` is sent on to `https://`; cookies are marked `Secure`, browsers are told to use HTTPS for a year (HSTS),
and pages cannot be framed by other sites. To try it on this computer first, use `DOMAIN=localhost` and
`HTTPS_ADDRESS=127.0.0.1`: Caddy then signs with its own certificate authority, which browsers warn about.

To search pictures by description too, put the RemoteCLIP model in `ai-service/models` (see
[ai-service/README.md](ai-service/README.md)) and add `--profile search`. In Docker it runs on the CPU: about 22 s
to search a 17 × 13 km picture, against about 5 s on a Mac's GPU outside Docker. The image is 1.4 GB.
`.env` holds the database password: never commit it.

## Sign in

A new database gets one admin, `root`, with a random password written to `data/first-login.txt`. Admins add
operators and other admins in the dashboard's Users tab. A new user, and a password an admin resets, gets a random
password shown once; everyone can then choose their own (12 characters or more) under Account, which signs out
their other sessions. Sessions are kept in PostgreSQL, so restarting the API signs no one out; one unused for 8 hours
ends (`server.servlet.session.timeout`).

| Endpoint | What it does |
|---|---|
| `POST /auth/login` | Signs in with `username` and `password` (form) |
| `GET /auth/me` | Who is signed in, and their role (`ADMIN` or `OPERATOR`) |
| `POST /auth/password` | Changes your own password: `{"currentPassword", "newPassword"}` |
| `POST /auth/logout` | Signs out |
| `GET /users` | Admins: all users |
| `POST /users` | Admins: adds `{"username", "role"}`; the answer holds its password, shown once |
| `POST /users/{username}/password` | Admins: a new random password, shown once; signs the user out |
| `DELETE /users/{username}` | Admins: removes the user and signs them out at once |

After 5 wrong passwords for one username within 15 minutes, or 50 from one address, signing in is refused with
`429` for up to 15 minutes, even with the right password. Unknown usernames count the same, so the refusal does not
tell which names exist. A wrong current password when changing it counts too.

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

1. Find pictures of an area: `GET /sentinel/scenes?bbox=minLon,minLat,maxLon,maxLat&days=14&satellite=sentinel-1`.
   `satellite` is `sentinel-1` (radar, the default), `sentinel-2` (optical) or `landsat` (thermal).
2. Bring one in: `POST /sentinel/imports` with `{"sceneId", "minLon", "minLat", "maxLon", "maxLat", "satellite"}`. The
   area is cut out at 10 m per pixel (Landsat: 30 m), at most 20 km across. Or upload your own picture with
   `POST /images`.
3. Analyse it: `POST /jobs` with `{"imageId"}` returns a job at once; ask `GET /jobs/{id}` until it is `SUCCEEDED`.
4. Get the results: `GET /detections?imageId=...`
5. Check the ships against AIS: in Danish waters `POST /images/{id}/ais/danish`; anywhere else upload a file with
   `POST /ais`. Then `GET /images/{id}/ais`. Ships with no AIS raise alerts.

## API

Every path starts with `/api/v1`.

| Endpoint | What it does |
|---|---|
| `GET /sentinel/scenes?bbox=&days=&satellite=` | Pictures of the area from the last `days` days (1 to 180), newest first, with how much of the area each covers and, for optical and thermal, how cloudy the scene is |
| `POST /sentinel/imports` | Cuts the area out of one picture and adds it as an image |
| `POST /images` | Uploads a picture (GeoTIFF, PNG, JPG) |
| `GET /images`, `GET /images/{id}` | Pictures |
| `GET /images/{id}/preview` | A small PNG to lay on the map; radar is shown in decibels |
| `POST /jobs` | Analyses a picture |
| `GET /jobs/{id}` | Whether a job is done, and how long it took |
| `POST /searches` | Searches a picture by text or by example pictures (up to 5) |
| `GET /detections` | Results as GeoJSON |
| `GET /detections/export.kml` | The same results as KML, for Google Earth, chart plotters and SAR planning tools (same filters) |
| `GET /detections/{id}` | One result |
| `PATCH /detections/{id}` | An operator marks a result `CONFIRMED` or `REJECTED` |
| `POST /detections/{id}/drift` | Predicts where the object drifts, up to 72 hours |
| `GET /detections/{id}/drift` | Earlier predictions |
| `GET /detections/{id}/drift/{driftId}/search-area?hour=&factor=&format=json\|geojson\|kml` | An IAMSAR-style search plan for one hour (default: the last): datum, E, R, square, the rectangle holding 90% of the runs, and a pattern |
| `GET /detections/{id}/sea?at=now` | Wind, waves, current, water and air temperature and visibility at the object (Open-Meteo; by default at the time the picture was taken; cached 30 minutes) |
| `GET /detections/{id}/closeup?size=320&color=ff7a3d` | The picture around the object, enlarged, with corner marks and a scale bar (PNG) |
| `POST /ais` | Loads AIS positions from a CSV or ZIP (`file`), then checks the pictures they reach for dark vessels |
| `POST /images/{id}/ais/danish` | Fetches the Danish Maritime Authority's AIS for the hour around the picture; takes a few minutes |
| `POST /ais/danish` | Fetches a whole UTC day of the authority's AIS for one area up to 100 km across (`{"day": "2026-12-06", "minLon": 10.3, "minLat": 57.45, "maxLon": 11.0, "maxLat": 57.95}`), one report per ship a minute, for ships' behaviour; about a minute |
| `GET /ais` | AIS files loaded |
| `GET /images/{id}/ais` | Each ship in the picture with its AIS verdict (`MATCHED`, `DARK`, `NO_AIS_DATA`), and the AIS ships in the picture |
| `GET /vessels?from=&to=&bbox=` | Ships in the loaded AIS with their risk score, most worth a look first |
| `GET /vessels/{mmsi}?from=&to=` | One ship's past: its track, findings, the satellite pictures that show it or not, a timeline, its risk score with reasons, a written summary, and which findings have an alert |
| `GET /vessels/{mmsi}/track.kml` | One ship's track, findings and satellite sightings as KML |
| `GET /vessels/events?from=&to=&minConfidence=` | Behaviour worth a second look, most certain first |
| `POST /vessels/events/{id}/alert` | Raises an alert for a finding however sure it is (an analyst's judgement); `204`, once only |
| `POST /vessels/analyses` | Checks all AIS in `{"from", "to", "minLon", "minLat", "maxLon", "maxLat"}` (all optional) again; also runs after each AIS load |
| `GET /alerts` | Alerts (`kind`: `HAZARD`, `DARK_VESSEL` or `SUSPICIOUS`) |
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
| `rules` (default) | Satellite radar: [SarShipDetector](src/main/java/com/mdt/maritime/ai/SarShipDetector.java). Satellite optical and thermal: [SpotDetector](src/main/java/com/mdt/maritime/ai/SpotDetector.java). Close-ups: [RuleBasedDetector](src/main/java/com/mdt/maritime/ai/RuleBasedDetector.java). Search: [VisualSearch](src/main/java/com/mdt/maritime/ai/VisualSearch.java) with RemoteCLIP, when it runs. |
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

**Satellite optical** (sensor `EO`, pixels of 5 m or more, such as Sentinel-2): the same ring test, on the strongest
of red, green and blue, because red and green hulls are as bright as the sea on average but not in their own colour.

- A ship candidate is at least 5 standard deviations and 30 levels (of 255) brighter than the sea 150 to 450 m
  around it. A difference, not a ratio: haze and sun glint lift the whole sea and shrink every ratio.
- Clouds: patches of 0.08 km² or more, 2.5 times the sea's usual brightness. The sea within 1 km of them is not
  searched, and each result says how much of the sea that was.
- Small clouds fade out over several pixels; ships have sharp edges. A spot whose largest step between neighbouring
  pixels is under half its contrast is left out. On the Singapore picture below, cloud bits scored 0.28 to 0.57 and
  ships 0.52 or more.
- Long thin streaks (500 m or more, 8 times longer than wide) are wakes or breaking waves.
- Spots closer than 120 m, or than 0.8 of the longer one's length, are one object.
- 15 m or longer: `vessel`, 55% confidence at 5 standard deviations to 95% at 45. Smaller: `unknown_object`, at most
  65%.

**Satellite thermal** (sensor `THERMAL`, such as Landsat surface temperature): spots at least 1.5 K and 5 standard
deviations warmer than the sea around them. Cloud has no temperature and is skipped. The sensor measures 100 m
squares, so a person or life raft never shows and most ships under 150 m do not either. Results are
`unknown_object`, at most 80%: "a warm spot, often a ship in the sun or its engine"; 10 K or more is "a fire, a flare
or a large engine".

**Close-ups** (pixels under 5 m): bright objects are sorted by size and shape:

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

**Search by words or example pictures** (`POST /searches`), when the [RemoteCLIP helper](ai-service/README.md) runs and
the picture is optical or thermal:

- The sea is cut into squares of 96 pixels (about 1 km on Sentinel-2), half overlapping, plus one square around each
  object the detectors found. RemoteCLIP compares each with the description and with ten ordinary scenes (open sea,
  waves, a wake, clouds, land, a coast, a harbour, a ship, a boat, an oil slick), leaving out the ones of the same
  kind as the description.
- A square is a result if the description wins against the ordinary scenes and the square stands out from the rest of
  the picture by 4 robust standard deviations (median and MAD), or by 2 where the detectors also found an object.
  That second rule is what lets "a ship" find ships in a busy strait, where ships are too common for any one to
  stand out.
- **Too small to see.** A thing must cover two pixels end to end. When the description's last noun is a person,
  a life raft, a lifeboat, a container or another thing of known size (see `MAX_SIZE_M` in
  [VisualSearch](src/main/java/com/mdt/maritime/ai/VisualSearch.java)) and the pixels are too coarse, the search
  stops at once and says which pixel size it needs: 3 m or finer for a life raft, 1 m for a person. Before this,
  "an orange life raft" on a 10 m picture gave 3 false alarms.
- **Measured size.** An object the detectors measured as larger than the thing described (plus two pixels of blur)
  is not taken for it, and neither is a square around it: a 40 m ship is not a life raft, however alike it looks.
- The result's label comes from the description's last noun, so "a cargo ship" is a `vessel`, not a `container`.
- Example pictures: squares closer to the examples than to the usual look of the picture.
- Each result says how far it stood out, what it beat and by how much, and that nothing was retrained.
- On radar, RemoteCLIP was unreliable in tests (it learnt from photos), so radar searches use the rules and keywords.

**To plug in a trained model**, write a class that implements
[AiEngine.java](src/main/java/com/mdt/maritime/ai/AiEngine.java), for example one that calls a Python service over
HTTP. Nothing else needs to change.

## Accuracy, false alarms and time

### By picture type and sea condition

[DetectorBenchmark](src/test/java/com/mdt/maritime/ai/DetectorBenchmark.java) makes pictures where every ship's place
and size is known: 8 pictures of 15 × 15 km per row (Landsat: 15 × 15 km at 30 m), 30 ships each, 15 to 330 m long. A
ship counts as found within 100 m of its place (thermal: 150 m). Anything else found is a false alarm. Times are on
an Apple laptop, after reading the picture.

| Picture | Condition | Ships under 50 m | 50 to 150 m | Over 150 m | False alarms per 100 km² | Position error (median) | Time per 100 km² |
|---|---|---|---|---|---|---|---|
| Radar (Sentinel-1) | calm sea | 12 of 51 (24%) | 72 of 78 (92%) | 111 of 111 (100%) | 0.0 | 0 m | 0.04 s |
| Radar (Sentinel-1) | rough sea, 6 dB brighter | 8 of 53 (15%) | 72 of 84 (86%) | 103 of 103 (100%) | 0.0 | 0 m | 0.03 s |
| Radar (Sentinel-1) | sea 6 dB darker across the picture | 7 of 49 (14%) | 79 of 85 (93%) | 106 of 106 (100%) | 0.0 | 0 m | 0.03 s |
| Optical (Sentinel-2) | clear | 48 of 50 (96%) | 83 of 83 (100%) | 107 of 107 (100%) | 0.0 | 1 m | 0.04 s |
| Optical (Sentinel-2) | haze | 44 of 63 (70%) | 67 of 70 (96%) | 107 of 107 (100%) | 0.0 | 2 m | 0.03 s |
| Optical (Sentinel-2) | sun glint | 48 of 59 (81%) | 76 of 82 (93%) | 98 of 99 (99%) | 0.0 | 2 m | 0.03 s |
| Optical (Sentinel-2) | small clouds | 45 of 49 (92%) | 89 of 91 (98%) | 100 of 100 (100%) | 0.0 | 2 m | 0.03 s |
| Thermal (Landsat) | clear | – | 0 of 107 (0%) | 53 of 133 (40%) | 0.0 | 12 m | 0.01 s |
| Thermal (Landsat) | noisy | – | 0 of 121 (0%) | 40 of 119 (34%) | 0.1 | 31 m | 0.00 s |

```bash
mvn -q test-compile && java -cp target/classes:target/test-classes:$(mvn -q dependency:build-classpath -Dmdep.outputFile=/dev/stdout) com.mdt.maritime.ai.DetectorBenchmark
```

- Made-up pictures flatter any method: real seas have whitecaps, rain cells, oil platforms and buoys. Position
  errors here only show the method adds almost none; on real pictures they come from the satellite (about 10 m for
  Sentinel-1 and -2, 12 m for Landsat) and, against AIS, from the time between the picture and the AIS report.
- Small boats under 50 m are often missed on radar: they are only a few decibels brighter than the sea.
- Thermal finds only large ships, by the sensor's 100 m measurement, not the method.

### On real pictures

Single checks, not a validation:

| Picture | Found | Checked against | Result |
|---|---|---|---|
| Sentinel-1 radar, Skagen, 6 Dec 2026 (24 × 22 km) | 26 ships, 8 smaller returns | Danish AIS for that hour | All 11 large, bright ones matched an AIS ship, 30 to 440 m from its report. 6 of 15 fainter ones matched; the other 9 are boats that need not carry AIS, a barge, harbour objects or false alarms. |
| Sentinel-1 radar, Skagen, 6 Dec 2026, 05:40 and 16:53 UTC (18 × 14 km each) | 15 and 16 | A whole day of Danish AIS for the area around (248 ships) | 9 and 10 matched an AIS ship, 11 to 173 m from its report; 6 each with no AIS ship near, 3 of them sure enough for an alert. |
| Ship behaviour, the same day of AIS (57.45–57.95°N, 10.30–11.00°E, 118,686 reports kept) | 8 meetings, 13 long stops, 20 position jumps, no AIS gaps | The ships' own tracks | The meetings and stops are bunker tankers (AMAK SWAN, COPENHAGEN) refuelling ships at Skagen anchorage: real ship-to-ship transfers, and lawful there. The jumps come from 3 transmitters, one moving at 115 to 140 knots for 15 minutes (an aircraft or a fault). 13 gaps found at first were all ships leaving the area loaded, such as ferries into Frederikshavn just outside it; gaps now count only well inside it. |
| Sentinel-1 radar, Singapore Strait, 8 Dec 2026 (22 × 18 km) | 169 | Nothing free | Almost all ships at anchor or in the lanes, by eye. |
| Sentinel-2 optical, Singapore Strait, 22 Aug 2026 (19 × 14 km, 13% cloud in the scene) | 86 in 0.5 s | By eye, each one enlarged | 79 clearly ships or boats; 3 not (a small cloud, two structures on the shore the 500 m coastline misses); 4 too faint to tell. |
| Landsat 8 thermal, Singapore Strait, 1 Jul 2026 (30 m, cloudy) | 7 warm spots, 1.7 to 3.9 K | Same picture's colour bands | All in the eastern anchorage, where ships lie; at 30 m the colour bands cannot confirm each one. |
| RemoteCLIP search on the Sentinel-2 picture | "a ship": 19; "an oil spill", "an orange life raft": none | The detector's 86 | All 19 on detected ships; nothing else found. About 8 s per search on a Mac's GPU. |
| RemoteCLIP search, same day, western part of the strait (17 × 13 km) | "a ship": 2; "an orange life raft": 3 | The detector's 115 | Both ships right. **All 3 "life rafts" were false alarms**: two ships the detector found, one patch of open water. A life raft is far smaller than a 10 m pixel. Same results from the helper in Docker and outside it. Since then such a search stops in under a second and says it needs pixels of 3 m or finer. |

### While in use

`GET /metrics` and the dashboard's Metrics tab count, by sensor, what operators confirm or mark as false alarms, and
the time each picture took. Drift accuracy is in [Drift](#drift).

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
For behaviour, `POST /ais/danish` keeps a whole day in one area instead: stops, meetings and gaps take hours to show.

## Ship behaviour

[TrackAnalyser](src/main/java/com/mdt/maritime/vessel/TrackAnalyser.java) checks every ship's AIS track each time AIS
is loaded. Each finding says why, with the numbers, how sure it is, and what else could explain it. None is proof.

| Finding | When | Confidence |
|---|---|---|
| `AIS_GAP` | No report for 2 hours or more, with both ends more than 5 km from land, at least 2 km inside the area the AIS was received for, and too far in to have sailed out and back at the pace it was making (AIS loaded for one area cannot tell silence from a ship that left it) | 50% for 2 h, rising to 75%; +10% if it was under way but hardly moved while silent; −15% for tugs, pilots, military and other service ships |
| `LOITERING` | Under 2 knots for 3 hours or more, within 5 km, more than 5 km from land | 45% to 70%; −15% for fishing boats. Service ships are skipped |
| `MEETING` | Two ships within 500 m, both under 3 knots, for an hour or more, more than 5 km from land: how ship-to-ship transfers look | 55% to 80%; +10% if one is a tanker; −15% for two fishing boats. Tugs and other service ships are skipped |
| `POSITION_JUMP` | Two reports further apart than 50 knots allows, and 2 km or more | 60% to 90%: false positions, a faulty GPS, or two ships sharing an MMSI |
| `IDENTITY_CHANGE` | More than one name or kind of ship under one MMSI | 50% to 60% |

[SatelliteEvidence](src/main/java/com/mdt/maritime/vessel/SatelliteEvidence.java) then adds what pictures in the
dashboard show, as they do not depend on what a ship chooses to broadcast:

- A ship with no AIS in a picture taken while a ship was silent, within 10 km of its path: +15%, "likely this ship".
- Two ships within 1 km of a meeting point in one picture: +10%; one ship: +5%.
- A ship where one was loitering: +5%.

Findings of 70% or more raise a `SUSPICIOUS` alert. The same finding is stored once, however often AIS is loaded.

**A ship's past** (`GET /vessels/{mmsi}`, and the Ships tab): its track, its findings, its port calls, and each
picture taken while it was in it. A **port call** ([PortCalls](src/main/java/com/mdt/maritime/vessel/PortCalls.java))
is a stop under 1 knot for 30 minutes or more, within 1 km, with land within 1.5 km, named by the nearest GeoNames
harbour within 3 km, else UN/LOCODE port or town within 5 km; stops at one port less than an hour apart are one call.
It is what a ship did, not a finding, and raises nothing. On the Skagen day, 98 of 248 ships made 126 port calls,
nearly all at Skagen harbour (fishing boats, pilot boats, and the bunker tankers between jobs). `SEEN` means a ship was found within 500 m of where its AIS put it at that moment; `NOT_SEEN` means none
was, which on radar suggests a false AIS position for a large ship. The timeline puts all of it in order.

**Risk score** ([RiskScore](src/main/java/com/mdt/maritime/vessel/RiskScore.java)): each kind of finding has a weight
for how strongly it points at wrongdoing rather than an innocent cause — meeting at sea 0.9, changed identity 0.8, AIS
gap 0.7, position jump 0.6, loitering 0.5 — and adds weight × confidence. Only the strongest finding of each kind
counts, so many short gaps do not add up; kinds combine as independent signs, 1 − (1 − a)(1 − b)… High from 0.70,
medium from 0.40. Satellite pictures are shown as evidence but not scored, as cloud can hide a ship. The **summary**
([Briefing](src/main/java/com/mdt/maritime/vessel/Briefing.java)) is written only from the findings and pictures: a
meeting with an AIS gap or a long stop is named as the pattern of a transfer at sea, to be confirmed. Four or more
findings of one kind, as when a faulty transmitter jumps every minute, are told as one, naming the strongest.

AIS from shore reaches about 40 nautical miles, and messages collide in busy waters, so gaps far out or in crowded
anchorages are often the receivers', not the ship's. Each finding says so.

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

### Search plan

[SearchArea](src/main/java/com/mdt/maritime/drift/SearchArea.java) lays a prediction out the way IAMSAR volume II plans
a search for a point datum:

- **Datum**: the most likely position at the chosen hour.
- **Total probable error** E = √(X² + Y² + De²): X = 0.1 NM (where the object was when seen; satellite pictures place
  it within tens of metres), Y = 0.1 NM (the searching unit's GNSS), De = 30% of the distance drifted.
- **Search radius** R = f × E, with f = 1.1 for a first search; pass `factor` (commonly 1.6, 2.0, 2.3) to widen later
  searches. The square of side 2R is laid along the drift.
- Next to it, the smallest rectangle along the drift that holds 90% of the model's runs, which accounts for this
  wind and current instead of a rule of thumb.
- **Pattern**: sector or expanding square for a small, well-known area; parallel sweep along the drift for a long one.

Track spacing depends on the searching unit's sweep width for the object and the weather, which this does not know.
It is for planning; the SAR mission coordinator decides.

## Before putting it on a shared server

- **HTTPS only with Docker's `https` profile.** Run on its own, the API listens on this computer only
  (`SERVER_ADDRESS`); put HTTPS in front before changing that.
- Wrong passwords are counted in memory: a restart forgets them, and two copies of the API would count apart.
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
`WEATHER_ENABLED`, `WEATHER_API_KEY`, `WEATHER_FORECAST_URL`, `WEATHER_HISTORICAL_URL` (wind and air for pictures older than about 3 months), `WEATHER_MARINE_URL`,
`SENTINEL_ENABLED`, `SENTINEL_STAC_URL`, `SENTINEL_DATA_URL`, `DANISH_AIS_ENABLED`, `DANISH_AIS_URL`,
`CLIP_ENABLED` (default true; off, searches use the rules), `CLIP_URL` (default `http://127.0.0.1:8090`)
