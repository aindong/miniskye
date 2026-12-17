# MiniSkye

Tell your phone what to do, and it does it. MiniSkye looks at the screen, taps, types and swipes through your apps until the task is done. It runs on Android and iOS, with the model you choose.

<img src="docs/demo.gif" width="260" alt="MiniSkye opens Settings on an iPhone simulator, finds Appearance and switches to dark mode">

*"Turn on dark mode" on an iPhone simulator with Claude Opus 5.5, at real speed.*

> [!WARNING]
> This is a research project. It controls a real phone and sends pictures of your screen to the model you choose. Read [Safety](#safety) first, and keep it away from banking and other sensitive apps.

## What you need

- **A phone.** Android 13 or later, or an iPhone with iOS 18 or later and a Mac that stays connected. Emulators and simulators work too. So far it has only been tested on those.
- **A model that accepts images.** Any of these:

| Connect with | Server | Key |
|---|---|---|
| Your Claude Code or Codex login | `http://<computer>:8765/v1` | in `~/.config/miniskye/token` |
| Claude API | `https://api.anthropic.com/v1` | API key |
| OpenAI API | `https://api.openai.com/v1` | API key |
| Open models on Ollama, vLLM, LM Studio or OpenRouter | its `/v1` address | if it needs one |

Tested so far: Claude Code and Codex logins. The other three use the same request formats but have not been tried yet, so reports are welcome.

## Set up

### The bridge, if you use a Claude Code or Codex login

On the computer where you are signed in (Node 20 or later, nothing to install):

    node bridge/bridge.mjs

It prints the server address and where the key is. Model names that start with `claude` go to Claude Code, all others to Codex. Use your own login, and check that your plan's terms allow it.

| Setting | Meaning |
|---|---|
| `EFFORT=medium` | Reasoning effort, `low` by default |
| `CODEX_TIER=fast` | Ask Codex for its fast tier |
| `VERBOSE=1` | Print every reply |
| `PORT=9000` | Use another port |

### Android

Needs the Android SDK and Java 17.

    cd android && ./gradlew installDebug

Open MiniSkye, turn it on in Accessibility, fill in the model and start a task. If the Accessibility switch is greyed out, first allow restricted settings on the app's info page.

To stop a task, touch the screen anywhere or press Stop.

### iPhone

Needs Xcode 27.

    ios/run.sh                          # the booted simulator
    TEAM=ABCDE12345 ios/run.sh <id>     # a real iPhone in Developer Mode

iOS lets no app see or touch another app. A UI test runner can, so the agent runs inside one, and the MiniSkye app is its remote control. The Mac has to start it and stay connected. To stop a task, switch back to MiniSkye.

Neither version can go into an app store: Google Play prohibits autonomous use of the Accessibility API, and the iOS runner relies on private test APIs.

## How it works

1. Wait until the screen stops changing, then take a picture and list the controls on it.
2. Send the model the task, a log of what happened, and only the newest picture.
3. The model answers in a small command language, such as `tap 280,640`, `type hello` or `open Settings`. Each line runs the moment it arrives, while the model is still writing.
4. Repeat. `done` only counts once the model has seen the result of its last command.

Short commands, several steps per reply and no waiting for the end of a reply are what make it quick. Most replies start in about 0.7 seconds with Claude. See the [measurements](docs/benchmarks.md).

| Path | What it is |
|---|---|
| [shared/prompt.txt](shared/prompt.txt) | The whole prompt and command language, used by both apps |
| [android/](android/app/src/main/java/dev/miniskye) | Kotlin app without runtime dependencies. `PhoneService.kt` sees and touches, `Agent.kt` is the loop |
| [ios/](ios) | SwiftUI app and the runner. `Runner.swift` sees and touches, `Agent.swift` is the loop |
| [bridge/bridge.mjs](bridge/bridge.mjs) | Turns a Claude Code or Codex login into a local model server |

## Safety

- **Risky buttons need your Yes.** The app itself checks labels such as Send, Pay, Delete or Call, so this holds even when the model forgets to ask. It only knows English labels and cannot judge an icon without a label.
- **Text on the screen can try to give the model orders.** The prompt tells it not to obey, but that is no guarantee. Watch it work.
- **Pictures of your screen go to the server you choose.** Plain `http` is refused outside private networks.
- **The bridge gives the model no tools,** so nothing on the phone's screen can run commands on your computer. It accepts connections from your local network, protected by the key.

Found a security problem? Please [report it privately](SECURITY.md).

## Contributing

Ideas, bug reports and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) explains how to run the tests. Useful places to start:

- Results from real phones and from open models
- Risky button labels in other languages
- More app names for `open` on iOS

## License and credits

[MIT](LICENSE). Inspired by [OpenAI's Skydive](https://openai.com/index/meet-skydive/) for macOS. MiniSkye is an independent project. It is not affiliated with or endorsed by OpenAI, Anthropic, Google or Apple, and contains none of their code.
