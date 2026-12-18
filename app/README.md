This is a Kotlin Multiplatform project targeting Android, Desktop (JVM), built with
the [Kotlin Toolchain](https://kotlin-toolchain.org/dev/).

- [/androidApp](./androidApp) contains the Android application.
- [/desktopApp](./desktopApp) contains the desktop (JVM) application.
- [/shared](./shared) holds the code shared across your applications — Compose UI, business logic, and platform-specific
  implementations. [src](./shared/src) is for common code; the sibling `src@<platform>` folders (for example
  `src@android`) hold code compiled only for the platform named in the folder.

The `kotlin` (macOS/Linux) and `kotlin.bat` (Windows) scripts in the project root are self-bootstrapping wrappers for
the Kotlin Toolchain: they download the pinned toolchain version on first use, so no separate installation is required.
Build the whole project with `./kotlin build`.

### Shared packages

Both launchers call [LuminaApp](./shared/src/App.kt). The code under `shared/src` follows the package hierarchy.

| Package | Responsibility |
| --- | --- |
| [app](./shared/src/app) | App state, navigation, and restoring conversations with their storage and model clients |
| [ui](./shared/src/ui) | Chat, sessions, library, and settings screens. Shared controls live in `components` and styles in `theme`. |
| [domain](./shared/src/domain) | Conversation branches, characters, personas, library references, prompt composition, and model budgets |
| [data](./shared/src/data) | SQLite persistence in `local` and the Chat Completions client in `remote` |
| [platform](./shared/src/platform) | Platform capabilities and service keys, with matching implementations in `src@android/platform` and `src@jvm/platform` |

Keep business models with their feature in `domain`. [Conversation](./shared/src/domain/chat/Conversation.kt)
uses [ConversationStore](./shared/src/domain/chat/ConversationStore.kt) and
[ChatClient](./shared/src/domain/llm/ChatClient.kt) so that it can run independently of a screen or database driver.

### Running

Run these commands from the `app/` directory.

- Android: `python3 scripts/run-android.py` builds, installs and launches the debug APK. Add Android SDK platform-tools to `PATH`. Use `-s SERIAL` to select a device from `adb devices`.
- Desktop app: `./kotlin run -m desktopApp`

### Testing

Run the project's tests with `./kotlin test`, or `./kotlin test -m <module>` for a single module.

---

Learn more
about [Kotlin Multiplatform](https://www.jetbrains.com.cn/en-us/help/kotlin-multiplatform-dev/get-started.html), [Kotlin Toolchain](https://kotlin-toolchain.org/dev/), [Compose Multiplatform](https://kotlinlang.org/compose-multiplatform/).
