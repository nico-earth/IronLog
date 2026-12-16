# IronLog

## Disclaimer

**Personal Project & "As-Is" Software**  
- This application was developed for personal use and is provided publicly "as is," without warranties or guarantees of any kind, express or implied. 
- By cloning, modifying, deploying, or using this software, you assume full responsibility and risk for any outcomes, including software bugs, inaccurate metrics, or loss of logged data.

**Not Medical, Fitness, or Nutritional Advice**  
- The workout logs, running metrics, and meal-tracking features in this repository are for **personal tracking and informational purposes only**. 
- Nothing in this software constitutes professional medical, fitness, or dietary advice. 
- Always consult a qualified healthcare professional before beginning a new exercise regimen or making significant changes to your diet. 
- Use of this application is entirely **at your own risk**.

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
- Label reading engine: [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT).
- Product data: © [Open Food Facts](https://world.openfoodfacts.org) contributors, under the
  [Open Database License](https://opendatacommons.org/licenses/odbl/1-0/).
- Maps: [OpenFreeMap](https://openfreemap.org) · © [OpenMapTiles](https://www.openmaptiles.org) ·
  © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

## Health and safety

IronLog is a fitness log. It is **not medical advice and not a medical device**, and it isn't meant to diagnose, treat
or prevent any condition. The app shows a short version of this notice before first use (and in Settings → About).

- **Talk to a doctor first** before starting a new training or eating plan, especially if you have a heart, blood
  pressure or other medical condition, an injury, are pregnant or breastfeeding, or take medication.
- **Training suggestions are simple rules, not coaching.** Weight steps, swap alternatives, estimated 1RM and rest
  times are worked out by formulas. Use good form and a spotter for heavy lifts, and stop if you feel pain, dizziness,
  chest pain or shortness of breath.
- **Calorie and macro targets are estimates** from the Mifflin-St Jeor formula. They are not suitable for under-18s,
  pregnancy or breastfeeding, eating disorders, diabetes or any medical diet. Very low calorie intake needs medical
  supervision.
- **Food data can be wrong.** USDA values, Open Food Facts (edited by volunteers), label reading on the phone and AI
  photo estimates can all contain errors. **Allergens are not tracked:** always read the package.
- **Other numbers are estimates too:** calories burnt, steps, body fat, GPS distance, pace and climb.
- **AI features are opt-in.** Their answers come from Claude and can be wrong. Using them sends the data you choose to
  Anthropic with your own API key, under Anthropic's terms, and the API may charge you.
- **On outdoor runs**, watch traffic and your surroundings, and don't look at your phone while running.
- **Your data lives only on your phone.** Uninstalling the app or clearing its data deletes it: make backups
  (Settings → Backup & import).
- **No warranty; use at your own risk.** IronLog is provided "as is" under the MIT License. The authors are not liable
  for any injury, illness, data loss or other damage that comes from using it.
- **Trademarks:** Jefit, Adidas Running, Samsung, Health Connect, Claude, Open Food Facts and other names belong to
  their owners. IronLog is not affiliated with or endorsed by any of them.

## License

The app's code is under the [MIT License](LICENSE). The bundled exercise data, food data and label-reading models
keep their own licences, listed under Credits.
