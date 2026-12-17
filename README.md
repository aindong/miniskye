<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/wordmark-dark.svg">
    <img src="docs/brand/wordmark.svg" width="420" alt="MiniSkye">
  </picture>
</h1>

**Tell your phone what to do. It does it.**

Type a task or say it out loud. MiniSkye looks at the screen, taps, types and swipes through your apps until the task is done. It runs on Android and iOS, with the AI model you choose.

<img src="docs/demo.gif" width="600" alt="An Android phone and an iPhone side by side. Both add Ada Lovelace to the contacts and then switch to dark mode. Android finishes in 15.7 seconds, the iPhone in 22.2 seconds.">

*The same task on both phones, at real speed, with Claude Opus 5.5. Filmed on an emulator and a simulator. The [full video with sound](docs/demo.mp4) also shows it playing 2048, and speeding up when told to go faster.*

- **Works across apps.** One task can go from Contacts to Settings without your help.
- **Stays with you.** On Android it floats on top of every app. On iPhone it lives in the Dynamic Island.
- **Talk to it.** Say the task, and on Android correct it while it works.
- **Asks first.** Sending, paying and deleting need your yes, and that check is in the code, not only in the prompt.
- **Your model.** Use a Claude or Codex login, an API key, an open model, or Gemma on the phone itself.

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
| Gemma 4 on the phone itself (Android, experimental) | `http://localhost:8088/v1` | none |

Tested so far: Claude Code and Codex logins, and Gemma on the phone. The others use the same request formats but have not been tried yet, so reports are welcome.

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

MiniSkye then floats on top of every app. Tap it to type or say a task. While it works it shows what it is doing, marks every touch, and moves aside when it is in the way. You can drag it to another place, or hide it in MiniSkye.

To stop a task, tap the button and press Stop, or touch the app it is working in. During very quick swipes, such as in a game, only the button is reliable.

### Gemma on the phone (experimental)

This keeps everything on the phone, but it is much less capable than Claude. It has only run in an emulator so far, so a recent phone with plenty of memory is the best guess.

1. Install the companion app: `cd android && ./gradlew :gemma:installDebug`
2. Download [gemma-4-E4B-it.litertlm](https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm) (3.5 GB). The smaller E2B is too weak for this.
3. Copy it over: `adb push gemma-4-E4B-it.litertlm /sdcard/Android/data/dev.miniskye.gemma/files/`
4. Open **Gemma for MiniSkye** and wait until it says it is ready. Then choose **Gemma on this phone** in MiniSkye.

### iPhone

Needs Xcode 27.

    ios/run.sh                          # the booted simulator
    TEAM=ABCDE12345 ios/run.sh <id>     # a real iPhone in Developer Mode

iOS lets no app see or touch another app. A UI test runner can, so the agent runs inside one, and the MiniSkye app is its remote control. The Mac has to start it and stay connected.

While it works, the Dynamic Island shows each step. It opens when MiniSkye has a question, with Yes and No, and again with the result. If iOS has put MiniSkye to sleep, or the question is long, MiniSkye comes to the front and asks there.

To stop a task, tap the Dynamic Island or open MiniSkye.

Neither version can go into an app store: Google Play prohibits autonomous use of the Accessibility API, and the iOS runner relies on private test APIs.

## Talking to it

Press **Talk** and say the task. It starts when you stop speaking, and reads its questions and the result out loud.

On Android you can also tap the floating button and press Talk while it works, to correct it ("no, the other one"), change the task or say "faster". On iPhone that is not possible yet.

A spoken "yes" only approves a risky step when that is all you say. "Yes, but change the name" does not.

Speech is turned into text by the phone's own service, which may use the internet. Talking has been tested on Android. On iPhone it is built but still needs a test on a real phone.

## How it works

1. Wait until the screen stops changing, then take a picture and list the controls on it.
2. Send the model the task, a log of what happened, and only the newest picture.
3. The model answers in a small command language, such as `open Settings`, `tap Display & touch` or `type hello`. Each line runs the moment it arrives, while the model is still writing.
4. Repeat. `done` only counts once the model has seen the result of its last command.

Short commands, several steps per reply and no waiting for the end of a reply are what make it quick. Most replies start in about 0.7 seconds with Claude. See the [measurements](docs/benchmarks.md).

| Path | What it is |
|---|---|
| [shared/prompt.txt](shared/prompt.txt) | The whole prompt and command language, used by both apps |
| [android/](android/app/src/main/java/dev/miniskye) | Kotlin app without runtime dependencies. `PhoneService.kt` sees and touches, `Agent.kt` is the loop, `Floating.kt` is the button |
| [ios/](ios) | SwiftUI app and the runner. `Runner.swift` sees and touches, `Agent.swift` is the loop, `Island/` is the Dynamic Island |
| [android/gemma/](android/gemma/src/main/java/dev/miniskye/gemma) | Optional companion that runs a Gemma file on the phone |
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
