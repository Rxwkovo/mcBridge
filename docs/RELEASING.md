# Release MechAgent Bridge

## Stable matrix releases starting with v1.2

1. Align Gradle, both npm metadata files, Cargo.toml and Cargo.lock. Review the changelog, download links and release notes. Merge through a green PR.
2. Use the successful main push run of `build.yml` for the exact commit. Download `mechagent-bridge-stable` into the ignored `release-assets/` directory of a clean checkout. Run `node scripts/package-release.mjs --stable-matrix --verify release-assets --require-clean` and check the SHA-256 manifest. Smoke-test the packaged JAR in an isolated world and verify the Windows binary. Document the tested combinations.
3. Annotate the stable version tag on that commit with three separate lines. Use `Build run: <id>`, `Manifest SHA-256: <digest of SHA256SUMS.txt>` and `JAR SHA-256: <digest of the NeoForge 1.21.1 JAR>`. Use lowercase hex. Push only that tag.
4. The release workflow retrieves the exact successful main artifact, validates the tag and both digests, verifies the matrix and re-downloads each draft asset for byte comparison before publication. Verify the public asset list and checksums. RC tags retain the separate evidence gate below.

## Historical v1.0 process

GitHub is the distribution channel for v1.0. The supported build target is `:1.21.1-neoforge`. Use a clean checkout, Java 21 for the compile toolchain, and Node.js 22.16 or newer. CI runs Gradle on Java 25 with Java 21 installed for this target.

1. Set the stable version consistently in `gradle.properties`, `mcp-server/package.json`, and the lockfile. Update the changelog and `docs/releases/v<version>.md`. Open a PR and wait for the build checks. The `Build and verify` workflow also accepts a manual run. It builds and tests the mod, type-checks and tests the server, and uploads the JAR, MCP ZIP and SHA-256 manifest as one artifact.
2. From the final commit, run `./gradlew :1.21.1-neoforge:build`, then `npm ci`, `npm run typecheck` and `npm test` in `mcp-server/`. From the root run `node scripts/package-release.mjs v1.0.0` with no existing `release-assets/` directory. Check the metadata and smoke-test the artifact in an isolated full pack. Compare the JAR SHA-256 with the final main-branch build artifact. If the bytes differ, use the verified CI JAR for the smoke test and record its digest.
3. Create an annotated stable tag on the verified commit on `main`. Include a line exactly in the form `JAR SHA-256: <lowercase hex digest>`. Push only the requested tag to `Rxwkovo/mcBridge`.
4. The GitHub Release workflow builds and tests that tagged commit. It checks the tag, main ancestry, JAR metadata and the accepted digest before creating a draft. It compares downloaded release assets byte for byte before making the draft public. Rerun a failed workflow to retry a draft. A rerun against a public release verifies the assets in place. An unexpected asset or changed digest fails the run.
5. Check the public release, download each asset and verify `SHA256SUMS.txt`. Keep the upstream MIT notice with distributions. Keep installation media, credentials, real logs and worlds out of source and release assets.

Select the stable tag in the manual GitHub Release workflow to retry it. Use `Build and verify` to validate untagged code. Neither workflow uses a Modrinth, npm publishing or MCP Registry credential.

## Rust Windows RC (`mcbridge.exe`) and RC CI Isolation

The release-candidate verification path is strictly isolated from the v1.0 stable GitHub Release path:

