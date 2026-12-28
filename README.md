# Motion cues

Motion cues is an Android app that shows motion-responsive dots over other apps to help reduce motion sickness while travelling in a car, bus, or train.

## Features

- Manual start, pause, and stop controls.
- Independent overlays on each active display, including devices with two built-in screens.
- Full-screen, focus, and edge-only dot layouts.
- Opt-in automatic activation using Google's Activity Recognition Transition API. It listens for entry into and exit from a vehicle and does not require a Google account sign-in. Enable **Automatic vehicle activation** and grant the Android Activity Recognition permission.
- Android LocationManager speed remains enabled as a parallel fallback and can also help detect fast travel such as trains when location updates are available. Location permission is needed for this fallback.
- The Google detector requires a working, authentic Google Play Services installation. When Play Services reports an unavailable or invalid service, the app logs that failure and continues using location speed if permission and a location provider are available.
- Activity Recognition reports a general in-vehicle state; it does not distinguish cars, buses, and trains.

## Screenshots

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/main.png" alt="Main screen" width="300" /> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/dots.png" alt="Overlay dots screen" width="300" />

## License

This project is licensed under `GPL-3.0-only`.

See [LICENSE](LICENSE) for the full text.
