<p align="center">
  <img src="docs/icon.svg" width="96" height="96" alt="">
</p>

<h1 align="center">Hearsay</h1>

<p align="center">
  <b>An automatic call recorder for Android.</b><br>
  Records every phone call by itself. No root, no ads, no account and no internet access.
</p>

<p align="center">
  <img src="docs/screenshots/main.png" width="300" alt="The main screen, drawn as an answering machine: a moon key for dark mode, a green display showing 06 recordings, the red recording light and its switch, Audio source and Setup keys, and the recordings on a paper card grouped by day">
  &nbsp;&nbsp;
  <img src="docs/screenshots/main-dark.png" width="300" alt="The same screen in dark mode, with the player open and the top folded away so the recordings fit above it. The player's display shows the call, a level meter and the time, above Play, skip, Speed, Boost, Share, Erase and Stop keys">
</p>

## What it does

- **Records every call by itself.** Recording starts when a call connects and stops when you hang up, for incoming and outgoing calls. There's nothing to press.
- **Installs like any other app.** It doesn't need root, Shizuku, ADB or a computer, and keeps working after the phone restarts.
- **Names each recording after the caller**, with their number, and groups recordings by day.
- **Makes the other person easier to hear.** Your own voice is usually much louder in a call recording, so the player raises the quieter voice to match.
- **Easy to play back.** Tap or drag along the waveform to jump around, skip 10 seconds, or play at 1.5× or 2×.
- **Saves ordinary audio files.** Recordings are `.m4a` files in **Recordings/Call recordings** on your phone. They show up in the Files app and stay there if you uninstall the app.
- **Keeps everything on your phone.** The app has no internet permission, so it can't upload anything, show ads or track you.
- **Walks you through setup** one step at a time, and tells you later if something stops it from recording.

## Before you start

- You need **Android 12 or newer**.
- Only regular phone calls are recorded. WhatsApp, Telegram, Signal and other internet calls are not.
- Android only lets the phone's own dialer get a direct copy of call audio, so Hearsay records through the microphone. Your voice is always clear; the other person can be quieter. See [What to expect from the sound](#what-to-expect-from-the-sound).
- **Check the law where you live.** Some countries require telling the other person that you're recording.

## Install

In short: download the APK from Releases, install it, open the app and follow the setup screen. Here's each step in detail.

### 1. Download the APK

On your phone, open the [latest release](../../releases/latest) and tap the `.apk` file under **Assets**.

Downloaded it on a computer instead? Copy it to your phone by USB cable, Google Drive or email.

### 2. Install it

1. Open the downloaded file: tap the download notification, or find it in the **Files** app under **Downloads**.
2. If Android says your browser or Files app isn't allowed to install apps, tap **Settings**, turn on **Allow from this source**, and go back.
3. Tap **Install**.

**If Google Play Protect gets in the way.** Play Protect warns about apps that don't come from the Play Store, and it's stricter with apps that use Accessibility and the microphone, as this one has to.

