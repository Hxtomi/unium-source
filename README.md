# Unium

Unium speeds up world loading and chunk generation in Minecraft.

[Download on CurseForge](https://www.curseforge.com/minecraft/mc-mods/unium)

## Versions

| Minecraft version | Status |
| --- | --- |
| 1.20.1 Forge | 2.0.1 available |
| 1.21.1 NeoForge | 1.1 available. 2.0 in development |
| Newer than 1.21.1 | Possible |
| Older than 1.20.1 | Unlikely |

This repository contains the Forge 1.20.1 source for Unium 2.0.1.

## Reporting bugs

[Open an issue](https://github.com/Hxtomi/unium-source/issues) with your modpack or mod list, Unium version, logs and steps to reproduce.

## Build

Requires JDK 17.

```bash
./gradlew build
```

On Windows use `gradlew.bat build`.

The jar is written to `build/libs/`.

## License

Source available under [PolyForm Shield 1.0.0](LICENSE). Modpacks are welcome to include Unium.

The Gradle wrapper uses [Apache 2.0](gradle/wrapper/LICENSE-APACHE-2.0.txt).

The compile-only MixinExtras stubs use [MIT](src/stubs/LICENSE-MIT.txt).
