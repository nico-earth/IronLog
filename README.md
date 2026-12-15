# IronLog

<picture>
  <source media="(prefers-color-scheme: light)" srcset="docs/screenshots/banner-light.png">
  <img alt="IronLog: workout logger, GPS runs and meal logger" src="docs/screenshots/banner-dark.png" width="100%">
</picture>

An offline Android tracker for strength training, cardio, GPS runs and meals. No account, no ads, no analytics.

- **Workouts:** routines and a rotating program, prefilled sets, rest timer, progression suggestions.
- **Swap mid-workout:** machine taken? Pick from ranked alternatives that hit the same muscles.
- **Exercise picker** opens on your recent exercises; search covers all 880+ exercises.
- **Progress:** estimated 1RM, top set and volume charts, personal records.
- **GPS runs** with map, splits and best efforts; manual cardio sessions.
- **Meal logger:** calorie and macro targets, recipes, templates, barcode scanning, nutrition-label reading on the phone.
- **Import** from Jefit and Adidas Running exports; backup and restore to a file.

## Screenshots

Made-up demo data. Light-theme versions are in [`docs/screenshots/`](docs/screenshots/).

| Workout in progress | Swap when a machine is taken | Picker opens on Recent |
|:---:|:---:|:---:|
| <img src="docs/screenshots/01-workout-dark.png" width="250" alt="Live workout with two sets logged and the rest timer"> | <img src="docs/screenshots/02-swap-dark.png" width="250" alt="Swap sheet with ranked alternatives"> | <img src="docs/screenshots/03-picker-dark.png" width="250" alt="Add-exercise picker on the Recent tab"> |
| **Estimated 1RM per lift** | **GPS run summary** | **Splits and best efforts** |
| <img src="docs/screenshots/04-progress-dark.png" width="250" alt="Bench press estimated 1RM chart"> | <img src="docs/screenshots/05-run-dark.png" width="250" alt="Run with route map and pace"> | <img src="docs/screenshots/05b-run-splits-dark.png" width="250" alt="Run splits and best efforts"> |
| **Meal logger day** | **Copy yesterday's meal** | |
| <img src="docs/screenshots/06-food-dark.png" width="250" alt="Food day with calorie and protein rings"> | <img src="docs/screenshots/07-copy-yesterday-dark.png" width="250" alt="Dinner copied from yesterday with Undo"> | |

## Build

Needs a recent [Android Studio](https://developer.android.com/studio) (or JDK 17+ with the Android SDK, platform 37.2).
The app runs on Android 10 (API 29) and later.

- **Android Studio:** open this folder, wait for the Gradle sync, then Run.
- **Command line:** with `ANDROID_HOME` pointing at your Android SDK (or `sdk.dir` in `local.properties`):

  ```
  ./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
  ./gradlew installDebug       # onto a connected phone or emulator
  ```

`./gradlew assembleRelease` builds a phones-only (ARM) release APK. It is unsigned unless you set
`ironlog.storeFile`, `ironlog.storePassword` (and optionally `ironlog.keyAlias`, `ironlog.keyPassword`) in
`~/.gradle/gradle.properties`.

## Network and privacy

Everything stays on the phone. The only network use is:

- map tiles for runs, from [OpenFreeMap](https://openfreemap.org);
- barcode and product search on [Open Food Facts](https://world.openfoodfacts.org), which can be turned off;
- an opt-in AI weekly review and photo reading via the Claude API, with your own API key; off by default, and each
  photo is confirmed first.

## Credits

- Exercise list and photos: [free-exercise-db](https://github.com/yuhonas/free-exercise-db) (Unlicense).
- Generic foods: [USDA FoodData Central](https://fdc.nal.usda.gov), SR Legacy (public domain).
- Label reading models: [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) PP-OCRv5 mobile (Apache-2.0).
- Maps: [OpenFreeMap](https://openfreemap.org) · © [OpenMapTiles](https://www.openmaptiles.org) ·
  © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

## License

The app's code is under the [MIT License](LICENSE). The bundled exercise data, food data and label-reading models
keep their own licences, listed under Credits.
