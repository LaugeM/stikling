# Checking the app on an Android phone

When a result has to be seen in the app itself (after a deploy, a sync, or a write through the MCP connector), check it on a phone rather than asking me to look. When `adb devices` lists a phone, it's a test phone signed in to a test account, and it's yours to drive.

## The routine

1. In T3 Code, `device_list` shows the phone and `device_open` returns an `agent-device` command bound to it. Every tap, text entry and screenshot goes through that command, so I can watch in the Device panel.
2. `open com.brave.browser`, then `snapshot -i`. Read it before anything else: it shows the "new version" bar ("En ny version af Stikling er klar"), a native dialog on top, or the wrong app.
3. `python tools/phone/phone.py check`, with `--path /plants/<id>` to go to a page. It closes every other tab, presses Reload on the new version bar and waits for the new version, syncs and waits for the sync to end, then prints the page, its status messages and whether the app failed.
4. Read what the check is about with `phone.py idb <store> --match <text>` or `phone.py eval <js>`.
5. Undo anything the test added, in the app, run `check` again, and confirm the records have `deletedAt`. Leave the browser with one Stikling tab on the deployed version.

## The fixed checks of the Android app

    python tools/phone/round_check.py --serial <serial> --apk <signed apk>

It updates the app on top of the one there, stops and opens it again, turns the screen, tries dark mode and large text and reads the crash log. It prints one line per check, saves the pictures in `phone-round-shots` (`--out` for another folder) and puts the settings back. It works on an emulator and on a real phone, and never uninstalls the app or clears its data. Leave out `--apk` to check the app that is there. Look at `before-update.png` and `after-update.png` to see that the data is still there.

## What each way of looking costs

Measured on a 1440×3120 phone. An image costs about width × height / 750 tokens.

| Way | Gives | Time | Size |
| --- | --- | --- | --- |
| agent-device `snapshot -i` | native UI and the page's accessibility tree, with refs to press | 1 s | about 2 KB |
| agent-device `screenshot <path> --scale 0.25` | a 360×780 image to read | 1.5 s | about 375 tokens |
| T3 `device_screenshot` | the full-size image | | about 4,000 tokens |
| `phone.py check` | the routine above | 0.1 to 3.5 s | about 150 characters |
| `phone.py eval` | any value in the page | 10 ms | what you ask for |
| `uiautomator dump` | raw view XML | 0.4 s | 27 KB |
| DevTools accessibility tree | the whole page | 0.1 s | 245 KB |

Look with `snapshot -i` and read with `phone.py`. Take a small screenshot only when the look of something matters, or when `snapshot -i` doesn't list a control.

## Gotchas

- Refs go stale when the page re-renders, as it does after a sync or a reload. Take a new `snapshot -i` before pressing, and expect a press on an old ref to hit something else.
- A tap near the bottom can land on the browser's toolbar and do nothing. Click the button from `phone.py eval` instead.
- In PowerShell, quotes inside a selector are lost, so `label="Log den"` fails. Use a ref.
- `keyboard dismiss` sends Back, which closes an open sheet.
- On a plant that gets fertiliser with every watering, logging a watering also logs a fertilising. Undo both.
- Firefox has no DevTools over adb, so drive it with agent-device alone. It asks to allow persistent storage the first time something is saved.
- Brave and Chrome both answer on `chrome_devtools_remote`. With both running, `phone.py tabs` says which one you reached.
