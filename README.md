# Motion cues

Motion cues is an Android app that shows motion-responsive dots over other apps to help reduce motion sickness while travelling in a car, bus, or train.

## Features

- Manual start, pause, and stop controls.
- Independent overlays on each active display, including devices with two built-in screens.
- Full-screen, focus, and edge-only dot layouts.
- Opt-in automatic activation using Android's built-in location providers. Enable **Automatic vehicle activation** in the app and grant location permission. The app waits for sustained travel speed before showing cues and keeps them visible through short stops.
- Automatic activation uses speed rather than trying to identify a specific vehicle type. It can work for cars, buses, and trains when Android can obtain reliable location updates. GPS reception, tunnels, location accuracy, and device firmware can affect detection.

Automatic activation needs location permission. The app does not use Google Play Services Activity Recognition, so it does not depend on that API being available on the device.

## Screenshots

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/main.png" alt="Main screen" width="300" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/dots.png" alt="Overlay dots screen" width="300" />

## License

This project is licensed under `GPL-3.0-only`.

See [LICENSE](LICENSE) for the full text.
