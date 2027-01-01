# Instructions for agents

Riptide is a patch-based fork of BungeeCord. See [README.md](README.md) for the patch workflow. Edit and commit in `Riptide-Proxy/`, never in `BungeeCord/`.

## Mark every change with a Riptide comment

This is required for every change to an upstream file, **including code copied unchanged from an upstream PR**.

Single line:

```java
fired.set( true ); // Riptide - fix rare race condition
```

Block:

```java
// Riptide start - proxy query event
...
// Riptide end
```

In XML, use `<!-- Riptide start - reason -->` and `<!-- Riptide end -->`.

- Always give a short reason.
- When only removing code, leave a comment if the reason is not obvious from the changes around it. Removed imports need none.
- New files under `com.mrivanplays.riptide` need the license header instead of these comments.

Use fully qualified class names instead of adding imports to upstream files.

Before running `./gradlew rebuildPatches`, read the diff of your commit and check that every added line is marked or inside a marked block. The task only fails if a changed file has no Riptide comment at all, so it does not catch partly marked files.

## Other rules

- Keep patches small, and keep ported PRs close to the original.
- Link the upstream PR in the commit message and keep its author as the commit author.
- Never credit an AI in commits, whether with `Co-Authored-By` or any other attribution. `Co-authored-by` for people is fine; keep existing ones.
