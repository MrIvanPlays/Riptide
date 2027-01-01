# Riptide

A patch-based fork of [BungeeCord](https://github.com/SpigotMC/BungeeCord). This repository holds only our patches and a pinned upstream commit; the patched source is generated.

| Path | Contents |
|---|---|
| `BungeeCord/` | Upstream submodule. Never edit it. |
| `patches/` | The fork itself, one patch per commit. |
| `Riptide-Proxy/` | Generated, patched source. Edit here. Not committed. |

## Goal

Riptide is a place to test changes to BungeeCord before they are merged upstream. It contains:

- open BungeeCord pull requests, sometimes with our own fixes on top
- our own patches, which we try to contribute back

Some patches will stay in Riptide only, because they were rejected upstream or are unlikely to be accepted. For example, [crumple](https://github.com/PaperMC/crumple) needs Java 25 and is licensed under the GPL.

Patches taken from a pull request keep their original author and link to it. Expect some changes to be less tested than BungeeCord itself, and report problems here rather than upstream.

The plugin API that Riptide adds on top of BungeeCord (everything in `com.mrivanplays.riptide`, and the methods that use it) is **unstable**. If upstream accepts a pull request we include, our version of its API is **removed completely**, and plugins using it have to be updated to the upstream one.

## Building

Requires Git, Maven 3.7+ and JDK 25 or newer (`mvn` on the `PATH`). Running Riptide also needs Java 25 or newer, because of [crumple](https://github.com/PaperMC/crumple). On Windows use `.\gradlew`.

```
./gradlew applyPatches
./gradlew buildProxy
```

The jar ends up in `build/libs/Riptide.jar`.

## Making a change

1. Run `./gradlew applyPatches`.
2. Edit and **commit** inside `Riptide-Proxy/`. Each commit becomes one patch.
3. Run `./gradlew rebuildPatches`.
4. Commit the changes in `patches/` to this repository.

Mark changes to BungeeCord files with `// Riptide - <reason>`, or `// Riptide start - <reason>` and `// Riptide end` around a block. `rebuildPatches` and `finishEdit` fail if a patch changes a BungeeCord file without any such comment.

If the change comes from an upstream pull request, keep its author as the commit author (`git commit --author`) and link the pull request in the commit message.

### Editing an existing patch

1. Run `./gradlew editPatch --patch=2` (the number in the patch's file name; leave out `--patch` to list them).
2. Edit the files in `Riptide-Proxy/`. There is no need to commit.
3. Run `./gradlew finishEdit`. It updates that patch, reapplies the later ones and saves `patches/`.

If a later patch conflicts with the edit, fix the files and run `finishEdit` again. To cancel, run `git rebase --abort` inside `Riptide-Proxy/`.

### Unsaved work

`applyPatches` refuses to run if it would discard uncommitted or unsaved work. Add `-Pforce` to discard it.

## Updating BungeeCord

1. Run `./gradlew updateUpstream`, then `./gradlew applyPatches`.
2. If a patch conflicts, fix it inside `Riptide-Proxy/`, `git add` the files and run `git am --continue`.
3. Run `./gradlew rebuildPatches` and `./gradlew buildProxy`.
4. Commit `BungeeCord` and `patches/` together.

## Releases

The [Release workflow](.github/workflows/release.yml) runs every Saturday at 06:00 UTC and publishes `Riptide.jar` if there are new commits since the last release.

Builds are numbered from the previous `build/b<number>` tag, and the number is the last part of the proxy's version. Local builds show `unknown` unless you pass `-PbuildNumber=<number>` to `buildProxy`.

## License

Our own work, meaning our changes in `patches/` and the build files in this repository, is licensed under the [Apache License 2.0](LICENSE).

BungeeCord and the pull requests we include are not covered by that. They stay under the [BungeeCord license](https://github.com/SpigotMC/BungeeCord/blob/master/LICENSE), which is included in the built jar as `META-INF/LICENSE-BungeeCord`.

The built jar also contains [crumple](https://github.com/PaperMC/crumple) by PaperMC, which handles compression and encryption. It is licensed under the [GNU General Public License v3.0 or later](https://www.gnu.org/licenses/gpl-3.0.html), and its source code is available at that link.
