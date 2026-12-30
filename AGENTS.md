# plugin-engine

Java 21 library. Start in the module that owns the change.

- `common/` holds platform-neutral APIs. Keep server dependencies in `paper/`, `velocity/`
  or `bungeecord/`. Match the platform's lifecycle and thread ownership.
- `telemetry/` is also published for plugins without the engine. Keep it free of dependencies and
  server types. Its wire format is fixed, see [its README](telemetry/README.md#wire-format).
- Platform modules depend on Moss for Spring discovery and lifecycle hooks.
  For setup changes check the relevant [README](README.md) compatibility and bootstrap sections.
- Check `settings.gradle.kts` and the affected module's build script for dependency changes.

## Changes

- Inspect nearby code and tests. Read CI only for build, packaging or release work.
- Follow existing ownership and error handling. Surface failures and keep blocking I/O
  off server threads. Preserve public APIs unless the task requires a documented change.
- Update affected examples, configuration and operator documentation alongside behaviour.
- Use the Gradle wrapper and existing build conventions. Run the affected module's checks,
  then the full build for shared changes. Check the diff and report any unverified behaviour.

## Delivery

- Follow the user's Git permissions, including standing authorization. Without permission,
  ask before committing or pushing. Preserve unrelated work and never bypass hooks.
- Every branch push can publish Nexus artifacts. Check the deployment workflow before pushing.
