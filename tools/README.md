# Tools

## A private signing key

Everything is signed with the public `app/debug.p12` until the owner makes a key. Once:

    keytool -genkeypair -storetype PKCS12 -keystore vpsbuddy.p12 -alias vpsbuddy -keyalg RSA -keysize 4096 -validity 10000 -dname CN=VPSBuddy

Keep `vpsbuddy.p12` and its password somewhere safe and outside the repository: without them no update can be made.
For CI add two repository secrets: `SSHPAL_KEYSTORE_BASE64` (`base64 -w0 vpsbuddy.p12`) and `SSHPAL_KEYSTORE_PASSWORD`.
By hand:

    SSHPAL_KEYSTORE=vpsbuddy.p12 SSHPAL_KEYSTORE_PASSWORD=… tools/sign-release.sh app-release.apk vpsbuddy.apk

It uses key rotation: the result installs over an app signed with the public key and keeps its data. From then on
nothing signed with the public key installs over it.

## Tests with a real server

`lab-sshd.sh start <folder>` runs an sshd as the current user on 127.0.0.1:2299 with its own keys, home folder and
tmux socket. `stop` ends it together with its tmux.

- `LabTest` runs the app's connection against it: `SSHPAL_LAB=<folder> SSHPAL_HOST_JNI=<folder> ./gradlew testDebugUnitTest`.
- `ShotTest` also draws the screens to `SSHPAL_SHOTS=<folder>`.
- `SSHPAL_HOST_JNI` holds `libjni_cb_term.so`, termlib's native part built for this machine from its tag 0.4.0.
- `stand-in-docker.py` answers like `docker` in the shapes of its JSON, for tests on machines that have none.
- `emulator_test.py` drives the real app on an emulator; `.github/workflows/smoke-test.yml` shows how. Its screenshots
  are on the branch `ci-shots`.
  There is no picture of the app lock: while Android's own PIN dialog is open, `screencap` returns nothing. The app's
  "Block screenshots" is off in the test, so this is most likely Android protecting its dialog. That the terminal stays
  hidden until the PIN is typed is checked from the list of things on the screen instead.
