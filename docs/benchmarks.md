# Measurements

Measured on 17 December 2026 on a Mac mini (M6), with an Android 16 emulator and an iOS 27 simulator. Claude Opus 5.5 ran at low effort through the bridge. These are single runs, not averages, and real phones will differ.

## Whole tasks on iOS

All 18 finished correctly.

| Task | Time |
|---|---|
| Turn on dark mode | 9.5 s |
| Turn off dark mode | 5.2 s |
| Add a contact with a phone number | 18.0 s |
| Find out which iOS version this phone runs | 7.3 s |
| Turn off Reduce Motion | 14.4 s |
| Make the text size smaller | 11.0 s |
| Create a reminder to call mom | 7.6 s |
| Add an event called Gym tomorrow at 9 AM | 13.1 s |
| Find the year Alan Turing was born on wikipedia.org | 10.7 s |
| Delete a contact, with two confirmations | 17.2 s |
| Turn off Bold Text | 7.0 s |
| Turn auto-capitalization back on | 12.2 s |
| Look up a phone number in Contacts | 5.8 s |
| Look for a setting that does not exist, and say so | 33.0 s |
| Turn off predictive text | 10.4 s |
| Mark a reminder as done | 4.9 s |
| Change the Safari search engine to DuckDuckGo | 25.1 s |
| Turn on Increase Contrast | 18.3 s |

## Whole tasks on Android

| Task | Time |
|---|---|
| Turn on dark theme | 7 s |
| Add a contact with a phone number | 12 s |

## Time to the first text of a reply

One screenshot of Android's Settings, three requests each, leaving out the first. All 18 replies chose the right row.

| Model | Through | First text |
|---|---|---|
| Claude Opus 5.5 | Claude Code | 0.65 to 0.72 s |
| Claude Sonnet 5.5 | Claude Code | 0.66 to 0.68 s |
| Claude Haiku 5.5 | Claude Code | 0.72 to 0.76 s |
| GPT-6 Luna | Codex | 1.5 to 1.8 s |
| GPT-6.2 Sol | Codex | 1.8 to 2.1 s |
| GPT-6.1 Terra | Codex | 1.9 to 2.1 s |

## Can the iPhone's built-in model do it?

Not yet. We recorded 101 real steps while Claude did the 18 iOS tasks above, then asked Apple's on-device model (iOS 27 generation, running on the Mac) for the next step on the same screens. It got the list of controls as text and had to choose from a fixed list of steps.

| Kind of step | Same choice as Claude |
|---|---|
| Open the right app | 17 of 18 |
| Tap the right control | 34 of 57 |
| Scroll, type or go back | 0 of 8 |
| Notice that the task is finished | 0 of 18 |
| **All** | **51 of 101** |

The middle value was 0.6 s per step, about as fast as Claude. Not noticing the end is the real problem: after switching a setting on, it usually wants to tap the switch again. Acting only when two differently worded prompts agreed was right 69% of the time, which is still too low to let it touch a phone.

Claude's choice is not always the only good one, so the true score is somewhat higher. A hand-made test of nine easy steps gave 16 of 18, which shows how misleading small tests can be.
