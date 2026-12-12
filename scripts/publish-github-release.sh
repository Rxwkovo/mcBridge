#!/usr/bin/env bash
set -euo pipefail

[[ "$GITHUB_REPOSITORY" == Rxwkovo/mcBridge ]]
tag="$GITHUB_REF_NAME"
[[ "$GITHUB_REF" == "refs/tags/$tag" && "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
version="$(sed -n 's/^mod_version=\([0-9][0-9.]*\)$/\1/p' gradle.properties)"
[[ "$tag" == "v$version" && -s "docs/releases/$tag.md" ]]
[[ "$(git cat-file -t "$GITHUB_REF")" == tag ]]
commit="$(git rev-parse "$GITHUB_REF^{commit}")"
[[ "$(git rev-parse HEAD)" == "$commit" ]]
git merge-base --is-ancestor "$commit" refs/remotes/origin/main

annotation="$(git for-each-ref --format='%(contents)' "$GITHUB_REF")"
run="$(sed -n 's/^Build run: \([0-9]\+\)$/\1/p' <<< "$annotation")"
expected="$(sed -n 's/^Manifest SHA-256: \([0-9a-f]\{64\}\)$/\1/p' <<< "$annotation")"
jar_hash="$(sed -n 's/^JAR SHA-256: \([0-9a-f]\{64\}\)$/\1/p' <<< "$annotation")"
[[ "$run" =~ ^[0-9]+$ && "$expected" =~ ^[0-9a-f]{64}$ && "$jar_hash" =~ ^[0-9a-f]{64}$ ]]
gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run" | jq -e --arg sha "$commit" --arg repo "$GITHUB_REPOSITORY" '
  .head_sha == $sha and .head_branch == "main" and .event == "push" and
  .path == ".github/workflows/build.yml" and .conclusion == "success" and
  .repository.full_name == $repo and .head_repository.full_name == $repo' >/dev/null
gh run download "$run" --repo "$GITHUB_REPOSITORY" --name mechagent-bridge-stable --dir release-assets
(
  cd release-assets
  printf '%s  SHA256SUMS.txt\n' "$expected" | sha256sum -c -
  printf '%s  mechagent-bridge-neoforge-%s+mc1.21.1.jar\n' "$jar_hash" "$version" | sha256sum -c -
  sha256sum -c SHA256SUMS.txt
  jq -e --arg run "$run" --arg sha "$commit" --arg repo "$GITHUB_REPOSITORY" '
    .ciProvenance | .runId == $run and .sha == $sha and .repository == $repo and
    .ref == "refs/heads/main" and .eventName == "push"' RELEASE-INFO.json >/dev/null
)
node scripts/package-release.mjs "$tag" --stable-matrix --verify release-assets --require-clean

release=(--repo "$GITHUB_REPOSITORY")
if ! gh release view "$tag" "${release[@]}" >/dev/null; then
  gh release create "$tag" "${release[@]}" --verify-tag --draft \
    --title "MechAgent Bridge $tag" --notes-file "docs/releases/$tag.md"
fi
state="$(gh release view "$tag" "${release[@]}" --json isDraft,isPrerelease,assets)"
jq -e '.isPrerelease == false' <<< "$state" >/dev/null
draft="$(jq -r .isDraft <<< "$state")"
assets=(release-assets/*)
names="$(printf '%s\n' "${assets[@]##*/}" | sort)"
unexpected="$(comm -13 <(echo "$names") <(jq -r '.assets[].name' <<< "$state" | sort))"
[[ -z "$unexpected" ]] || { echo "Unexpected assets: $unexpected" >&2; exit 1; }
if [[ "$draft" == true ]]; then
  gh release upload "$tag" "${release[@]}" --clobber "${assets[@]}"
fi
remote="$(gh release view "$tag" "${release[@]}" --json assets --jq '.assets[].name' | sort)"
[[ "$remote" == "$names" ]]
download="$(mktemp -d)"
trap 'rm -rf "$download"' EXIT
gh release download "$tag" "${release[@]}" --dir "$download"
for file in "${assets[@]}"; do
  cmp "$file" "$download/${file##*/}"
done
if [[ "$draft" == true ]]; then
  gh release edit "$tag" "${release[@]}" --draft=false --latest
fi
