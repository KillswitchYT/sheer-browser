# Sheer handoff

State when this was written: build **v0.1.34** (versionCode 134), source commit see `git log` on `main` of https://github.com/KillswitchYT/sheer-browser (public).
The GitHub repo is the source of truth. If it is newer than this file, trust the repo and read `git log`.

## 1. What this is
Sheer is a privacy-first Android browser on Mozilla's Firefox engine (GeckoView), native Kotlin + Jetpack Compose, no Material 3, with the
liquid glass look of the user's other app Aura Alarm (https://github.com/KillswitchYT/aura-alarm, public, the style reference).
Package `com.killswitch.sheer`. Glass comes only from Kyant0/AndroidLiquidGlass 2.0.1 (our fixed copies are in `glass/`).
The user builds nothing locally. Everything compiles on GitHub Actions and is driven from the assistant's sandbox with an API token.

## 2. The user and how to talk to them
- Android phone only (Samsung Galaxy A52, Android 14, 90 Hz), no PC, often on limited 4G. Small updates matter a lot.
- Talk like a real person. No em dashes. Vulgar language is fine. Do NOT just agree: challenge bad ideas, call out bullshit, be honest.
- Never claim something works unless you ran it and saw it succeed. Say plainly what is untested. Separate "verified" from "unverified".
- Replies are read on a phone: lead with the answer, short, plain words, about one or two screens. If they say their head hurts, simplify.
- They do NOT want long CI tests ("what's the point if I'm gonna test it anyway"). Keep the emulator test to start + open a link.
- They are impatient with limits: do the work, do not ask questions you can answer yourself. One question at most, only when needed.
- They send screenshots of the real app. Read them carefully and say what you see before changing anything.
- Their GitHub token is in no file. Never write it into any file, zip, git config or reply (see section 6).
- OWNER RULES from this long session: do NOT run long emulator tests on every build and do not spend context checking what the owner can check on the phone ("Just build and tell me how to test and I'll test"). After a green build: verify the APK (fingerprint, permissions, patch rebuild), then give SHORT numbered test steps. They also said context/limits are tight, so keep replies short and keep tool output small.
- They want the glass REFRACTION kept ("refraction is the best thing"). Never drop it or hide it by default without asking.
- They like a Firefox-like feel (they sent Firefox menu and Downloads screenshots to copy): same features, Sheer's own glass look, with animations (nothing should just pop in).

## 3. Rules from the original brief (still apply)
- 100% native Kotlin + Compose. NO Material 3. Foundation plus custom only.
- NO cards. Content sits on the scene, rows split by hairlines (`Modifier.topHairline()`). Containers only for sheets, dialogs, and ONE grouped
  glass block per Settings section.
- One accent for the main action. Real canvas icons (`Ic` in ui/Icons.kt), no emoji. One big title, everything else quiet.
- Every screen has all its states (loading skeleton, empty, error, no-match). Motion small (150 to 400 ms), press springs, staggered fade-in.
- All glass from the library's components in `glass/`. Never write your own blur or glass imitation. Do not re-copy `glass/` from upstream:
  our copies contain fixes (rememberUpdatedState in gesture handlers, slider takes a Float).
- Keep the names `Aura, ts, tsg, pressable, staggerIn, LocalArrival, topHairline, drawAuraScene, glassBackdrop, LocalScene`.
- Theme is ONE process-wide object (`Aura`). Never force a palette for one screen. Every Activity applies the saved theme in onCreate.
- Palettes in `Palettes.kt` with contrast tests in `tools/EngineTest.kt`. Known and disclosed: white text on the library's tinted blue glass is about 2.6:1.
- Honest deviation: the clear-glass tints in `glass/` use `Color.Black/White.copy(alpha)` (the brief says use `Aura.overlay`). Tell the user if it comes up.
- Toolchain (do not change): Gradle 9.7.1, AGP 9.3.2, Kotlin 2.4.10, Compose 1.12.0, activity-compose 1.13.0, core-ktx 1.19.0, backdrop 2.0.1,
  shapes 1.2.1, GeckoView (pinned, below), buildTools 37.0.0, minSdk 26, targetSdk 34, arm64-v8a only. compileSdk is 37.2
  (`compileSdk { version = release(37) { minorApiLevel = 2 } }`), because GeckoView 160 refuses anything older. The R8 release is the app.
