# Working on Linoid

## Before editing

- Read `ARCHITECTURE.md`, `README.md`, the affected component and its tests.
  Inspect `git status` and existing implementations before changing anything.
  Preserve unrelated edits. Follow `CODESTYLE.md` if present.
- Use English for identifiers, code, UI, diagnostics, comments, documentation
  and commit messages. Prefer simple production code, small focused changes
  and existing patterns. Explain only non-obvious constraints in comments.
  Avoid generated commentary, boilerplate, speculative TODOs, placeholders,
  duplicate implementations and abstractions without a current consumer.
- Keep the monorepo modular. `core/` is one product, including the Android
  admin UI. Do not put rendering, launcher or installer logic there. Add a
  new Gradle project only when it has independent work to build. Justify new
  dependencies, review their provenance and pin versions.

## Runtime rules

- Keep lifecycle work out of Activities and blocking work off the UI thread.
  Distinguish requested state from observed health. Cover shutdown, crash,
  reconnect and error paths, not just successful startup.
- Keep distribution policy separate from process control. Never assume
  Android's shell UID, root, permissive SELinux or unrestricted syscalls.
  Inspect capabilities in the execution context that uses them. Report
  unsupported operations; do not silently downgrade isolation.
- Treat Linux data, output and IPC as untrusted. Confine file access, pass
  argv rather than shell interpolation, scope signals to owned processes and
  keep Android permissions in Core. Do not log sensitive data. Never weaken
  device security to make a test pass.

## Development loop

- Use the Linux SDK, Python and NDK versions in `README.md`. Use the checked-in wrapper:
  `./gradlew :core:assembleDebug`, `./gradlew :core:testDebugUnitTest :core:lintDebug`.
  Build the affected component, not the whole tree. Do not routinely clean.
- Run `tools/test-runtime` as an unprivileged Linux user with a C compiler
  and user namespaces. It fetches the pinned native host image and exercises
  the actual supervisor and Java extractor. Do not use `sudo` to fix failures.
- For Android changes run `adb devices -l`, select the authorized target with
  `ANDROID_SERIAL` if necessary and use `tools/device install`.
  `tools/device status`, `tools/device open` and `tools/device logs` use
  the same target. `tools/check-device` drives a visible idle Core in
  Automatic mode via UI Automator. Use only on an unlocked test device,
  not during an existing session. Avoid capturing unrelated app content.
  Inspect logs and test on Android 15 ARM64. Exercise startup, shell, process
  exit, file boundaries, closing/reopening the UI, stop and failure recovery.
  An emulator, host test or successful build is not physical-device evidence.
- The compatibility libc build uses the checkout-local `.cache/` and
  `LINOID_JOBS` (default `nproc`). Keep patches minimal and the primary
  Fedora image unmodified. When updating packages check licenses, digests,
  loader ABI, ARM64 segment alignment and actual Android app execution.
- Add targeted regression coverage for meaningful behavior. Record exactly
  which checks ran, failures, device context and anything left unverified.
- Keep `ARCHITECTURE.md` synchronized with implementation locations,
  boundaries, contracts, dependencies and lifecycle decisions. Update
  `README.md` for supported features, requirements, install and usage changes.
  Document limitations alongside capabilities. Do not claim unverified results.
- Review the diff, run relevant checks and commit each coherent milestone
  using Conventional Commits, e.g. `feat(core): supervise Fedora processes`.
  Never commit local SDK paths, signing material, secrets, downloads, APKs,
  extracted filesystems, caches or other build output.
