# Contributing

Keep changes small and focused. For anything large, open an issue first.

## Tests

    cd android && ./gradlew testDebugUnitTest lintDebug    # Android
    TEST=testSharedCases ios/run.sh                        # iOS, with a booted simulator
    node --check bridge/bridge.mjs

Both apps must treat the model's replies and server addresses the same way, so they share their test cases in [shared/cases.json](shared/cases.json). If you change the command language, update `shared/prompt.txt`, the cases and both parsers (`Command.kt` and `Command.swift`).

If you change how the app sees or touches the screen, also run a real task and say in the pull request which task, phone and model you used.

## Things to keep

- No runtime dependencies in the two MiniSkye apps or in the bridge. The optional Gemma companion is the exception.
- Checks that protect the user live in code, not only in the prompt.
- The bridge must never give the model tools.