- If you see **More details**, tap it, then **Install anyway** (on some phones it's **Install without scanning**).
- If you only get an **OK** button, Play Protect has blocked the install. Open the **Play Store**, tap your profile picture, then **Play Protect**, then **⚙** (top right), and turn off **Scan apps with Play Protect**. Install the APK, then turn scanning back on.
- On Samsung phones, also turn off **Settings → Security and privacy → Auto Blocker** while you install, and turn it back on afterwards.

All of the app's source code is in this repository, if you'd like to check what it does first.

Google is also rolling out a rule, country by country, that phones with Google Play only install apps from verified developers. Google says experienced users will still be able to install other apps through an "advanced" install flow or with ADB.

### 3. Set up

Open **Hearsay**. A setup screen takes you through three steps, one at a time. Each step ticks itself off and moves on as soon as it's done. It takes about a minute.

| Step 1: permissions | Step 2: Accessibility | All set |
| :---: | :---: | :---: |
| <img src="docs/screenshots/setup-permissions.png" width="240" alt="Setup step 1, listing the Microphone, Phone, Call logs and Notifications permissions"> | <img src="docs/screenshots/setup-accessibility.png" width="240" alt="Setup step 2, with numbered instructions for turning Hearsay on in Accessibility"> | <img src="docs/screenshots/setup-done.png" width="240" alt="The summary page: You're all set, with all three steps ticked"> |

#### Step 1: Microphone and phone access

Tap **Allow** and allow each prompt.

- **Microphone** and **Phone** are required. The app records through the microphone, and needs to know when a call starts and ends.
- **Call logs** is optional. It puts the caller's name and number in each recording's name. Without it, recordings are named by date and time only.
- **Notifications** is optional. It shows "Recording call…" during a call.

If you refuse a required permission twice, Android stops asking. The setup screen then shows **Open App info**: tap it, then **Permissions**, and allow **Microphone** and **Phone**.

#### Step 2: Turn on Hearsay in Accessibility

Android only lets apps record calls if they're turned on in Accessibility.

1. Tap **Open Accessibility**, then **Hearsay**. It's usually under **Downloaded apps** or **Installed apps**.
2. Turn on **Use Hearsay** and tap **Allow**.
3. The app brings you back by itself.

Android warns that this gives the app full control of your device. That's the standard warning for every Accessibility app. Hearsay's service is set up to read nothing on the screen and do nothing on it; you can check this in [accessibility_config.xml](app/src/main/res/xml/accessibility_config.xml).

> [!NOTE]
> **Is Hearsay greyed out, with "Controlled by Restricted Setting"?** Android 13 and newer blocks this switch for apps installed from a file. The setup screen shows these extra steps when that happens, and ticks them off as you go:
>
> 1. Tap **Open Accessibility**, then the greyed-out **Hearsay**. Close Android's message and go back to the app. Android only offers the next option after you've tried once.
> 2. Tap **Open App info**, then **⋮** in the top corner, then **Allow restricted settings**. If asked, confirm with your PIN or fingerprint. Go back to the app.
> 3. Tap **Open Accessibility** again and turn on Hearsay as described above.
>
> <img src="docs/screenshots/restricted-greyed-out.png" width="300" alt="Android's Accessibility settings with Hearsay greyed out: Controlled by Restricted Setting">
> &nbsp;
> <img src="docs/screenshots/restricted-allow.png" width="300" alt="App info for Hearsay with the ⋮ menu open, showing Allow restricted settings">

#### Step 3: Let it run in the background (recommended)

Tap **Allow**, then **Allow** again in Android's prompt, so the phone doesn't stop the app to save battery. Hearsay does nothing between calls, so it uses almost no battery.

- On **Xiaomi, Redmi and POCO** phones, also turn on **Autostart** in App info. The setup screen has a button that takes you there.
- On **Huawei and Honor** phones, also go to **Settings → Battery → App launch**, find Hearsay and turn off **Manage automatically**.

You can tap **Skip**, but some phones may then stop recording after a while.

### 4. Make a test call

Call someone for a few seconds and hang up. The recording appears at the top of the list in Hearsay. Tap it to play it back.

That's it. The main screen now says **Recording every call** with the red light on, and every call is recorded until you slide the switch next to it off.

## Using the app

The app looks like an answering machine. The display at the top shows how many recordings there are and who the newest one is with.

- **The list.** Recordings are grouped by day. Each one shows its number (the oldest is 01), the time, who the call was with, an arrow for incoming (↙) or outgoing (↗), and how long it lasted. The list scrolls inside its card, and the top of the screen stays put. On a short screen, such as a phone on its side, the whole screen scrolls instead.
- **Playing.** Tap a recording to play it in the player at the bottom of the screen; tap it again to pause. The player's display shows the call and a level meter: tap or drag along it to jump to any point. The taller columns are where people were talking. The **10** keys skip back or forward 10 seconds, and **Speed** changes it to 1.5× or 2×. While the player is open, the top of the screen folds away so more of the list fits above it.
- **Boosting the quieter voice.** The **Boost** key raises the quieter voice to match the louder one. It stays down with its green light on while it's on, which it is unless you switch it off. Switching it off plays the original. See [How the voice boost works](#how-the-voice-boost-works).
- **Sharing and erasing.** Use **Share** and **Erase** in the player, or long-press a recording to share it, open it in another app, or erase it.
- **Closing the player.** **Stop** stops playback, puts the player away and brings back the top of the screen.
- **Pausing recording.** Slide the switch next to **Recording every call** off. The red light goes out, and calls aren't recorded until you switch it back on.
- **Checking setup.** The **Setup** key says **All set** when everything is in place. Tap it to see the summary, and tap any step there to fix it.
- **Dark or light.** The key at the top right switches between light and dark. It shows a moon while the app is light and a sun while it's dark. Until you press it, the app follows your phone's dark theme setting.

## Where are my recordings?

On your phone, in **Recordings/Call recordings**. In the **Files** app, look under **Audio**, or browse to **Internal storage → Recordings → Call recordings**. Each file is named with the date, time, direction and caller, for example:

```
2026-12-10 09-12-04 incoming Alice Smith (+44 7700 900123).m4a
```

To copy them to a computer, connect the phone by USB, choose **File transfer** on the phone, and open the same folder.

Calls take about half a megabyte per minute. Uninstalling the app doesn't delete your recordings.

## What to expect from the sound

Android only lets the phone's own dialer get a direct copy of the call audio. Hearsay records through the microphone instead. So:

- **Your voice** is always recorded clearly.
- **The other person** is clear on many phones, and quiet on some. The voice boost, which is on by default, raises their voice to match yours.
- If they're still hard to hear, tap **Audio source** on the main screen, choose another source and make another test call. Putting the call on speakerphone always works.

### How the voice boost works

Android records a call as one mixed track, so the app tells the two voices apart by how loud they are. You speak right into the microphone, while the other person only reaches it faintly. The app raises their parts by the difference, and leaves your voice and long silences as they are. The waveform in the player shows the result.

- The app does this right after each call ends, so the recording is ready when you open it.
- Your recording is never changed. The boosted copy is kept in the app's cache, which Android clears when space runs low; the app makes it again when needed. **Share** and **Open in another app** always use the original.

## Troubleshooting

<details>
<summary><b>Play Protect won't let me install it</b></summary>

See [If Google Play Protect gets in the way](#2-install-it). If you only get an **OK** button, you need to turn off Play Protect scanning while you install, then turn it back on.

</details>

<details>
<summary><b>Hearsay is greyed out in Accessibility</b></summary>

Android 13 and newer blocks Accessibility for apps installed from a file until you allow it. Follow [the three extra steps](#step-2-turn-on-hearsay-in-accessibility); the setup screen walks you through them too.

</details>

<details>
<summary><b>There's no "Allow restricted settings" in App info</b></summary>

Android only shows it after you've tried to turn on the greyed-out switch. Open **Accessibility**, tap **Hearsay** once, close the message, then look in **App info → ⋮** again.

</details>

<details>
<summary><b>Calls stopped being recorded</b></summary>

Open Hearsay. If something is missing, the display says **NOT READY**, the light under it says **Not recording yet**, and there's a **Finish setup** button; tap it and follow the steps. The usual causes:

- **The app was force-stopped**, from App info or by a "cleaner" or "booster" app. Android then turns its Accessibility switch off.
- **The phone stopped it to save battery.** Do [step 3](#step-3-let-it-run-in-the-background-recommended) of setup.
- **Recording is switched off.** The screen then says **Recording is off**. Slide the switch next to it back on.

</details>

<details>
<summary><b>The other person is too quiet</b></summary>

Check that the **Boost** key in the player is down, with its green light on. If they're still quiet, try a different **Audio source** on the main screen and make a test call. Speakerphone always works. See [What to expect from the sound](#what-to-expect-from-the-sound).

</details>

<details>
<summary><b>Recordings don't show who the call was with</b></summary>

Allow **Call logs**: open **App info → Permissions → Call logs** and choose **Allow**. Recordings made from then on include the caller's name and number. Calls from hidden numbers never have one.

</details>

<details>
<summary><b>Does it record WhatsApp, Telegram or Signal calls?</b></summary>

No. Only regular phone calls.

</details>

<details>
<summary><b>Does it drain the battery?</b></summary>

No. It does nothing between calls. Allowing it to run in the background only stops the phone from closing it.

</details>

## Updating

Download the newer APK from [Releases](../../releases) and install it over the old one, the same way as the first time. Your recordings and settings stay. You'll probably need to get past Play Protect again.

If Android says the app can't be installed because it conflicts with the one you have, your copy was signed with a different key, for example because you built it yourself. Uninstall the old app first. Your recordings stay in Recordings/Call recordings.

## Uninstalling

Go to **Settings → Apps → Hearsay → Uninstall**. Your recordings stay in **Recordings/Call recordings**. Delete that folder in the Files app if you don't want them.

## Privacy and permissions

Hearsay has **no internet permission**, so Android doesn't let it connect to anything. There are no analytics, no ads and no account. Recordings only leave your phone if you share them.

| Permission | What it's for | |
| --- | --- | --- |
| Microphone | Recording the call | Required |
| Phone | Knowing when a call starts and ends | Required |
| Accessibility | Android only lets Accessibility apps use the microphone during a call. The service reads nothing on the screen and does nothing on it. | Required |
| Call logs | Putting the caller's name and number in each recording's name | Optional |
| Notifications | Showing "Recording call…" during a call | Optional |
| Running in the background | Stopping the phone from closing the app to save battery | Recommended |

## Recording calls and the law

Rules on recording calls differ by country, and sometimes by state or region. Some places require telling the other person, or everyone on the call, that you're recording. Check what applies where you live. You're responsible for how you use this app.

## Build it yourself

You need a recent version of [Android Studio](https://developer.android.com/studio). It's free.

1. Clone or download this repository.
2. In Android Studio, choose **File → Open** and select the project folder. Wait for the sync to finish. The first sync downloads the build tools and can take several minutes. If it asks to install a missing SDK platform, accept.
3. Choose **Build → Generate App Bundles or APKs → Generate APKs**. In older versions this is **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
4. When it finishes, click **locate**. The APK is `app/build/outputs/apk/debug/app-debug.apk`.

If you already have the Android SDK and JDK 17 or newer, you can build and install from the command line instead:

```sh
./gradlew assembleDebug        # on Windows: gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

Good to know:

- Debug builds are signed with a key that Android Studio creates on your computer. An APK built anywhere else, including the one in Releases, can't update yours in place. Uninstall first.
- `adb install` doesn't count as installing from a file, so Android doesn't block the Accessibility switch and the setup screen skips the restricted-settings steps. To see them, copy the APK to the phone and open it there.
- The app has no third-party libraries. It only uses what's built into Android.
- `./gradlew assembleRelease` signs the APK only if there's a `keystore.properties` file in the project folder, with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Git ignores that file, and the key itself is kept outside the repository. Without it, the release APK comes out unsigned.

## How it works

`RecorderService` is the Accessibility service. It listens for Android's phone-state broadcast. When a call is answered or dialled, it starts `MediaRecorder` (AAC, mono, 64 kbps) and writes a new file in **Recordings/Call recordings** through MediaStore. When the call ends, it stops recording, looks the call up in the call log to name the file, and starts making the boosted copy.

Everything is in [`app/src/main/java/app/simplecallrecorder/`](app/src/main/java/app/simplecallrecorder):

| File | What it does |
| --- | --- |
| `RecorderService.java` | The Accessibility service. Listens for "call started / call ended" and records in between. |
| `Recordings.java` | Creates, lists and renames files in Recordings/Call recordings, and reads the time, direction and caller back from each file name. |
| `MainActivity.java` | The main screen: the display, recording light and switch, settings keys, and recordings grouped by day. Opens the setup screen while the app can't record yet. |
| `SetupActivity.java` | The setup screen: permissions, Accessibility, running in the background, then a summary. Follows what you do in Settings and moves on by itself. |
| `SetupState.java` | Checks what the phone has allowed: permissions, Accessibility, running in the background, and whether Android probably blocks the Accessibility switch. |
| `RecordMark.java` | The ring-and-dot mark on the setup screen. The dot turns red once calls can be recorded. |
| `Player.java` | The player at the bottom: its display and keys, play/pause, skip, speed, seeking, and switching between the original and the boosted copy. |
| `WaveformView.java` | Draws the waveform as an LCD level meter and handles tapping and dragging on it. |
| `Waveform.java` | Works out the waveform from a recording, in the background, and caches it. |
| `BoostPlan.java` | Decides how much to raise each 20 ms of a call: finds the loud and the quiet voice by loudness and works out a smooth gain. Plain Java, no Android code. |
| `VoiceBoost.java` | Decodes a recording, applies the BoostPlan, and saves the result as a cached copy. |
| `Formats.java` | Turns times and lengths into text ("Yesterday", "3m 21s", "1:05"). |
| `Prefs.java` | The settings: recording on or off, audio source, and the voice boost on or off. |

The design is a 1990s answering machine: putty plastic (graphite in dark mode), raised keys, a green display and a paper card. It's built from plain Android views and drawables; there are no images.

The fonts are [Archivo](https://github.com/Omnibus-Type/Archivo) by Omnibus-Type for the text and [VT323](https://fonts.google.com/specimen/VT323) by Peter Hull for the display. Both are under the [SIL Open Font License](https://openfontlicense.org), and their licences are in [`app/src/main/assets/licenses/`](app/src/main/assets/licenses).
