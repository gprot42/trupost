0.2.13
Version code: 213

The app's version. The build reads the first line, so keep it as just the number: major.minor.patch.
The Android version code is worked out from it (major × 10000 + minor × 100 + patch), so each part stays below 100.
The second line repeats that code for F-Droid's update checker, which can only read numbers from a file; the build
stops with an error if the two disagree, so they can't drift apart.
Raise both before each release; a release build refuses to install over one with a higher number.