- Never touch the user's other repos (bulletproof-alarm, Mini-Compressor, MiniCompressor, cool-keyboard, idk). aura-alarm is read-only reference.

## 4. What exists (v0.1.34)
Bottom bar: Browse, Tabs, Downloads, Settings (glass tab bar, Kyant animation kept). History, Bookmarks and the Extensions manager are full-screen pages opened from the quick menu (`LibraryScreen`).
- **Browse**: GeckoView page (TextureView backend so glass can see it), glass address bar. The address PILL: tap = edit address, HOLD = quick menu, swipe DOWN = hide address bar and tab bar (`UiPrefs.barsHidden`; `BarsHandle` or Back brings them back). Find in page replaces the address bar while open. Back/forward/reload, progress line, start page, crash page, tab restore, links from other apps (default-browser filter), fullscreen video (bars gone, landscape; Back exits).
- **Quick menu** (`ui/QuickMenu.kt`): slide-up glass sheet with a spring: Back, Forward, Share, Refresh/Stop; Bookmark page; Find in page; Desktop site switch (`Browser.toggleDesktop`); Extensions (expandable, Firefox style: icon, name, badge number, gear; tap = that extension's popup in `ExtensionPopupSheet`); Manage extensions; More (Copy link); tiles History, Bookmarks, Downloads; Settings.
- **Page questions** (`PageDelegates.kt`, `ui/AskDialog.kt`, `PageAsks` queue): alert, confirm, prompt, before-unload, popup, repost, `<select>` lists, date/time/colour (typed fallback), file chooser (system picker), location/camera/microphone questions (Android permissions asked only then); notifications, tracking, persistent storage, third-party storage, loud autoplay refused silently. Not done: HTTP auth prompt, remembering answers, native pickers.
- **Long-press menu** on links and images (`PageActions.kt`): open in new tab, copy, share, save image.
- **Downloads**: `onExternalResponse` and Save image write to the phone's Downloads folder (MediaStore, `Downloads.kt`), recorded in `DownloadLog.kt` (own SQLite) and listed in the Downloads tab (`ui/DownloadsTab.kt`: filters, day groups, search, tap opens, menu Open/Share/Remove/Delete). A real download manager (progress, pause) is a later job.
- **History**: `History.kt`, normal tabs only. **Bookmarks**: `Bookmarks.kt` (own SQLite), from the quick menu; History | Bookmarks switch inside `HistoryTab`.
- **Extensions** (`Extensions.kt`): uBlock Origin 1.77.0 is BUILT IN (`app/src/main/assets/extensions/ublock/`, GPL-3.0, credited in README, English locale only), started with `ensureBuiltIn` in `MainActivity.onCreate`, allowed in private tabs. Other extensions install from addons.mozilla.org through its normal "Add to Firefox" button (`extensionsWebAPIEnabled(true)`), with our own question first (`installPrompts`, plain-language permission list). Extension tabs open as normal tabs (`Browser.sessionForNewTab`), `setTabActive` on select. Extensions run in their own process (`extensionsProcessEnabled(true)`).
- **Settings**: Appearance (theme, Bars at the top, Page scrolls under the bars default on, Frosted glass default off), Performance (Skip hidden background on, Calm glass while scrolling OFF, Test: hide the bars while scrolling, Test: run at 60 Hz), Search (Google default), Privacy (strict tracking protection, HTTPS only, dangerous site warnings), Clear browsing data, Updates, About (version, engine, Recent stops with the main-thread stack for freezes, Compiled code, Smoothness frame meter + reset, What Sheer collects).
- **Updater** (`Updater.kt`, `Patch.kt`): opt-in; patches (about 2.4 MB) exist only for the previous TWO builds, anyone older gets the full APK (now about 98 MB, because uBlock is inside). Installs through PackageInstaller.
- **Crash tooling**: `CrashLog.kt`; `Browser.stopped(t, how, killed)`: an Android kill is never shown as a crash and nothing reloads while the app is away (`Browser.foreground`, `resume()`); two real crashes in 30 s in front of the person show "This page crashed".
- **Engine config** (`Gecko.kt`): strict ETP incl. fingerprinting and cryptominers, cookie isolation, query stripping, GPC, HTTPS-only, remote debugging and about:config off, safe browsing toggle, extensions web API and process on. Telemetry/remote settings NOT yet audited.
- Permissions in the APK (aapt shows 10 lines): INTERNET, REQUEST_INSTALL_PACKAGES, CAMERA, RECORD_AUDIO, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION (ours, camera/mic/location only asked when a site wants them, disclosed in "What Sheer collects"); GeckoView's ACCESS_NETWORK_STATE, WAKE_LOCK, MODIFY_AUDIO_SETTINGS, and the app's dynamic-receiver permission.
- Prefs keys (SharedPreferences "sheer"): th, se2, https, etc, sb, top, under, frost2, calm (default 0), skiphid (default 1), testhide, cap60, tabs (json), exit_seen.

## 5. Code map (`app/src/main/java/com/killswitch/sheer/`)
- `MainActivity`, `SheerApp` (Application, holds `Browser`, installs CrashLog), `Browser.kt` (BTab/Browser: sessions, delegates, restore/save, recovery, private tabs).
- `Gecko.kt` runtime + live setters. `Settings.kt` prefs. `UrlInput.kt` pure address-bar logic (tested). `History.kt`. `CrashLog.kt`. `Updater.kt`, `Patch.kt` (pure JVM, tested).
- `ui/`: `SheerShell` (scene, persistent tabs, tab bar placement), `BrowseTab`, `TabsTab`, `HistoryTab`, `SettingsTab`, `Theme` (Aura, ts, tsg, scene), `Parts`, `Dialogs`, `Icons`, `UiPrefs` (Compose state for layout choices).
- `glass/`: Kyant copies (LiquidBottomTabs, LiquidField/LiquidPanel, LiquidButton, LiquidToggle, LiquidSlider...). Frosted vs clear look is switched by `UiPrefs.frosted`.
- Layout rules in `BrowseTab`: bars at top = tab bar under the status bar (8 dp gap, 64 dp), address row under it (top 80 dp, 48 dp tall). Page under bars = page fills the whole screen
  (pageTop 0, pageBottom 0). Off = page stops where the bars end and the dark scene shows behind them.
- Performance (v0.1.16 frame meter, profile and loading-bar fix; v0.1.17 calm glass): the page is a TextureView so every Gecko frame while scrolling makes HWUI redo ~6 glass elements (each an offscreen layer replaying the page plus a colour-filter and a lens/dispersion shader pass). On a tile-based GPU (Adreno 618) the render-target switches are the likely cost, not the shader area.
  Measures taken: `FrameMeter.kt` (Window.OnFrameMetricsAvailableListener, Settings > About > Smoothness / Reset smoothness counter; counts the app window only, not Gecko's own compositing);
  `baseline-prof.txt` (our code + Kyant) plus `androidx.profileinstaller` (library profiles were already merged by AGP but a sideloaded app never installs them without ProfileInstaller);
  the loading bar reads its animated progress only in a `drawBehind`, so a page load no longer recomposes the whole Browse screen every frame;
  "Calm glass while scrolling": `GeckoSession.ScrollDelegate` -> `ScrollWatch.moved()` -> `UiPrefs.scrolling` (off 250 ms after the last report); the bars refract `rememberBackdrop(live) { if (!(calm && scrolling)) drawBackdrop() }`, which only reads the state while drawing, so nothing recomposes.
  v0.1.18: every experiment is a toggle in Settings > Performance. "Skip hidden background" does not paint the aura gradient (BrowseTab and the shell's scene layer) while a real page fills the screen (`UiPrefs.browseCovers`, set from BrowseTab). "Test: hide the bars while scrolling" fades the address bar row and tab bar to alpha 0 while `UiPrefs.scrolling` (decides whether glass costs anything at all). "Test: run at 60 Hz" sets `preferredRefreshRate` (Samsung's High motion smoothness may ignore it; the Smoothness report now prints the Hz it ran at).
  FIRST MEASUREMENTS (user's A52, 60 Hz, Smoothness): bars shown avg 31.5 ms, worst 103 ms, 97% of frames slower than one refresh, 25% slower than two. With "Test: hide the bars" avg 31.0 ms, worst 141 ms, 96% / 25%. So the glass DRAWING is not the cost (Calm glass also did nothing). Compose may still re-record the glass nodes every frame (hidden by alpha 0 only stops the GPU), so v0.1.19 splits the frame into UI thread / renderer hand-off / waiting for the screen / GPU in Smoothness, and adds the SurfaceView test switch to separate the TextureView cost from Gecko's own GPU load.
  Researched and NOT built: a shared glass capture (Glasmio's 6 to 17% RenderThread saving came from merging glass pieces into one surface on a heavy page tree; ours is a light tree and the lens only does rounded rects), fusing vibrancy into the lens (needs library internals, ntvien/AndroidLiquidGlass branch perf/vibrancy-in-lens), PixelCopy hybrid (keeps refraction on a SurfaceView but lags the page). The user wants refraction kept: do NOT drop it without being told.
  R8 was already on (`isMinifyEnabled = true`), it does not affect scrolling. Not done on purpose (it removes the live-glass look): SurfaceView page backend. Next lever if scrolling is still bad: a "Fast page" mode (SurfaceView, glass over the static scene).
  Firefox (SurfaceView) scrolls smooth on the user's A52 while Sheer (TextureView + glass) shows ~31 ms frames at 60 Hz, 97% slower than 16.7 ms, and hiding the bars did not change that (but see: nobody confirmed the scroll signal fired, check the bars really vanished). v0.1.19 added the frame-time breakdown in Smoothness and "Test: page on a SurfaceView". First try showed a BLANK page: a SurfaceView must be drawn once, and every glass element replays the page layer in its own offscreen layer, so its position gets clobbered. Fix: in SurfaceView mode the gated backdrops draw nothing (`UiPrefs.fastPage ||` in the `rememberBackdrop` gates in BrowseTab and SheerShell, and the dialog uses `barBackdrop`). CI now builds a third emulator APK with `-PtestFast=true` (`smoke-fast.apk`, tag `fast`) and dumps the app's SurfaceFlinger layers into `smoke-test-fast.log`; look at `smoke-fast-2.png`, `2b`, `3`, `4`.
  SurfaceView mode on the emulator (v0.1.20): still blank AND the app ANRs ("WM sent Transaction ... never received commit callback", the SurfaceView layer is 0x0 with no buffer). Do not spend more on it in this layout; consider removing the toggle. Next idea from the user (verify it): the lag is at FIRST LAUNCH, i.e. Android's compiled code and the Skia shader cache are wiped by every update (we ship constantly) and the phone only recompiles while idle and charging. Verification built: Settings > About > "Compiled code" (size of base.odex/base.vdex, how long ago installed) and `tools/ci/compile-test.sh` (run at the end of smoke-all.sh, output `smoke-test-compile.log` on branch build-logs): A fresh install vs B speed-profile vs C full compile vs D install with a `.dm` (baseline.prof + .profm zipped as primary.prof/.profm, named like the apk) measured by cold start time and `dumpsys gfxinfo` jank. If D compiles at install, the updater (Updater.kt session writes `Sheer.apk`) can also write `Sheer.dm`.
- IMPORTANT: glass bars must never sample the layer they are drawn inside. The Browse page has its own `layerBackdrop` and the bars are drawn OUTSIDE it.
  Doing it wrong crashed the app instantly (native stack overflow in the render thread).
- Added since v0.1.19: `PageDelegates.kt` (PagePrompts, PagePermissions), `ui/AskDialog.kt` (Ask, Choice, PageAsks, AskDialog), `PageActions.kt` (long-press menu), `Downloads.kt`, `DownloadLog.kt`, `Bookmarks.kt`, `Extensions.kt`, `ui/ExtensionPopup.kt`, `ui/QuickMenu.kt`, `ui/LibraryScreen.kt`, `ui/DownloadsTab.kt`, `FrameMeter.kt` (Settings > About > Smoothness), `UiPrefs.kt` (`ScrollWatch`, quickMenu, library, barsHidden, fullscreen, findRequest), `baseline-prof.txt`, `tools/dexapi.py` (read GeckoView signatures from the APK), `tools/ci/feature-test.sh` + `tools/ci/pages/` (manual emulator checks, see section 6), `tools/ci/compile-test.sh` (manual).

## 6. Build, CI, release
- `.github/workflows/build.yml`, on push to `main` (and manual runs). One run replaces an older one (concurrency).
- Job `build` (about 3 to 4 min): picks GeckoView (pinned in `gradle.properties` `geckoVersion=160.0.20261104181552`; a manual run with input `gecko=latest` looks up the
  newest on Mozilla maven), loads the signing key from repo secrets `SHEER_KEYSTORE_B64` + `SHEER_KEYSTORE_PASSWORD` (build REFUSES to run without them, nothing is ever signed with a public key),
  runs `assembleRelease`, then makes update patches with `tools/ci/release-assets.py` (bsdiff, converted by `mkpatch.py` to our `SHRP1` format) and publishes the release `latest`:
  `Sheer.apk`, `update.json`, `patch-<from>-to-<to>.bin` for the 2 previous builds, `mapping.txt`. The last 3 APKs are kept in release `archive` only to make patches.
  Logs go to branch `build-logs` (`build.log`, `errors.txt`, `gecko.txt`, `run.txt`).
- Job `smoke` (needs build, runs AFTER the release is published, so it never delays the user): x86_64 emulator build, installs, starts, opens a link. Results and screenshots on `build-logs`
  (`smoke-result-bottom.txt`, `smoke-bottom-*.png`). `SMOKE_MODE=full` adds the long page, page-process kill and restart steps. It is not a phone (software graphics, x86_64).
- versionCode = 100 + GitHub run number, versionName 0.1.<run>. The download link: https://github.com/KillswitchYT/sheer-browser/releases/download/latest/Sheer.apk
- Signing fingerprint (SHA-256, must match after every build): `9E:6B:B6:98:2C:E0:1B:D4:EF:30:DF:F2:14:BD:26:BB:68:9F:D7:17:1E:64:93:D5:FB:B8:EE:86:CA:60:44:B4`.
  The keystore and its password are NOT needed in a new chat (CI has them as secrets). The user holds a backup. Never ask for or print them again.
- Scripts: `tools/ci/gate-and-go.sh "message" [seconds]` (token gate, push, wait, read), `cycle.sh`, `read.sh <runid>` (errors from build-logs), `gecko-version.sh`, `smoke-*.sh`,
  `tools/run-engine-tests.sh` (81 JVM checks: palettes, address bar, patch applier; needs kotlinc 2.0.21 in /opt/kt and a JDK).
- Sandbox network works for: github.com, api.github.com, raw.githubusercontent.com, codeload.github.com, release-assets.githubusercontent.com, apt, PyPI, npm, crates.
  It does NOT reach maven.mozilla.org or Google's maven. So you cannot run Gradle here. CI is the only compiler.
- Token rules: user pastes a fine-grained token (repo `KillswitchYT/sheer-browser` only: Actions RW, Contents RW, Metadata R, Secrets RW, Workflows RW).
  Save with `umask 077; echo "export GH_TOKEN='...'" > /tmp/.gh_env`. NEVER write it anywhere else. Gate EVERY push: `grep -rF` for 24 characters from the middle of the real
  token over the tree and `/mnt/user-data/outputs`, abort if found (`gate-and-go.sh` does it). The shell is `sh` (dash): use `bash` for `${var:40:24}`. Remind the user to revoke the token when done.
- Build flakes: "could not resolve plugin" or a Gradle download timeout with no Kotlin errors = network flake. Rerun only the failed job: `POST /repos/KillswitchYT/sheer-browser/actions/runs/<id>/rerun-failed-jobs` (the smoke job also flakes at its emulator build step; the release is already published by then).
- After a green build, VERIFY before telling the user: download `Sheer.apk` (retry on 5xx, check size), `aapt dump badging` (package, versionCode, label, not debuggable), `apksigner verify --print-certs`
  (fingerprint above), grep `classes.dex` for strings that exist only in the new build, and check the patch rebuilds the new APK byte for byte from the previous APK with `tools/PatchRealTest.kt`.
  (apt: aapt apksigner zipalign bsdiff zstd; pip: pynacl --break-system-packages.)
- Read compile errors with `tools/ci/read.sh <runid>`; `grep "^e: " /tmp/ci/build.log`. The local `kotlinc` parse check only catches SYNTAX errors, never missing imports or wrong signatures.
  Read your own diff for imports, parameter order, mixed-type `arrayOf` (use `arrayOf<Any>`), and shadowed names. Check GeckoView names against Mozilla's source mirror
  `https://raw.githubusercontent.com/mozilla-firefox/firefox/main/mobile/android/geckoview/src/main/java/org/mozilla/geckoview/<File>.java` (main is a few weeks ahead of the pinned 160).
- CI practicalities learned: a new push CANCELS the run in progress (including its smoke job). Each bash call in the sandbox dies at 300 s, so run `gate-and-go.sh` with `nohup ... &` and poll in loops of at most ~250 s. The sandbox clock differs from GitHub's. `cycle.sh` REPLACES THE WHOLE WORKING TREE of the repo with your tree: never push a tree that lacks `app/src/main/assets/extensions/ublock/` (it would delete uBlock from the repo). The standard smoke job is only start + open link (since v0.1.31). `tools/ci/feature-test.sh <apk> <package>` is a manual emulator check (test pages in `tools/ci/pages/`, taps by accessibility text via `where.py`, screenshots `smoke-feat-*.png`, needs `set -u` care); run it only when a feature really needs the emulator, it takes about 20 minutes on 2 slow CPUs and the emulator then throws ANRs. Docs-only pushes: put `[skip ci]` in the message.

## 7. Verified vs unverified
Verified every build (APK checks): signing fingerprint, 10 permission lines, new strings in the dex, update patch rebuilds the new APK byte for byte, emulator start + open link (when the smoke job does not flake).
Seen working on the CI emulator in screenshots (not on a phone), builds 0.1.23 to 0.1.28: page questions (alert, confirm, select list, location, camera+microphone, popup, text prompt with the heartbeat page), page menu find with counter, long-press link and image menus, Copy link, Save image and a file download landing in Downloads, bookmarks end to end, fullscreen entering (bars gone, landscape).
NOT verified on a phone: everything since 0.1.19. Especially: that uBlock Origin really starts and blocks (on the emulator `Extensions.list` was still empty after 10 s and one intermittent ANR of Sheer showed once, not reproduced; logs are `SheerExt` lines), the whole v0.1.34 batch (quick menu, swipe-down hide, Downloads tab, library pages, extension manager, installing from addons.mozilla.org through "Add to Firefox", desktop site switch), the page-crashed-on-exit fix, the Smoothness / Compiled code readouts, and whether any scrolling optimisation helped.

## 8. Decisions and why
- Engine is PINNED. Firefox now ships every 2 weeks (since Sept 2026). A new engine makes the next update big (patch size unmeasured), and it is a security trade-off. Bump only when the user asks and is on Wi-Fi: run the workflow with `gecko=latest`, or edit the pin.
- Google is the default search engine at the user's request (Settings notes Google can log searches). `se2` key so the default is Google for existing installs.
- Page insets are Compose padding, not Gecko's dynamic toolbar API (its behaviour for bottom bars was unclear and content was hiding under bars).
- QWEA0/Liquid-Glass-Android was considered and NOT used: it is a View-system library whose README says not to use it from Compose (do not wrap it in AndroidView), it has native code for arm64/armv7 only,
  and it would mean rebuilding the page and address bar as Views. Instead the Kyant glass is tuned to look like its demo: clear glass = no blur, strong lens at the rim (16/32 dp with depth and chromatic aberration),
  tint about 17% black in dark and 5% black in light, shadowed text (`tsg`). "Frosted glass" in Settings is the readable blurred alternative.
- The moving bubble in the tab bar keeps a gentle lens (5/8 dp, no colour fringes) so icons and labels do not smear.
- No auto update checks. The updater only touches the network when the user taps. GitHub sees their IP.
- Bitwarden: use the Bitwarden browser extension from AMO once extensions and toolbar popups exist. A native Bitwarden client is post-v1: the SDK `sdk-internal` is GPL v3 or the Bitwarden SDK license, Sheer would have to be GPL v3,
  `com.bitwarden:sdk-android` is on GitHub Packages and needs a CLASSIC token with read:packages, Bitwarden wants unofficial clients to register a client identifier. Gecko is MPL 2.0.
- Native messaging only works for privileged built-in extensions talking to the app, so extensions that need a desktop companion stay broken.

## 9. Known issues and open threads
- **Scrolling lag (unsolved, the owner's main complaint)**. Firefox is smooth on their A52, Sheer is not. Their Smoothness report on 0.1.18 at 60 Hz: average 31.5 ms per frame, 97% slower than 16.7 ms, 25% slower than 33 ms, worst 103 to 141 ms, and hiding the bars while scrolling changed NOTHING, so glass is probably not the cost (assuming the bars really hid: nobody confirmed the scroll signal fires). Suspects: the TextureView route plus Compose `layerBackdrop` layering. Tried: baseline profile + ProfileInstaller (effect only after the phone's idle dexopt), loading-bar recomposition fix, Calm glass (small effect), skipping the hidden background, frame meter with breakdown (UI thread / hand-off / swap / GPU). Not worth repeating: a SurfaceView page in this layered Compose screen shows a blank page AND freezes the app (ANR), forced compile on the emulator changed neither start time nor scroll, shared-glass-capture and library swaps (Glasmio, QWEA0, Prismal, Cloudy, ntvien perf branches) would gain 6 to 17% at most and none removes the TextureView cost. Still open: a plain test screen that hosts only GeckoView (TextureView vs SurfaceView, no glass, no Compose) to see whether the TextureView itself or Sheer's layers are slow; the PixelCopy hybrid (keeps refraction on a SurfaceView, glass lags the page); asking the owner for Smoothness numbers (breakdown lines) and what Settings > About > Compiled code says. The owner said they would send results later.
- **uBlock start is unverified** (see section 7). If the owner reports an empty extension list or freezes: read `SheerExt` log lines (`Extensions.kt` logs start, built-in ready, installed list, toolbar button), Settings > About > Recent stops now shows the main-thread stack of a freeze. A delayed start of the extension (after the first page loads) is the first thing to try if it competes with startup.
- A JS `prompt()` answered after typing in the field once left the page looking unchanged on the emulator while the page's JavaScript did get the value (heartbeat test showed `v=Sam`). Probably a repaint issue. Do not `clearFocus()` before answering a `<select>` (Gecko then withdraws the list): it is only done for questions with a text field.
- Not done: HTTP auth prompt, remembering a site's permission answer, native date/time/colour pickers, Passwords screen, a real download manager (progress, pause, notifications), per-extension permission editing, the privacy audit (what Sheer still connects to: Mozilla services in the engine, addons.mozilla.org only when asked, GitHub only for the opt-in updater).
- Bookmarks and Downloads lists are plain SQLite on the phone, no sync anywhere.

## 10. Lessons already paid for
- Glass layer self-sampling crash (section 5). TextureView is used so the glass can see the page; a SurfaceView would not be captured and ignores parent alpha.
- GeckoView content processes are named `<pkg>:sandboxed_tab_...`, not `:tab`.
- `resValue` needs `buildFeatures { resValues = true }`. `statusBars` needs its own import. Kotlin 2.4 rejects `arrayOf(String, Long)` as an intersection type.
- Tabs were saved only on stop, so a kill lost them. Now saved ~1.5 s after every change.
- Release assets can return 5xx: retry. raw.githubusercontent.com caches about 5 minutes: use the API contents endpoint with `?ref=` for fresh files. A new push cancels the run in progress.
- Docs-only commits: put `[skip ci]` in the message so no build or release is made. Do not push while a run you care about is in progress.
- Read GeckoView signatures from the shipped APK with `tools/dexapi.py` before writing code against them; most builds in this session compiled first time that way.
- Kotlin pitfalls seen: a `when` used as the last statement of a Unit lambda still needs `else -> {}` to be safe; `Array<out String>` overrides of Java `String[]`; local `fun`s inside composables work; `lateinit` locals are fine; prefer named arguments with trailing lambdas for `Ask(...)`.
- Compose + accessibility: add `Modifier.semantics { contentDescription = "..." }` to icon-only buttons (helps tests and TalkBack).
- GPL: uBlock Origin is bundled unmodified (translations and signature folder removed). Mention in README is done; keep its `LICENSE.txt` in the folder.

## 11. Suggested next steps (ask the user which first; they usually say "go")
1. Get their test results on 0.1.34 (quick menu, swipe-down hide, Downloads tab, extensions list, AMO install, page-crashed fix) and the uBlock status; fix what they report.
2. Scrolling lag: ask for fresh Smoothness numbers (with the breakdown lines) and the Compiled code readout; then decide between the plain-host GeckoView test screen and the PixelCopy hybrid. Keep refraction.
3. Privacy audit and an honest list of what Sheer connects to (also covers the new add-on site traffic).
4. Download manager (progress, pause/resume, notification), remembering permission answers, HTTP auth prompt.
5. Later: engine bump (only when asked and on Wi-Fi), native Bitwarden client.
