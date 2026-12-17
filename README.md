# MiniSkye

An agent that operates your phone: type a task, and it looks at the screen, taps, types and swipes until the task is done. Bring your own model. This is a study project inspired by OpenAI's Skydive for macOS. What we learned from Skydive is in [docs/how-skydive-works.md](docs/how-skydive-works.md).

## Choose a model

| Connect with | Server | Key |
|---|---|---|
| Claude or Codex login on your computer | `http://<computer>:8765/v1` | contents of `~/.config/miniskye/token` |
| Claude API | `https://api.anthropic.com/v1` | API key |
| OpenAI API | `https://api.openai.com/v1` | API key |
| Open model on Ollama, vLLM, LM Studio, OpenRouter | its `/v1` address | if it needs one |

The model must accept images. For the first option, start the bridge on the computer where you are signed in to Claude Code or Codex:

    node bridge/bridge.mjs

It prints the server address. Any model name starting with `claude` goes to Claude Code, anything else to Codex. `VERBOSE=1` prints each reply. `EFFORT` sets the reasoning effort (default `low`), and `CODEX_TIER=fast` asks Codex for its fast tier.

## Android 13 or later

    cd android && ./gradlew installDebug

Open MiniSkye, turn it on in Accessibility, fill in the model and start a task. If Android greys out the Accessibility switch, allow restricted settings in the app's info page first. To stop, touch the screen anywhere or press Stop.

Google Play prohibits apps that use the Accessibility API to act autonomously, so this is for sideloading.

## iPhone (iOS 18 or later)

    ios/run.sh                          # the booted simulator
    TEAM=ABCDE12345 ios/run.sh <id>     # a real iPhone in Developer Mode

iOS does not let an app see or touch other apps. A UI test runner can, so the agent runs in one, and the MiniSkye app is its remote control. The Mac has to start the runner and stay connected, and this can never ship on the App Store. To stop, switch back to MiniSkye.

## How it works

1. Wait until the screen stops changing, then take a picture and list the controls on it.
2. Send the task, a log of past commands and only the newest picture to the model.
3. The model answers in a small command language ([shared/prompt.txt](shared/prompt.txt)), and each line runs as soon as it arrives.
4. Repeat until the model says `done` after seeing the result.

Before a tap, the app finds the control the model saw and taps it where it is now, because an opening keyboard moves things.

## Safety

- Labels such as Send, Pay, Delete or Call need your Yes. The app checks this itself, so it holds even if the model does not ask. It only knows English labels and cannot recognise an icon with no label.
- Text on the screen can try to give the model orders. The prompt tells it not to obey, but that is not a guarantee. Watch it work, and do not use it with banking or other sensitive apps.
- Pictures of your screen go to the server you choose. Plain http is refused outside private networks.
- The bridge runs both CLIs without tools, so nothing on the phone's screen can run commands on your computer.

## Tests

    cd android && ./gradlew testDebugUnitTest lintDebug
    TEST=testSharedCases ios/run.sh

Both apps check their parsers against [shared/cases.json](shared/cases.json).
