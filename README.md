# Unium

A world loading and chunk generation mod for Minecraft 1.20.1 on Forge.

This repository contains the source for Unium 2.0.1.

## Installation

Put the jar in the `mods` folder. Unium works on dedicated servers and in singleplayer.

Client installation is optional and adds distant terrain previews. These are temporary and are replaced when the real chunks arrive.

Settings are in `config/unium-common.toml`.

With C2ME installed Unium uses companion mode.

## Build

Requires JDK 17.

```bash
./gradlew build
```

On Windows use `gradlew.bat build`.

The jar is written to `build/libs/unium-forge-1.20.1-2.0.1.jar`.

## License

Source available under [PolyForm Shield 1.0.0](LICENSE). Modpacks are welcome to include Unium.

The Gradle wrapper uses [Apache 2.0](gradle/wrapper/LICENSE-APACHE-2.0.txt).

The compile-only MixinExtras stubs use [MIT](src/stubs/LICENSE-MIT.txt).
