# DMach+ An 8-track groovebox for Android with real-time synthesis

DMach+ started as a fork of [DMach](https://github.com/simonnorberg/dmach) by Simon Norberg. It retains the original drum synthesis at its heart and has since grown into an eight-track groovebox with its own instruments, sequencer, effects and live performance workflow.

Many thanks to Simon Norberg and the developers behind the open-source components that make DMach+ possible.

## Contents

[The idea behind it](#the-idea-behind-it) · [Screenshots](#screenshots) · [Download](#download-dmach---open-beta) · [Installation](#installation)

**[Features](#features-included-in-dmach)**

- [Instruments & Sound Design](#instruments--sound-design) · [Sequencer](#sequencer) · [Focus Mode & Quick Controls](#focus-mode--quick-controls) · [Effects & Modulation](#effects--modulation)
- [Live Performance](#live-performance) · [Presets & Sharing](#presets--sharing) · [WAV Rendering & Stem Export](#wav-rendering--stem-export) · [Themes & Appearance](#themes--appearance)

**[Build from source](#build-from-source)** · [Requirements](#requirements) · [Windows](#windows) · [Linux](#linux)

[Source and credits](#source-and-credits) · [Privacy](#privacy-and-known-limitations) · [Known limitations](#known-limitations) · [Feedback and contributions](#feedback-and-contributions)

## The idea behind it

DMach+ puts a drum machine and a synth on the Android device you already carry. It’s lightweight, free offline and open source.

We wanted something you could pick up for a quick jam or spend an evening exploring sound design and experimental sounds! The focus is creative and care free flow made especially for the touch controls of your device. Whenever sound design, experimental beats, live performance or plainly having fun, is your thing (in or out of the studio) DMach+ has you covered!

Do what you wanna do whenever, wherever!

## Screenshots

| Sequencer | POLY Mixer | Live |
|:---:|:---:|:---:|
| [![Sequencer in Meteor](docs/images/meteor-sequencer.jpg)](docs/images/meteor-sequencer.jpg) | [![POLY Mixer in Meteor](docs/images/meteor-poly-mixer.jpg)](docs/images/meteor-poly-mixer.jpg) | [![Live in Meteor](docs/images/meteor-live.jpg)](docs/images/meteor-live.jpg) |
| [![Sequencer in Oracle](docs/images/oracle-sequencer.jpg)](docs/images/oracle-sequencer.jpg) | [![POLY Mixer in Oracle](docs/images/oracle-poly-mixer.jpg)](docs/images/oracle-poly-mixer.jpg) | [![Live in Oracle](docs/images/oracle-live.jpg)](docs/images/oracle-live.jpg) |
| [![Sequencer in Regatta Light](docs/images/regatta-light-sequencer.jpg)](docs/images/regatta-light-sequencer.jpg) | [![POLY Mixer in Regatta Light](docs/images/regatta-light-poly-mixer.jpg)](docs/images/regatta-light-poly-mixer.jpg) | [![Live in Regatta Light](docs/images/regatta-light-live.jpg)](docs/images/regatta-light-live.jpg) |

## Download DMach+ - Open Beta

**[Download the latest release](https://github.com/Atr4pos/dmachplus/releases/latest)**

DMach+ is free, open source and works offline.

### Installation

1. Download the APK from the latest release.
2. Open it on your Android device.
3. Allow installation from this source if prompted.
4. Launch DMach+ and start making music!

**Requirements:** Android 9 or later.

Each release includes a SHA-256 checksum for file verification.

DMach+ is currently in open beta. Feedback and bug reports are welcome!

## Features included in DMach+

### Instruments & Sound Design

- **6 synthesized drum voices** - KICK, SNARE, HIHAT, TOM, CLAP and COWBELL, each with its own dedicated sound design controls.
- **PolyLogue (POLY)** - A powerful polyphonic synthesizer with 3 morphing oscillators, dual filters, FM, ring modulation, waveform folding and up to 8 notes of polyphony.
- **BASS** - A bassline and acid-inspired synthesizer with 2 oscillators, a sub-oscillator, noise generator, FM, a driven multimode filter, glide, slides, accents and extra bottom spice! Supports Mono, Unison and up to 4 notes of polyphony.

### Sequencer

- 8 independent sequencer tracks, each with its own dedicated instrument.
- Adjustable pattern length from 8 to 64 steps.
- Independent track lengths for creating polymeters and evolving patterns.
- Real-time tempo control from 1 to 420 BPM and Swing from 0 to 50%.
- Individual step pitch and velocity editing.
- Polyphonic step sequencing with chord support for both synthesizers.
- Draw and erase steps with a swipe of your finger.
- Copy and paste steps while the sequencer is running.
- Real-time recording and visual velocity feedback.

### Focus Mode & Quick Controls

- **Quick Controls** - Access essential sound parameters directly from the sequencer without interrupting your creative flow.
- **Focus Mode** - Dive deeper into sound design with dedicated editing panels for each instrument.
- Fully adjustable drum synthesis with expandable X/Y pads and customizable parameter assignments.
- Dedicated oscillator mixers, filters, envelopes and modulation controls for both synthesizers.
- Real-time parameter adjustments with precise numerical feedback.
- Save and recall individual instrument presets independently of your patterns.

### Effects & Modulation

- **Tape Delay** - Airwindows TapeDelay2 with tempo sync, feedback, filtering and flutter.
- **Reverb** - Valley Plateau with extensive control over space, diffusion, decay and modulation.
- **Saturation** - Add warmth, harmonics or aggressive distortion to individual instruments and the master mix.
- **Modal Resonator** - Explore pitched resonances, experimental textures and rhythmic echoes.
- Independent effect sends for all 8 instruments.
- **4 assignable LFOs** with multiple waveforms, tempo synchronization and free-running rates.
- Up to 64 modulation routes with adjustable depth and polarity.
- Modulate instrument parameters, panning, effect sends, effect parameters and even ratchet rates in real time!

### Live Performance

Transform your presets into live performance instruments!

- 8 dedicated performance pads with real-time visual feedback.
- Individual track muting, volume, panning and effect sends.
- Dual customizable X/Y pads for expressive, real-time sound manipulation.
- Playable synth keyboards and chromatic drum pads with pitch bend and octave controls.
- Ratchets and continuous rolls with 10 rhythmic divisions, ranging from 1/4 to 1/64T, including triplets.
- Real-time pitch randomization for individual instruments, chords and rolls.
- Combine ROLL and RND for instant experimental fills and variations.
- Edit your sequence and step velocities while performing.
- Record your entire live performance directly to a stereo WAV file.

### Presets & Sharing

- Explore a collection of Factory presets or build your own User library.
- Save complete presets including patterns, sounds, mixer settings, effects, modulation and Live performance settings.
- Dedicated BASS and POLY instrument banks for saving and recalling individual synth sounds.
- Swap synth sounds during playback while keeping your sequence intact.
- Import, export and share complete presets or individual synth sounds as lightweight, editable text files.
- Exchange your creations with other DMach+ users and build your own sound collections!

### WAV Rendering & Stem Export

- High-quality offline audio rendering.
- **Normal** - 44.1 kHz / 16-bit stereo WAV.
- **Max** - 48 kHz / 24-bit stereo WAV.
- **Stems** - Export all 8 individual instruments and a separate effects track in 48 kHz / 32-bit floating-point stereo WAV, alongside a 24-bit master reference, conveniently packed into a single ZIP file.
- Perfectly aligned stems ready for further mixing and processing in your favorite DAW.
- Adjustable rendering length with Auto, 2x, 4x and 8x pattern repeats.
- Optional effect tails to preserve natural reverb and delay decay.
- Save your creations locally or share them directly with your friends (to annoy them!).

### Themes & Appearance

- 20 carefully crafted color themes, including 9 dark and 11 light palettes.
- From subtle, studio-inspired colors to vibrant, experimental combinations.
- Dynamic velocity-sensitive step colors with distinct playback highlights.
- Consistent styling across Sequencer, Focus and Live modes.
- Your preferred theme is saved independently of your presets.

Pick your colors and make DMach+ your own!

## Build from source

### Requirements

- Eclipse Temurin JDK 21
- Android SDK Platform 36
- Android SDK Build Tools 35.0.0
- Android NDK 28.1.13356709
- CMake 3.22.1
- Python 3

Set `ANDROID_HOME` to your Android SDK directory and make sure Python 3 is available as `python` on your PATH.

### Windows

```powershell
.\gradlew.bat :app:assembleDebug
```

### Linux

```bash
./gradlew :app:assembleDebug
```

For an unsigned Release APK, run the following command from the project root.

```bash
./gradlew --no-daemon --no-build-cache --no-scan :app:assembleRelease
```

The unsigned APK is in `app/build/outputs/apk/release/`. The build uses the bundled source archives in `pd53/archives/` and requires Python 3 on the path as `python`.

Run these commands from the project root. The first build requires internet access to download Gradle and dependencies unless they are already cached.

The generated Debug APK is located in `app/build/outputs/apk/debug/`.

Alternatively, open the project in Android Studio and run the app module using the Debug build variant.

## Source and credits

The `app` module contains the Android interface, sequencer, audio effects and Pure Data patches. The default engine builds Pure Data 0.57 in `pd53`.

The build uses individual Pure Data patches in `app/src/main/pd/` and six native source archives in `pd53/archives/`. The preparation script verifies the native inputs against [pinned hashes](scripts/prepare-pd57o.py).

Special thanks to the creators and contributors of Pure Data, libpd, Cyclone, Zexy, Kortholt, Oboe, Plateau, Airwindows, ChowDSP, Big Bottom and Polylogue.

DMach+ is distributed under the [GNU General Public License v3](LICENSE).

For individual component licenses, attribution and source information, see the [Third-party notices](THIRD_PARTY_NOTICES.md).

Co-created with Codex

## Privacy and known limitations

DMach+ works offline. No account or internet connection is required to create music, save presets or render audio.

### Known limitations

DMach+ is currently in open beta. Audio performance and latency may vary depending on your device.

## Feedback and contributions

Contact the author through the [official DMach+ website](https://dmachplus.neocities.org/).

Use the repository’s [Issues](https://github.com/Atr4pos/dmachplus/issues) tab to report bugs or suggest features.

For bug reports, please include your device model, Android version, DMach+ version and the steps that led to the problem. For audio-related issues, describe what you heard and what you expected.

Feature suggestions are always welcome! Tell us what you'd like to create and how DMach+ could help you achieve it.

Contributions are welcome via pull requests. Please describe your changes and how you tested them.

Have fun making music!
