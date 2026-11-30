# WEAR_FORK — what this fork adds, how to build it, how to merge upstream

This repository is a **fork of openGym**, not a branch of it. It carries the phone half of the
Wear OS companion link described in `docs/protocol.md` of the *outer* project
(`F:\android\projects\opengym-wearos\`). The watch app is a separate project and is not here.

| | |
|---|---|
| Upstream | `https://github.com/DuarteSantos8/openGym.git` (branch `main`, remote `origin`) |
| Base commit | `464355ef43d4c8f8a4e0bb6db9c2af7f240593b5` — tag **v1.4.1** |
| Local branch | `main`, **with the wear changes uncommitted in the working tree** |

> [!IMPORTANT]
> **The wear changes are uncommitted working-tree edits.** `git checkout .`, `git stash`, a
> `git pull` with a dirty tree, or an accidental `--hard` destroys the whole phone-side bridge.
> **Commit them on a local branch before doing anything else with git.** Nothing about this fork
> currently requires a commit — the builds and tests all work off the working tree — which is
> exactly why it is easy to lose.

---

## 1. Build and install

One command, from the fork root:

```powershell
pwsh -File scripts/build-android.ps1                       # npm ci + web bundle + assembleDebug
pwsh -File scripts/build-android.ps1 -SkipNodeModules -SkipClean   # repeat build, fast
pwsh -File scripts/build-android.ps1 -Release              # release variant
```

It does the whole chain — `npm ci` → `npm run build:mobile` → `gradlew clean assembleDebug` — and
sets the environment up itself:

- `JAVA_HOME` falls back to `%USERPROFILE%\.jdks\jbr-21.0.11`, then to Android Studio's bundled JBR.
  **It must be a Windows path**; a `/c/...` path fails.
- `ANDROID_PREFS_ROOT` is cleared. AGP aborts when both `ANDROID_PREFS_ROOT` and `ANDROID_USER_HOME`
  are set, which happens in shells spawned by Android Studio.
- `ANDROID_HOME` falls back to `%LOCALAPPDATA%\Android\Sdk`.
- `local.properties` in `frontend/android/` is created if missing (`sdk.dir`).

Manual equivalent, if the script is ever in the way:

```powershell
cd frontend
npm ci
npm run build:mobile
cd android
.\gradlew.bat assembleDebug
```

`build:mobile` used to fail on Windows — it used POSIX inline-env syntax (`VITE_MOBILE=1 vite build`).
The fork pins **`cross-env`** for it (`frontend/package.json`).

> [!WARNING]
> A **release** build keeps only `arm64-v8a` / `armeabi-v7a` native libraries, so a release APK will
> **not install on an x86_64 emulator**. Debug builds include x86_64 and are what the emulator rigs
> use. The real watch is 32-bit `armeabi-v7a`, so release is fine there.

Install:

```powershell
adb install -r frontend/android/app/build/outputs/apk/debug/app-debug.apk
```

---

## 2. Signing — mandatory, and it is why this fork exists in this shape

The Wearable Data Layer routes on **package name _and_ signing certificate**. The watch app and this
phone app must therefore be signed by the same key and carry matching application ids.

- `frontend/android/app/build.gradle` applies `keystore.gradle` from the `android/` root, which
  creates a signing config named `opengym` and assigns it to **both** `debug` and `release`.
- `frontend/android/keystore.properties` holds the credentials and is **gitignored**. It is copied
  by hand from the outer project's `keystore\keystore.properties` (`F:\android\projects\opengym-wearos\keystore\`).
- **When `keystore.properties` is absent the script does nothing** and AGP's default debug key is
  used, so the project still builds for anyone who does not have the shared key — it just cannot pair
  with the watch.

Two independent pairings, and they must not be crossed:

| Pairing | Phone applicationId | Watch applicationId | Use |
|---|---|---|---|
| Debug | `ch.duartesantos.opengym.test` | `ch.duartesantos.opengym.test` | emulators, and real-device work that must not touch Gus's real data |
| Release | `ch.duartesantos.opengym` | `ch.duartesantos.opengym` | the plain install |

The debug suffix comes from the upstream template's `debug { applicationIdSuffix ".test" }`, which is
load-bearing here rather than cosmetic: without it the debug phone app and the debug watch app would
not match. A `.test` watch never sees a release phone app, and that failure is **silent**.

Expected signer on both APKs:

```
SHA-256 c60a145c6cb289ac9774603c5f8fc1b9b347c6618e5b3b5b2f68a11311792813
```

Verify with `apksigner verify --print-certs <apk>`, or `./gradlew :app:signingReport` in
`frontend/android`.

---

## 3. What the fork adds — the exact surface an upstream merge has to reconcile

### 3.1 Modified tracked files (10)

| File | Change |
|---|---|
| `frontend/package.json` | `cross-env` dependency; `build:mobile` uses it |
| `frontend/package-lock.json` | the lockfile entry for it |
| `frontend/src/main.jsx` | one import, one call: `startGusLink()` — a no-op outside Android |
| `frontend/src/store/useStore.js` | two imports; `publishWear(S)` inside `persist` (**the single place the document is saved**, which is therefore the single place the mirror is told); the `applyWatchCommand(cmd, ui)` action |
| `frontend/android/app/build.gradle` | `apply from: rootProject.file('keystore.gradle')`; `play-services-wearable`; comments |
| `frontend/android/variables.gradle` | `playServicesWearableVersion = '19.0.0'` (newest release resolving against compileSdk 35) |
| `frontend/android/app/src/main/AndroidManifest.xml` | `.GusDataLayerService` (exported, filtered to `/opengym/wear`) and `.GusSessionService` (`specialUse` foreground) |
| `frontend/android/app/src/main/res/values/strings.xml` | the foreground service's notification strings |
| `frontend/android/app/src/main/java/ch/duartesantos/opengym/MainActivity.java` | bridge registration |
| `frontend/android/.gitignore` | ignores `keystore.properties` |

### 3.2 New files (untracked)

- **JS — the protocol, pure and unit-testable**: `frontend/src/lib/wear-frames.js` (frame
  encode/decode), `wear-projection.js` (openGym's document → the watch's ~12 fields),
  `wear-commands.js` (apply a watch command through openGym's own helpers), `wear-link.js`
  (lifecycle, `rev`, retry, the Data Layer/TCP choice), `wear-session.js` (the workout-scoped
  foreground service), `wear-sink.js` (the publish hook `useStore` calls). Each has a `.test.js`
  beside it, plus `frontend/src/store/useStore.watch-command.test.jsx`.
- **Java**: `GusWire.java` (frame codec, mirrors `wear-frames.js`), `GusLink.java` (link state),
  `GusBridgePlugin.java` (the Capacitor plugin + the TCP relay), `GusDataLayer.java`,
  `GusDataLayerService.java` (**answers the watch from native code while the WebView is frozen**),
  `GusSessionService.java`, `GusStateCache.java` (persisted last-`state` file), `GusLinkPolicy.java`,
  `GusNodeSet.java`, plus unit tests for the last four.
- `frontend/android/keystore.gradle` — the signing wiring (canonical copy also lives in the outer
  project's `keystore\`).
- `scripts/build-android.ps1` — the one-command build.

Everything the fork adds is **additive and marked**: the modified files carry comments naming the
outer docs (`docs/notes/12-datalayer-decisions.md`, `docs/protocol.md`). That is deliberate — it is
what makes the rebase below mechanical rather than archaeological.

### 3.3 Two rules the phone side honours, and an upstream merge must not break

1. **`rev` is a per-epoch counter and is persisted** (`gym_wear_rev` in localStorage), and the phone
   sends a `hello` only when its *stored* state is genuinely new. This fixed a defect that reached
   real hardware: a `Page.reload` rewound `rev` to 1 while the Data Layer link stayed up, after which
   the watch dropped every `state` frame forever. See `docs/protocol.md` §5.2 and
   `docs/notes/18-rev-restart-fix.md`.
2. **A `state` is carried as a `DataItem` _and_ as a `Message`**, and the watch reads the current
   `DataItem` at startup rather than only listening for changes. A `DataItem`-only sender and a
   `Message`-only receiver never intersect, and the failure is silent — every health signal stays
   green. See `docs/notes/12-datalayer-decisions.md` §1a.

---

## 4. Tests

```powershell
cd frontend
npx vitest run                       # JS: the whole suite
cd android
.\gradlew.bat :app:testDebugUnitTest # Java: 42 tests
```

Expected noise, **pre-existing upstream, not the fork's**:

- `sheets.day-note.test.jsx` fails on clean upstream too (confirmed by `git stash` on a clean tree).
- `scripts/check-mobile-bundle.test.mjs` likewise.

Do not "fix" either of them as part of a merge; do confirm they are still the *only* failures.

---

## 5. Merging upstream

**A `git merge` / `git rebase` does not work, and it is not a matter of resolving harder.** This fork's
history descends from a condensed import whose merge base with upstream is `29f5f64f` (a GymLog
commit); measured on 2026-11-29, `git merge upstream/main` into `wear-bridge` reports **11 764
conflicted paths**. Re-apply the bridge as a patch instead.

```powershell
cd F:/android/projects/opengym
git fetch upstream

# 1. what arrived, and what this branch is
git log --oneline wear-bridge..upstream/main | wc -l     # 1804 as of v1.4.5

# 2. the bridge, as a diff against the base it was written on
git diff v1.4.1..wear-bridge > C:/Users/gusta/bridge.patch

# 3. re-apply it onto upstream, in a branch of its own
git branch wear-bridge-<version> upstream/main
git checkout wear-bridge-<version>
git apply -3 C:/Users/gusta/bridge.patch

# 4. resolve (see the table), then verify before anything is built
git add -A && git commit -m "Merge upstream v<version> under the Gus watch bridge"
```

**v1.4.5, measured 2026-11-29: 11 conflicted files, 45 in the patch.**

| File | Why | How |
|---|---|---|
| `.github/workflows/cla.yml`, `cla-issue.yml` | our patch adds them as drafts; upstream shipped the real ones | take upstream (`git checkout --theirs`) |
| `frontend/android/variables.gradle` | upstream's whole `ext` block is newer (junit 1.3.0, espresso 3.7.0, cordova 14.0.1, assetDelivery, connectIq, the five `wear*` versions) | keep upstream's block, re-add **only** `wearRemoteInteractionsVersion` and `guavaVersion` |
| `frontend/android/app/build.gradle` | `namespace =` vs `namespace`, and the dependency block | upstream's `namespace`/`buildFeatures` form; upstream's flavour-scoped wear + Garmin deps **plus** our three `implementation` lines (our classes are in `src/main`, so every variant must compile them) |
| `frontend/android/app/src/main/AndroidManifest.xml` | upstream's manifest grew by ~340 lines | upstream's, plus `GusDataLayerService` and `GusSessionService`. Our listener stays on `/opengym/wear`; upstream's is on `/opengym/event/`, so neither sees the other's frames |
| `MainActivity.java` | the plugin list | upstream's, plus `registerPlugin(GusBridgePlugin.class)` next to `WatchBridgePlugin` |
| `res/values/strings.xml` | both add channel strings | keep both (no shared resource names) |
| `frontend/src/main.jsx`, `frontend/src/store/useStore.js` | imports | upstream's plus ours (`startWearLink`, `publishWear`, `applyWatchCommandTo`) |
| `frontend/package.json`, `package-lock.json` | upstream's deps moved a long way | upstream's, plus `cross-env` (Windows needs it for `build:mobile`), then `npm install --package-lock-only` — never resolve the lockfile by hand |

Verify, in this order, before building:

```powershell
git grep -n "^<<<<<<< \|^>>>>>>> " -- .            # must be empty
python -c "import xml.dom.minidom;xml.dom.minidom.parse('frontend/android/app/src/main/AndroidManifest.xml')"
python -c "import json;json.load(open('frontend/package.json'))"   # our python writes strip the closing brace more often than you would think
cd frontend; npx vitest run src/lib/wear-*.test.js                   # 121, ours only
cd android;  .\gradlew.bat :app:testSideloadDebugUnitTest            # 169 (ours + upstream's)
```

`JAVA_HOME` must be JDK **21**, not the JDK 25 that Android Studio's `jbr` now ships (Gradle 8.14.3
dies with `Unsupported class file major version 69`): `%USERPROFILE%\.jdks\jbr-21.0.11`. The build
script already prefers it.

### 5.1 Two watch apps live in this one build

Upstream ships its own Wear OS app (`frontend/android/wear/`, beta since v1.4.4). Both it and ours
talk to the same phone app, and they do not collide anywhere that matters:

| | Ours (the Gus bridge) | Upstream's |
|---|---|---|
| Capacitor plugin | `WearBridge` → `GusBridgePlugin` | `WatchBridge` → `WatchBridgePlugin` (`src/gms`, stub in `src/fdroid`) |
| Data Layer paths | `/opengym/wear` | `/opengym/snapshot`, `/opengym/event/`, `/opengym/still/`, `/opengym/open` |
| Listener service | `GusDataLayerService` (`MESSAGE_RECEIVED` + `DATA_CHANGED` on `/opengym/wear`) | `WatchListenerService` (`DATA_CHANGED` on `/opengym/event/`) |
| Foreground service | `GusSessionService` | `RestTimerService` |
| JS | `lib/wear-*.js` | `lib/watch-sync.js`, `lib/watch-relay.js` |
| Watch app | `gustavompo/opengym-wearos` | `frontend/android/wear/` in this repo |

**Only one watch app can be installed at a time**: both use applicationId `ch.duartesantos.opengym`
and must be signed with the same key. Switching between them is an APK swap on the watch, nothing on
the phone.

Our classes carry the **`Gus` prefix** (`GusBridgePlugin`, `GusDataLayer`, `GusDataLayerService`,
`GusLaunch`, `GusLink`, `GusLinkPolicy`, `GusNodeSet`, `GusSessionService`, `GusStateCache`,
`GusWire`) so that a future upstream pull never has to guess which side a class belongs to. What stays
unprefixed on purpose, because the watch app and the JS depend on the strings: the plugin name
(`WearBridge`), the path (`/opengym/wear`), the notification channel ids and the JS module names.

## 6. Where the contract lives

| Question | File (in the outer project `F:\android\projects\opengym-wearos\`) |
|---|---|
| Frame format, the seven commands, `rev`, retries, refusals | `docs/protocol.md` |
| The Data Layer decisions, package/signing pairing, and the two hardware bugs | `docs/notes/12-datalayer-decisions.md` |
| Why a phone-side foreground service exists at all (the WebView freeze) | `docs/notes/02-webview-background-liveness.md` |
| The hardware rig and its traps | `docs/STATUS.md` §4 and §6 |
| Current state of everything | `docs/STATUS.md` |
