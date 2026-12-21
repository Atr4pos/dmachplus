# Third-party source notices

DMach+ builds on [DMach](https://github.com/simonnorberg/dmach) by Simon Norberg and contributors. See the [project license](LICENSE). Individual components retain their own licenses, copyright notices and disclaimers.

DMach+ modifies DMach's Android interface, sequencer, instruments, effects and audio engine. The modified project is distributed under the GNU GPL v3. This source snapshot was updated on 21 December 2026.

## Pure Data patches

The original patch ZIP and project license match the Git objects in [DMach's source tree](https://api.github.com/repos/simonnorberg/dmach/git/trees/434479ae789ba58b7cbef9e08b6886a9d8c93c20?recursive=1) at `app/src/main/res/raw/dmach.zip` and `LICENSE`.

Four files in [app/src/main/pd](app/src/main/pd) are unchanged from the DMach patch bundle with SHA-256 `d9bbb61086b54d98061d6d56a3dc736b3d2cbd6240190553aa28e5d7d415ddd8`. They are `808_state.pd`, `blocksize_in_ms.pd`, `linear_pan~.pd` and `pan_core~.pd`. Both pan patches credit Hans-Christoph Steiner (© 2004) and state that they were released under the GNU GPL. The other two carry no individual license statement. Other patches in that directory include DMach+ changes and additions.

## Native engine and bridge

Each ZIP in [pd53/archives](pd53/archives) contains a selection of unmodified files from the indicated snapshot. The root folder inside each ZIP identifies the snapshot. Its license text and the notices in individual files apply to the retained sources.

| Archive | Snapshot | Credits and notices in the archive |
| --- | --- | --- |
| `cyclone.zip` | pd-miXedSon `ca4de7565ff1ab26ab41a4f015a8158c76127f55` | krzYszcz and others. Standard Improved BSD License in `LICENSE.txt`. |
| `kortholt.zip` | Kortholt `a0f385db55bdb0b7e572e37a08820504d66768be` | Copyright 2019 Simon Norberg. Apache License 2.0 in `LICENSE`. |
| `libpd.zip` | libpd `ba0dc63262901d658af8bbda5e619a60fa975e78` | Peter Brinkmann and the libpd team. Standard Improved BSD License in `LICENSE.txt`. |
| `oboe.zip` | Oboe `e40043061cc94df965fda802938b0989f201e86c` | Google Inc., Android Open Source Project and contributors. Apache License 2.0 in `LICENSE`. See `AUTHORS`, `CONTRIBUTORS` and `MODULE_LICENSE_APACHE2`. |
| `pd57.zip` | Pure Data 0.57-0 | Miller Puckette and others. Standard Improved BSD License in `LICENSE.txt`. See individual file notices, including IRCAM's expression code and Takuya Ooura's FFT code in `src/d_fft_fftsg.c`. |
| `zexy.zip` | Zexy `fb3fa5ec8f426252c9d161a7dca6a4c072302c57` | IOhannes m zmölnig and contributors. See `AUTHORS` and `LICENSE.txt`. Both `z~.c` and `limiter~.c` specify GPL version 2 or later. |

Pure Data's FFT implementation is based on Takuya Ooura's [FFT package](https://www.kurims.kyoto-u.ac.jp/~ooura/fft.html), copyright 1996–2001. The source retains Pure Data's description of its changes.

### Changes during preparation

[prepare-pd57o.py](scripts/prepare-pd57o.py) verifies the archive hashes, then modifies working copies for DMach+. The script contains the exact edits.

- Kortholt changes cover CMake configuration and `PdBase.kt` message handling. [pd53/pd57o](pd53/pd57o) supplies the player, native bridge, audio and recording code.
- Oboe changes affect callback handling in `FilterAudioStream.h`, `AudioStreamAAudio.cpp` and `LatencyTuningCallback.cpp`, and sample conversion in `WaveFileWriter.h` and `WaveFileWriter.cpp`.
- libpd changes cover JNI, print and message queues, processing and tracing. The build uses Pure Data's MIDI implementation, adapts `d_soundfile.c` for recording and changes the delay buffer index in Zexy's `z~.c`.

## Gradle Wrapper

The [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html) includes the launcher scripts and `gradle/wrapper/gradle-wrapper.jar`. The scripts retain their original copyright notices. Gradle is licensed under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). A copy of that license is included in `pd53/archives/oboe.zip` as `LICENSE`.

## Other components

Chakra Petch Medium is distributed under the [SIL Open Font License 1.1](app/src/main/assets/Chakra-Petch-OFL.txt).

See the [app's bundled notices](app/src/main/assets) for Big Bottom, Plateau and Polylogue, and [license texts](app/src/main/assets/licenses) for Airwindows, ChowDSP and Pure Data.
