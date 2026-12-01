#!/usr/bin/env bash
set -euo pipefail

[[ "$GITHUB_REPOSITORY" == Rxwkovo/mcBridge ]]
[[ "$GITHUB_REF" == refs/tags/v* ]]
tag="$GITHUB_REF_NAME"
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+-rc\.[1-9][0-9]*$ ]]
version="$(sed -n 's/^mod_version=\(.*\)$/\1/p' gradle.properties | tr -d '\r')"
[[ "$tag" == "v$version" ]]
[[ "$(git cat-file -t "refs/tags/$tag")" == tag ]]
commit="$(git rev-parse "refs/tags/$tag^{commit}")"
[[ "$(git rev-parse HEAD)" == "$commit" ]]

notes_file="docs/releases/$tag.md"
checklist_file="docs/release/$tag-checklist.md"
evidence_file="docs/release/$tag-evidence.json"
[[ -s "$notes_file" ]] || { echo "Missing or empty RC release notes: $notes_file" >&2; exit 1; }
[[ -s "$checklist_file" ]] || { echo "Missing or empty RC evidence checklist: $checklist_file" >&2; exit 1; }
[[ -s "$evidence_file" ]] || { echo "Missing or empty reviewed runtime evidence manifest: $evidence_file" >&2; exit 1; }

evidence_run_id="$(node -e '
const fs = require("node:fs");
const ev = JSON.parse(fs.readFileSync(process.argv[1], "utf8"));
if (!/^\d+$/.test(String(ev.ciRunId ?? ""))) process.exit(1);
process.stdout.write(String(ev.ciRunId));
' "$evidence_file")" || { echo "Evidence manifest missing numeric ciRunId: $evidence_file" >&2; exit 1; }

ci_run_id="${INPUT_CI_RUN_ID:-$evidence_run_id}"
[[ "$ci_run_id" == "$evidence_run_id" ]] || {
  echo "Input CI run ID ($ci_run_id) disagrees with reviewed evidence ciRunId ($evidence_run_id)" >&2
  exit 1
}

tag_run_id="$(git for-each-ref --format='%(contents)' "refs/tags/$tag" | sed -n 's/^CI-Run-ID: \([0-9]\+\)$/\1/p')"
if [[ -n "$tag_run_id" ]]; then
  [[ "$tag_run_id" == "$ci_run_id" ]] || {
    echo "Tag annotation CI-Run-ID ($tag_run_id) disagrees with evidence ciRunId ($ci_run_id)" >&2
    exit 1
  }
fi

workdir="$(mktemp -d)"
trap 'rm -rf "$workdir"' EXIT
ci_run_json="$workdir/ci-run.json"

# Fetch trusted CI run metadata and download the exact validated artifact without rebuilding
gh api "repos/$GITHUB_REPOSITORY/actions/runs/$ci_run_id" > "$ci_run_json"

rm -rf release-assets-rc
gh run download "$ci_run_id" --repo "$GITHUB_REPOSITORY" --name mechagent-bridge-rc --dir release-assets-rc

# Hard verification + publication gate: 27 JARs + metadata + Rust Core + trusted CI provenance + reviewed runtime evidence
node scripts/package-release.mjs --rc "$tag" --verify release-assets-rc \
  --require-publish-gate --ci-run-json "$ci_run_json" --evidence "$evidence_file"

node -e '
const fs = require("node:fs");
const assert = require("node:assert/strict");
const info = JSON.parse(fs.readFileSync("release-assets-rc/RC-BUILD-INFO.json", "utf8"));
assert.equal(info.prerelease, true);
assert.equal(info.stableRelease, false);
assert.equal(info.officialCandidate, true);
assert.deepEqual(info.publicScope, ["java-mods", "rust-core"]);
assert.equal(info.tsCompatibility, "internal-only");
assert.equal(info.nodeCount, 27);
assert.ok(info.rustCore && info.rustCore.exe && info.rustCore.zip, "Missing verified Rust Core in RC-BUILD-INFO.json");
assert.equal(info.mcpServer, undefined, "Internal TS compatibility ZIP must not be part of public RC bundle");
'

checksums=SHA256SUMS.txt
expected_sums="$(git for-each-ref --format='%(contents)' "refs/tags/$tag" | sed -n 's/^SHA256SUMS SHA-256: \([0-9a-f]\{64\}\)$/\1/p')"
if [[ -n "$expected_sums" ]]; then
  actual_sums="$(sha256sum "release-assets-rc/$checksums" | cut -d' ' -f1)"
  [[ "$actual_sums" == "$expected_sums" ]] || {
    echo "Tag annotation SHA256SUMS SHA-256 ($expected_sums) != actual ($actual_sums)" >&2
    exit 1
  }
fi

(
  cd release-assets-rc
  sha256sum -c "$checksums"
)

mapfile -t expected_assets < <(
  awk '{print $2}' "release-assets-rc/$checksums"
  printf '%s\n' "$checksums"
)

if ! gh release view "$tag" --repo "$GITHUB_REPOSITORY" >/dev/null 2>&1; then
  gh release create "$tag" --repo "$GITHUB_REPOSITORY" --verify-tag --draft --prerelease --latest=false \
    --title "MechAgent Bridge $tag" --notes-file "$notes_file"
fi

is_prerelease="$(gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json isPrerelease --jq .isPrerelease)"
[[ "$is_prerelease" == true ]] || { echo "Refusing to treat prerelease tag $tag as non-prerelease" >&2; exit 1; }
draft="$(gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json isDraft --jq .isDraft)"

asset_names() {
  gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json assets --jq '.assets[].name'
}

while IFS= read -r name; do
  [[ -z "$name" ]] && continue
  found=false
  for expected in "${expected_assets[@]}"; do
    if [[ "$name" == "$expected" ]]; then
      found=true
      break
    fi
  done
  [[ "$found" == true ]] || { echo "Unexpected release asset on $tag: $name" >&2; exit 1; }
done < <(asset_names)

if [[ "$draft" == true ]]; then
  upload_paths=()
  for file in "${expected_assets[@]}"; do
    upload_paths+=("release-assets-rc/$file")
  done
  gh release upload "$tag" --repo "$GITHUB_REPOSITORY" --clobber "${upload_paths[@]}"
fi

[[ "$(asset_names | sort)" == "$(printf '%s\n' "${expected_assets[@]}" | sort)" ]]

download="$workdir/download"
mkdir -p "$download"
gh release download "$tag" --repo "$GITHUB_REPOSITORY" --dir "$download"
for file in "${expected_assets[@]}"; do
  cmp "release-assets-rc/$file" "$download/$file"
done

if [[ "$draft" == true ]]; then
  gh release edit "$tag" --repo "$GITHUB_REPOSITORY" --draft=false --prerelease --latest=false
fi

final_prerelease="$(gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json isPrerelease --jq .isPrerelease)"
final_draft="$(gh release view "$tag" --repo "$GITHUB_REPOSITORY" --json isDraft --jq .isDraft)"
[[ "$final_prerelease" == true && "$final_draft" == false ]]
