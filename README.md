# Pentax Wi-Fi SDK

A Java 17 prototype for the Pentax K-1 II. It uses the camera's local HTTP interface directly and requires no Ricoh SDK. This is a separate project from Pentax Companion.

Join the camera's Wi-Fi network in Windows Settings and close other remote shooting apps. Use single-frame drive mode. With Java 17 on PATH, unzip the distribution, open PowerShell in its root, and run:

```powershell
.\bin\pentax-wifi.bat info
.\bin\pentax-wifi.bat list sd1
.\bin\pentax-wifi.bat shoot
.\bin\pentax-wifi.bat shoot --af
.\bin\pentax-wifi.bat download sd1 100PENTX IMGP0001.JPG .\shot.jpg
```

Use the folder and filename printed by your camera. The shoot command prints three tab-separated fields: storage, folder and filename. When it prints `auto`, use `auto` as the download storage argument to let the camera resolve the file. If that fails, use `list sd1` or `list sd2` and specify the matching slot. The CLI saves the original bytes and refuses to overwrite an existing file.

`shoot` sends a single shutter command and checks the returned photo identity against the last photo. Avoid pressing the camera shutter or using another remote while this check runs. If the result is unknown (exit 4), inspect the camera before taking another picture. A camera rejection exits with 3. Gallery listing can fail temporarily while the camera indexes the card.

Build with `.\gradlew.bat installDist distZip` from source. The distribution is under `build/distributions`. The Java client is independent of the CLI and is used by the Android Companion app. This prototype has been tested against simulated camera responses. One capture and original JPEG download were verified on a K-1 II running firmware 2.51. With RAW and JPEG stored separately in that test, the original JPEG download required specifying sd2 explicitly.

If Ethernet and the camera Wi-Fi use the same subnet, bind the CLI to the Wi-Fi adapter's IPv4 address. For example, if ipconfig shows 192.168.0.2 on the camera Wi-Fi adapter, set `$env:PENTAX_LOCAL_ADDRESS='192.168.0.2'` in PowerShell before running the CLI. Use the actual address assigned to your adapter.


The shared client lives in `client/`. The Windows CLI and Companion build from this same Java library.

Additional Windows CLI commands:

```powershell
.\bin\pentax-wifi.bat preview .\frame.jpg
.\bin\pentax-wifi.bat setting shutter
.\bin\pentax-wifi.bat set shutter 1/200
.\bin\pentax-wifi.bat focus-at 25 75
.\bin\pentax-wifi.bat green
```

`preview` saves one live-view JPEG. Desktop applications can call `PentaxCamera.liveView()` and read consecutive JPEG frames through `nextFrame()` on a worker thread. Close the returned stream when finished. `setting` prints the current token and choices. `set` checks the requested token against the camera's list and verifies the value after writing. The Java library exposes `readSetting` and `set` separately for app-specific confirmation workflows. Focus coordinates are percentages measured from the top left of the live-view image. 

Run `.\gradlew.bat :client:test installDist distZip` to build. Run `python smoke_test.py` on Windows after `installDist` to exercise the launcher against a local simulated camera.

Use `PentaxCamera.thumbnail`, `preview`, and `download` to stream the camera thumbnail, reduced-size preview, or original file to an output stream. The camera determines which preview formats are available. Pass the photo's storage slot when known.

`cards()` reports availability, writability, and estimated shots remaining by slot. `list("sd1")` and `list("sd2")` preserve the source slot on each photo. `photoMetadata(photo)` reads one photo's camera-provided metadata on demand.

### Capture, live view, and interval shooting

`captureStatus()` reads the camera's latest capture report. A reported photo may be historical. Use `capture(autofocus, events)` to receive the confirmed photo or the failure from a specific shutter request. Event callbacks run on the caller thread. `LiveView.readFrames(events)` delivers frames and signals stream termination on a worker thread you own. A terminated stream alone does not establish that the camera disconnected.

`captureSequence(config, autofocus, events)` runs on a caller-owned worker. The initial delay and gap are in milliseconds. The gap starts after each confirmed exposure, and the sequence stops at the first capture error. Interrupting the worker stops the sequence; interruption during an exposure can leave that exposure unconfirmed. `IntervalPlan` provides the same schedule for apps that manage timers and let the current shot finish when the user stops.

### Progressive gallery

Create a `FilenameIndex<Photo>` per slot with `camera::list`. Request a refresh asynchronously, read `snapshot()` as entries become available, and close each index when leaving the session. `ThumbnailLoader` provides a bounded per-page preview budget, retry handling, and an in-memory cache. Use it from a single gallery worker and decide which photos to display and persist in your app.
