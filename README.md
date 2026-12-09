# Maritime API

ဂြိုဟ်တုပုံထဲက အရာဝတ္ထုတွေကို ရှာပြီး ရလဒ်ကို dashboard ဆီ ပို့ပေးတဲ့ backend ပါ။

> **Detection က AI model မဟုတ်သေးပါ။** `rules-v1` က ပုံထဲမှာ ပင်လယ်ထက် အများကြီးလင်းတဲ့အရာကို object၊
> အများကြီးမှောင်တဲ့ အကွက်ကြီးကို ဆီဖိတ်မှုလို့ ယူပြီး၊ အရွယ်အစားနဲ့ ပုံသဏ္ဌာန်ကနေ အမျိုးအစားကို ခန့်မှန်းတာပါ။
> Drift ကလည်း ရိုးရှင်းတဲ့ တွက်နည်းပါ။ တကယ့်ကယ်ဆယ်ရေးမှာ မသုံးရပါဘူး။

## Run နည်း

လိုအပ်တာ: Java 21, Maven, PostgreSQL

```bash
createdb maritime
```

```bash
mvn spring-boot:run
```

Table တွေကို ပထမဆုံး run တဲ့အခါ အလိုအလျောက် ဆောက်ပေးပါတယ်။
API စာရင်းကို <http://localhost:8080/swagger-ui.html> မှာ ကြည့်လို့ရပါတယ်။ စမ်းဖို့ dashboard မှာ အရင် login ဝင်ထားရပါမယ်။

## Login

Database အသစ်မှာ `root` ဆိုတဲ့ အကောင့်တစ်ခု အလိုအလျောက်ဆောက်ပြီး ကျပန်း password ကို `data/first-login.txt` ထဲ ရေးပေးပါတယ်။

| Endpoint | အလုပ် |
|---|---|
| `POST /auth/login` | `username`, `password` (form) နဲ့ဝင် |
| `GET /auth/me` | အခု ဝင်ထားတဲ့သူ |
| `POST /auth/logout` | ထွက် |

`POST` နဲ့ `PATCH` အားလုံးမှာ `XSRF-TOKEN` cookie ရဲ့တန်ဖိုးကို `X-XSRF-TOKEN` header နဲ့ ပြန်ပို့ရပါမယ်။

## Test

Test တွေက table အားလုံးကို ဖျက်တာမို့ database သီးသန့် သုံးပါတယ်။

```bash
createdb maritime_test
```

```bash
mvn test
```

## အလုပ်လုပ်ပုံ

1. `POST /images` နဲ့ ပုံတင်
2. `POST /jobs` နဲ့ AI ကို စစ်ခိုင်း (`job id` ချက်ချင်းပြန်ရ)
3. `GET /jobs/{id}` ကို `SUCCEEDED` ဖြစ်တဲ့အထိ ခဏခဏမေး
4. `GET /detections?jobId=...` နဲ့ ရလဒ်ယူ

## API

အားလုံးရဲ့ရှေ့မှာ `/api/v1` ပါပါတယ်။

| Endpoint | အလုပ် |
|---|---|
| `POST /images` | ပုံတင် (tif, png, jpg) |
| `GET /images`, `GET /images/{id}` | ပုံအချက်အလက် |
| `GET /images/{id}/preview` | မြေပုံပေါ်တင်ဖို့ ပုံသေး (PNG) |
| `POST /jobs` | ပုံကို AI နဲ့စစ် |
| `GET /jobs/{id}` | ပြီး/မပြီးနဲ့ ကြာချိန် |
| `POST /searches` | စာ ဒါမှမဟုတ် နမူနာပုံ (၅ ပုံအထိ) နဲ့ရှာ |
| `GET /detections` | ရလဒ်တွေ (GeoJSON) |
| `GET /detections/{id}` | ရလဒ်တစ်ခု |
| `PATCH /detections/{id}` | Operator က `CONFIRMED` / `REJECTED` သတ်မှတ် |
| `POST /detections/{id}/drift` | မျောမယ့်လမ်းကြောင်းတွက် (၇၂ နာရီအထိ) |
| `GET /detections/{id}/drift` | အရင်တွက်ထားတာတွေ |
| `GET /detections/{id}/sea?at=now` | Object နေရာက လေ၊ လှိုင်း၊ ရေစီး၊ ရေ/လေ အပူချိန်၊ visibility (Open-Meteo; မူလက ပုံရိုက်ချိန်; ၃၀ မိနစ် cache) |
| `GET /detections/{id}/closeup?size=320&color=ff7a3d` | Object တစ်ဝိုက်က ဂြိုဟ်တုပုံကို ဖြတ်ပြီး ချဲ့ထားတဲ့ PNG (ထောင့်အမှတ်အသား + scale bar ပါ) |
| `POST /ais` | AIS သင်္ဘောတည်နေရာ CSV (`file`) ကို load လုပ်ပြီး ရောက်တဲ့ပုံတွေကို dark vessel စစ် |
| `GET /ais` | Load လုပ်ထားတဲ့ AIS ဖိုင်တွေ |
| `GET /images/{id}/ais` | ပုံထဲက သင်္ဘောတစ်စီးချင်း AIS နဲ့ ကိုက်/မကိုက် (`MATCHED`, `DARK`, `NO_AIS_DATA`) နဲ့ ပုံထဲက AIS သင်္ဘောတွေ |
| `GET /alerts` | သတိပေးချက်တွေ (`kind`: `HAZARD` ဒါမှမဟုတ် `DARK_VESSEL`) |
| `POST /alerts/{id}/ack` | သတိပေးချက်ကို လက်ခံကြောင်း မှတ် |
| `GET /reports/{imageId}` | ပုံတစ်ပုံရဲ့ အစီရင်ခံစာ |
| `GET /metrics` | ကြာချိန်နဲ့ false-alarm rate |

