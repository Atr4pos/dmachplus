# DMach+ an 8 track Groovebox for Android with real time synthesis+

DMach+ started as a fork of [DMach](https://github.com/simonnorberg/dmach) by Simon Norberg. It retains the original drum synthesis at its heart and has since grown into an eight-track groovebox with its own instruments, sequencer, effects and live performance workflow.

Many thanks to Simon Norberg and everyone who contributed to the original project and to the creators of the code that the other modules use.

## The idea behind it

DMach+ puts a drum machine and a synth on the Android device you already carry. It’s lightweight, free offline and open source.

We wanted something you could pick up for a quick jam or spend an evening exploring sound design and experimental sounds! The focus is creative and care free flow made especially for the touch controls of your device. Whenever sound design, experimental beats, live performance or plainly having fun, is your thing (in or out of the studio) DMach+ has you covered!

Do what you wanna do whenever, wherever!

Sequencer mode is your starting point in your musical journey

![DMach+ Sequencer showing eight tracks and a 16-step grid](docs/images/sequencer.jpg)

Live mode transforms your presets into live performance instruments

![DMach+ Live mode with performance pads, track controls and recording](docs/images/live.jpg)

## Features included in DMach+ 

    6 mono drum voices KICK, SNARE, HIHAT, TOM, CLAP, COWBELL
    PolyLogue: A powerful synth voice, with 3x multi morph OSC's and dual moog based filters (8 notes o polyphony)
    BASS: A bassline/acidlike synth with 2xOSCs, experimental glide and accents and extra bottom spice (4 notes of polyphony)
    8 Sequencer tracks (adjustable from 4 to 64 steps) each one with it's own dedicated, unique voice. Independant steps per sequencer line is supported (Polymeters)
    BPM & Swing Real Time control and the ability to save, import or share your own presets
    Render your creation with a high quality renderer with full stem export.
    More than 120+ parameters for X/Y real time control in meaningful pairs (outdated, make it current)
    Dice Button Randomizer for instant Pattern / Sound / Panning (selective) generation
    Export in 48Khz 24bit Wav file & share button (to annoy your friends!)
    Live mode with ratchets, randomizers and real time recording for jamming/live performance (improve this section also with a better description of the live mode)


## Install DMach+

You’ll need a phone or tablet running Android 9 or later. Download the APK from [GitHub Releases](https://github.com/Atr4pos/dmachplus/releases) and open it on your device. Each release includes a SHA-256 checksum.

## Build from source

Install Eclipse Temurin JDK 21, Android SDK Platform 36, NDK 28.1.13356709 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory. Make Python 3 available as `python` on your PATH. The Windows development environment uses Python 3.13.

From the project root on Windows, run

```powershell
.\gradlew.bat :app:assembleDebug
```

On Linux, use `./gradlew :app:assembleDebug`. A clean Ubuntu 24.04 build passed on GitHub Actions. The first build needs internet access to download Gradle and dependencies unless they’re already cached.

Install the Debug APK from `app/build/outputs/apk/debug/` on your device. You can also open the project root in Android Studio and run the app module with the Debug variant.

## Source and credits

The `app` module contains the Android interface, sequencer, audio effects and Pure Data patches. The default engine builds Pure Data 0.57 in `pd53`. The build uses individual Pure Data patches in `app/src/main/pd/` and six native source archives in `pd53/archives/`. The preparation script checks the six native inputs against [pinned hashes](scripts/prepare-pd57o.py).

Thanks also to the contributors to Pure Data, Cyclone, Zexy, Kortholt, Oboe, Plateau, Airwindows, ChowDSP and Polylogue. See the [GPLv3 license text](LICENSE) and the notices included with individual components.

Co-created with Codex

## Privacy and known limitations

You can sequence a pattern and export a WAV offline. The main app manifest doesn’t request Internet access. We still need to check the final Release manifest and dependencies.

A brief crackle has been reported when returning to the app during playback. If you hear it, please mention where you were in the sequence and whether playback continued.

## Feedback and contributions
Contact the author through the [official DMach+ website](https://dmachplus.neocities.org/).

Use the repository’s Issues tab to report a bug or suggest a feature. For feature ideas, tell us what you’re trying to play or change and where you get stuck.

For bugs, include your device model, Android version, DMach+ version and the steps that led to the problem. If something sounds off, describe what you heard and what you expected. Check screenshots and recordings for personal details before sharing.

In a pull request, explain what changed and how you checked it. For audio changes, include the tempo, pattern and what to listen for so someone else can try the same comparison.