- **Stable v1.0 releases** use `scripts/package-release.mjs` (default mode, requiring pure `\d+\.\d+\.\d+` in `gradle.properties`, `mcp-server/package.json`, and `mcp-server/package-lock.json`) -> `release-assets/` -> CI artifact `mechagent-bridge`. `.github/workflows/release.yml` accepts only stable `vX.Y.Z` tags (`!v*-*`, `!v*+*`) and rejects prerelease tags or prerelease `mod_version` values via `.github/workflows/build.yml` (`workflow_call` with `expected_mode: stable` / `refs/tags/*` guard).
- **RC full-matrix Java/TS/Rust CI verification** (`.github/workflows/build.yml` when `mod_version` matches `\d+\.\d+\.\d+-rc\.[1-9]\d*`) dynamically enumerates all 27 Stonecutter nodes (14 Fabric + 13 NeoForge) from `settings.gradle` and `versions/*/gradle.properties` via `scripts/matrix-nodes.mjs` (no duplicate node lists), splits builds across loader/Java shards with `max-parallel: 3`, runs `mcp-server` `typecheck`, `test`, and `mcp-rust/scripts/export-catalogue.mjs --check` (uploading the TS compatibility payload only as internal CI artifact `mechagent-bridge-ts-compat-internal`), calls `.github/workflows/rust-rc.yml` on `windows-latest`, and runs `node scripts/package-release.mjs --rc --rust-dir "${{ runner.temp }}/downloaded-rust-rc" --require-clean` + `--verify release-assets-rc --require-clean`. Public `release-assets-rc/` contains **Java Mods + Windows x64 Rust Core only**: every RC mod JAR is emitted as `mechagent-bridge-<loader>-<version>+mc<mc>.jar` while keeping each loader's internal manifest version semantics (`<version>+<mc>` in `fabric.mod.json`, `<version>` in `neoforge.mods.toml`), accompanied by `mcbridge-<version>-windows-x86_64.{exe,zip}`, `BUILD-INFO.json`, `RC-BUILD-INFO.json` (`prerelease: true`, `stableRelease: false`, `publicScope: ["java-mods", "rust-core"]`, `tsCompatibility: "internal-only"`, `ciProvenance`, per-node evidence & SHA-256), and unified `SHA256SUMS.txt` uploaded as `mechagent-bridge-rc`.
- **RC prerelease publishing** (`.github/workflows/rc-release.yml` + `scripts/publish-rc-release.sh`) is strictly isolated from `release.yml`, triggers automatically on `vX.Y.Z-rc.N` tags (or `workflow_dispatch`), **never rebuilds**, downloads the exact validated `mechagent-bridge-rc` artifact from the trusted `build.yml` CI run recorded in `docs/release/v<version>-evidence.json`, enforces `package-release.mjs --rc --verify ... --require-publish-gate` (requiring trusted CI run/commit provenance and reviewed runtime evidence bound to every node's exact JAR SHA-256), `sha256sum -c`, and byte-for-byte download verification before creating a GitHub **prerelease** (`--prerelease --latest=false`, never marked as latest or stable).
- **RC Rust Windows build** (`.github/workflows/rust-rc.yml` + `scripts/package-rust-rc.mjs`) verifies cross-component version alignment across `mcp-rust/Cargo.toml`, `mcp-rust/Cargo.lock`, `gradle.properties`, `mcp-server/package.json`, and `mcp-server/package-lock.json`, refuses `release-assets/`, and outputs to `release-assets-rust/`. For `v1.1.0-rc.2`, all five metadata files carry `1.1.0-rc.2`. `mcbridge.exe` embeds the Web UI (`mcp-rust/web/`), dashboard HTML, MCP catalogue, SQLite, and QuickJS, so the packaged runtime needs no Node.js installation.

From a clean checkout of a fixed commit on Windows (with Rust >= 1.85 for `edition = "2024"`, target C toolchain such as `x86_64-pc-windows-msvc`, Java 21+ for deterministic `jar` ZIP timestamps, and Node >= 22.16 for the TypeScript contract/parity test drivers and packaging script):

1. Check the packaging script and verify the checked-in Rust catalogue matches TypeScript:
   - `node --check scripts/package-rust-rc.mjs`
   - `npm --prefix mcp-server ci`
   - `npm --prefix mcp-server run typecheck`
   - `npm --prefix mcp-server test`
   - `node mcp-rust/scripts/export-catalogue.mjs --check`
2. Run Rust tests and build the release binary with locked dependencies (`CARGO_INCREMENTAL=0`):
   - `cargo test --locked --target x86_64-pc-windows-msvc --manifest-path mcp-rust/Cargo.toml`
   - `cargo build --locked --release --target x86_64-pc-windows-msvc --manifest-path mcp-rust/Cargo.toml`
3. Verify the release executable with Node removed from the child `PATH`:
   - `node mcp-rust/scripts/test-parity.mjs mcp-rust/target/x86_64-pc-windows-msvc/release/mcbridge.exe`
   - `node mcp-rust/scripts/test-agent.mjs mcp-rust/target/x86_64-pc-windows-msvc/release/mcbridge.exe`
   - `node mcp-rust/scripts/test-session.mjs mcp-rust/target/x86_64-pc-windows-msvc/release/mcbridge.exe`
   - `node mcp-rust/scripts/test-daemon.mjs mcp-rust/target/x86_64-pc-windows-msvc/release/mcbridge.exe`
4. Package to a non-existent `release-assets-rust/` directory and verify checksums, commit metadata, `LICENSE`, and ZIP contents:
   - `node scripts/package-rust-rc.mjs --target x86_64-pc-windows-msvc --require-clean`
   - `node scripts/package-rust-rc.mjs --verify release-assets-rust --require-clean`

Official RC packaging requires `--require-clean` on a clean Git checkout and never alters Git identity or forges a commit SHA. When invoked without `--require-clean` on a dirty worktree or non-Git snapshot, `scripts/package-rust-rc.mjs` produces an explicitly marked informal diagnostic bundle (`*-diagnostic.exe`, `*-diagnostic.zip`, `DIAGNOSTIC-NOTICE.txt`, and `BUILD-INFO.json` with `officialCandidate: false`, `classification: "informal-diagnostic"`), which `--verify --require-clean` rejects.

The independent [.github/workflows/rust-rc.yml](../.github/workflows/rust-rc.yml) workflow runs these steps on `windows-latest` and uploads `mechagent-bridge-rust-windows-rc` as a CI artifact without publishing a GitHub Release. Compare `BUILD-INFO.json` (`commit`, `target`, `rustc`, `binarySha256`) and `SHA256SUMS.txt` when reproducing the build from a clean checkout, and track pending real-game smoke checks in [the v1.1.0-rc.1 checklist](release/v1.1.0-rc.1-checklist.md).