သတိပေးချက် ချက်ချင်းရဖို့ WebSocket: `ws://localhost:8080/ws/alerts`

`GET /detections` filter များ: `bbox=minLon,minLat,maxLon,maxLat`၊ `lat`+`lon`+`radiusKm`၊
`label`၊ `minConfidence`၊ `status`၊ `jobId`၊ `imageId`၊ `from`၊ `to`၊ `limit`

**သတိ:** GeoJSON ရဲ့ coordinates က `[lon, lat]` အစီအစဉ်ပါ။ လေက **လာရာ**ဘက် (`windFromDeg`)၊
ရေစီးက **သွားရာ**ဘက် (`currentTowardDeg`) ပါ။

`POST /detections/{id}/drift` မှာ `{"hours": 24}` ပဲပို့ရင် လေနဲ့ ရေစီးကို [Open-Meteo](https://open-meteo.com/) ကနေ
နာရီအလိုက် ယူပါတယ်။ စတွေ့တဲ့နေရာက data နဲ့ အရင်တွက်ပြီး၊ လမ်းကြောင်းပေါ်က 8 km တစ်ခါ နေရာတွေအတွက်
data ထပ်ယူပြီး ပြန်တွက်ပါတယ် (အများဆုံး ၄ ကြိမ်)။ လေ/ရေစီး တန်ဖိုး ၄ ခုလုံး ထည့်ပို့ရင်တော့ အဲဒါကိုပဲ အမြဲတမ်းတူတယ်လို့ယူပြီး တွက်ပါတယ်။
ဘယ်ကရတဲ့ data လဲဆိုတာ `conditionsSource` မှာ ပါပါတယ်။ Open-Meteo မရရင် `503` ပြန်ပါတယ်။

လမ်းကြောင်းတစ်ကြောင်းတည်း မဟုတ်ဘဲ ဖြစ်နိုင်ခြေကိုလည်း တွက်ပါတယ် ([DriftEnsemble](src/main/java/com/mdt/maritime/drift/DriftEnsemble.java))။
လေ၊ ရေစီး၊ leeway နဲ့ စနေရာကို အမှားဖြစ်နိုင်တဲ့ပမာဏအတွင်း ပြောင်းပြီး ၅၀၀ ကြိမ် run ပါတယ်။ နာရီတိုင်းအတွက်
run တွေရဲ့ **50% / 90% ပါတဲ့ အသေးဆုံးဧရိယာ** (`spread.hours[].zone50/zone90`၊ km²) နဲ့ ကမ်းရောက်တဲ့ run ရာခိုင်နှုန်းကို
ပြန်ပေးပါတယ်။ Dashboard မှာ cloud အဖြစ် ပြပြီး ▶ ×1 ×2 ×4 နဲ့ play လို့ရပါတယ်။ အမှားပမာဏတွေက ခန့်မှန်းချက်သာ ဖြစ်ပြီး
(ခရီးအကွာအဝေးရဲ့ ~15%) တကယ့် drift data နဲ့ မညှိရသေးပါဘူး။ Report ထဲမှာတော့ `spread` မပါပါဘူး (ဖိုင်ကြီးလို့ပါ)။

## Detection

| `AI_ENGINE` | ဘာလုပ်လဲ |
|---|---|
| `rules` (မူလ) | [RuleBasedDetector](src/main/java/com/mdt/maritime/ai/RuleBasedDetector.java): လင်းတဲ့ object နဲ့ မှောင်တဲ့ ဆီဖိတ်မှုကို ရှာတယ် |
| `mock` | ကျပန်းနေရာမှာ ရလဒ်အတုတွေ ထုတ်တယ် (test အတွက်) |

အမျိုးအစား ခွဲပုံ (pixel တစ်ခု 5 m ထက် သေးမှ):

| အရှည် | အရှည် ÷ အနံ | အမျိုးအစား |
|---|---|---|
| 8 m အထိ | 2.5 အောက် | `life_raft` |
| 20 m အထိ | 2.5 နဲ့အထက် | `container` |
| 25 m အထိ | 2.5 အောက် | `capsized_boat` |
| 25 m ကျော် | 3 နဲ့အထက် | `vessel` (alert မထုတ်ပါ) |
| ကျန်တာ | | `unknown_object` |
| 0.02 km² ထက်ကြီးတဲ့ မှောင်တဲ့အကွက် | | `oil_spill` |

Sentinel-1 လို 10 m pixel ပုံတွေမှာ object သေးသေးလေးတွေရဲ့ ပုံသဏ္ဌာန်ကို မခွဲနိုင်လို့ `unknown_object` လို့ပဲ ပြပါတယ်။

**Demo ပုံ** `samples/demo-scene.tif` နဲ့ သူ့ AIS ဖိုင် `samples/demo-ais.csv` ကို [DemoScene.java](src/test/java/com/mdt/maritime/ai/DemoScene.java) က ထုတ်ပါတယ်။
3 m pixel radar ပုံအတု ဖြစ်ပြီး life raft ၂ ခု၊ container၊ မှောက်နေတဲ့လှေ၊ သင်္ဘော ၃ စီး၊ အမည်မသိ object နဲ့ ဆီဖိတ်မှု ပါပါတယ်။
ပုံကို **Captured at = 2026-12-09 02:30 UTC**၊ Sensor = SAR နဲ့ တင်ပြီး AIS ဖိုင်ကို load လုပ်ရင် သင်္ဘော ၂ စီးက AIS နဲ့ ကိုက်ပြီး
ဆီဖိတ်မှုဘေးက သင်္ဘောငယ်က dark vessel အဖြစ် ပေါ်ပါတယ်။ ပုံဘယ်ဘက်က "DEMO PACIFIC" ကတော့ AIS က ရှိတယ်ပြောပေမယ့် ပုံထဲမှာ မရှိတဲ့ သင်္ဘောပါ။

## Dark vessel (AIS)

သင်္ဘောတွေက ကိုယ့်တည်နေရာကို AIS နဲ့ ထုတ်လွှင့်ပါတယ်။ [AisMatcher.java](src/main/java/com/mdt/maritime/ais/AisMatcher.java) က
ပုံထဲက `vessel` တစ်စီးချင်းကို ပုံရိုက်ချိန်မှာ AIS သင်္ဘောတွေရှိတဲ့နေရာနဲ့ တိုက်စစ်ပါတယ်:

- AIS report တွေ (ပုံရိုက်ချိန် ±၆၀ မိနစ်) ကနေ ပုံရိုက်ချိန်မှာ သင်္ဘောရှိမယ့်နေရာကို တွက်ပါတယ်: report နှစ်ခုကြားဆို interpolate၊ တစ်ဖက်ပဲရှိရင် speed/course နဲ့ ရှေ့/နောက် ရွှေ့ပါတယ်။
- ဘယ်လောက်ဝေးရင် "တူတယ်" ပြောမလဲဆိုတာ မှန်းရတာ များလေ ကျယ်လေပါ: အခြေခံ 250 m + ခန့်မှန်းရတဲ့ အကွာအဝေး ၁၀–၁၅% + radar ပုံဆိုရင် ရွေ့နေတဲ့သင်္ဘော Doppler ကြောင့် နေရာလွဲတာ (115 s × speed, 1 km အထိ)။ 3 km ထက် မကျော်ပါ။
- AIS သင်္ဘောတစ်စီးက ပုံထဲက သင်္ဘောတစ်စီးနဲ့ပဲ တွဲပါတယ် (အနီးဆုံး အရင်)။
- မတွဲရတဲ့ သင်္ဘောက `DARK` ဖြစ်ပြီး MEDIUM alert တစ်ခုပဲ ထုတ်ပါတယ်။ ဆီဖိတ်မှုနဲ့ 5 km အတွင်းဆို ရှင်းပြချက်မှာ ထည့်ပြောပါတယ်။
- အဲဒီနေရာ/အချိန်အတွက် AIS data မရှိရင် `NO_AIS_DATA` ပါ (dark လို့ မပြောပါ)။
- AIS က ပုံထဲမှာ ရှိတယ်ပြောပေမယ့် ပုံထဲမှာ မတွေ့တဲ့ သင်္ဘောတွေကိုလည်း ပြပါတယ် (`NOT_SEEN`: AIS လိမ်တာ ဖြစ်နိုင်၊ ကမ်းနားဆို `NEAR_SHORE`)။

AIS CSV ဖိုင်မှာ MMSI၊ အချိန်၊ latitude၊ longitude column လိုပါတယ်။ NOAA MarineCadastre နဲ့ Danish Maritime Authority ဖိုင်တွေကို
ဒီအတိုင်း သုံးလို့ရပါတယ်။ Zone မပါတဲ့ အချိန်ကို UTC လို့ ယူပါတယ်။ ပုံ analyse ပြီးတိုင်းနဲ့ AIS ဖိုင်အသစ် load လုပ်တိုင်း အလိုအလျောက် စစ်ပါတယ်။

**AI model အစစ် ချိတ်တဲ့အခါ** [AiEngine.java](src/main/java/com/mdt/maritime/ai/AiEngine.java) ကို implement လုပ်တဲ့
class အသစ်တစ်ခု (Python service ကို HTTP နဲ့ခေါ်မယ့်ဟာ) ရေးရုံပါပဲ။ တခြား code ပြင်စရာမလိုပါဘူး။

## အများသုံး server ပေါ် မတင်ခင် လုပ်ရမှာ

- **HTTPS မရှိသေးပါ။** ဒါကြောင့် ဒီစက်ကနေပဲ ဝင်လို့ရအောင် ပိတ်ထားပါတယ် (`SERVER_ADDRESS`)။
- Password မှားရိုက်တာကို အကြိမ်အရေအတွက် မကန့်သတ်သေးပါ။ User အသစ်ထည့်တဲ့ screen လည်း မရှိသေးပါ။
- Drift က ကမ်းခြေရောက်ရင် ရပ်ပါတယ် (`ashoreHour`)။ ဒါပေမဲ့ ကမ်းခြေမြေပုံက 500 m လောက် လွဲနိုင်ပါတယ်။
- ပုံက GeoTIFF, PNG, JPG ပဲ ရပါတယ်။ NetCDF (`.nc`) မရသေးပါ။
- **Open-Meteo ရဲ့ အခမဲ့ service က လုပ်ငန်းသုံး မရပါဘူး။** လုပ်ငန်းသုံးရင် key ဝယ်ပြီး `WEATHER_API_KEY` ထည့်၊
  URL နှစ်ခုကို `customer-` နဲ့စတဲ့ဟာ ပြောင်းရပါမယ်။ Data က CC BY 4.0 ဖြစ်လို့ "Open-Meteo.com" ဆိုတဲ့ credit မဖျက်ရပါဘူး။
- Drift တွက်တဲ့အခါ object ရဲ့တည်နေရာကို Open-Meteo ကို ပို့ပါတယ်။ မပို့ချင်ရင် `WEATHER_ENABLED=false` ထားပါ။
- ရေစီး data က 8 km grid ဖြစ်လို့ ကမ်းနားမှာ မတိကျပါဘူး။
- Forecast service က လွန်ခဲ့တဲ့ ၃ လလောက်အထိပဲ ရပါတယ်။ ပုံဟောင်းတွေအတွက် လက်နဲ့ထည့်ရပါမယ်။
- Server တစ်ခုတည်း run ဖို့ပဲ ရေးထားပါတယ်။

## ပြောင်းလို့ရတဲ့ setting

`DB_URL`, `DB_USER`, `DB_PASSWORD`, `PORT`, `SERVER_ADDRESS`, `UPLOAD_DIR`, `FIRST_LOGIN_FILE`,
`WEATHER_ENABLED`, `WEATHER_API_KEY`, `WEATHER_FORECAST_URL`, `WEATHER_MARINE_URL`, `AI_ENGINE`
