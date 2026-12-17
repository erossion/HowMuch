#!/usr/bin/env bash
# Stage an already-signed public Beta without putting binaries on the source branch.
set -euo pipefail
test "$#" = 2 || { echo "usage: stage.sh <beta-tag> <apk>" >&2; exit 2; }
tag="$1"
apk="$(realpath "$2")"
[[ "$tag" =~ ^beta-([0-9]+\.[0-9]+\.[0-9]+)(-([0-9]+))?$ ]]
version="${BASH_REMATCH[1]}-beta"
if [[ -n "${BASH_REMATCH[3]}" ]]; then version="$version.${BASH_REMATCH[3]}"; fi
cd "$(git rev-parse --show-toplevel)"
test "$(git branch --show-current)" = feat/howmuch-2.0
target="$(git rev-parse HEAD)"
test -z "$(git status --porcelain --untracked-files=all)"
test "$target" = "$(git ls-remote origin refs/heads/feat/howmuch-2.0 | cut -f1)"
dir="$(mktemp -d)"
trap 'rm -f "$dir/index" "$dir/cert" "$dir/badging" "$dir/draft" "$dir/tag.txt" "$dir/target.txt" "$dir/SHA256SUMS.txt"; rmdir "$dir"' EXIT
apksigner verify --print-certs "$apk" > "$dir/cert"
grep -Fx 'Signer #1 certificate SHA-256 digest: 3245c91a26ab9db2593c33e71f3e6e6e1fe51edb8ed6c7ce1e6c71afb3a1dfb6' "$dir/cert"
aapt dump badging "$apk" > "$dir/badging"
grep -F "package: name='com.howmuch.app.beta'" "$dir/badging" | grep -F "versionName='$version'"
grep -Fx "application-label:'HowMuch Beta'" "$dir/badging"
if grep -q application-debuggable "$dir/badging"; then exit 1; fi
gh release view "$tag" --repo erossion/HowMuch --json isDraft,isPrerelease,targetCommitish > "$dir/draft"
jq -e --arg target "$target" '.isDraft and .isPrerelease and .targetCommitish == $target' "$dir/draft"
printf '%s\n' "$target" > "$dir/target.txt"
printf '%s\n' "$tag" > "$dir/tag.txt"
name="HowMuch-$version.apk"
printf '%s  %s\n' "$(sha256sum "$apk" | cut -d ' ' -f1)" "$name" > "$dir/SHA256SUMS.txt"
ref=refs/heads/dist/howmuch-beta
parent="$(git ls-remote origin "$ref" | cut -f1)"
parents=()
if [[ -n "$parent" ]]; then
  git fetch --no-tags origin "$ref"
  parents=(-p "$parent")
fi
export GIT_INDEX_FILE="$dir/index"
git read-tree --empty
add_public_asset() {
  git update-index --add --cacheinfo "100644,$(git hash-object -w "$1"),$2"
}
add_public_asset tools/beta/upload.yml .github/workflows/upload.yml
add_public_asset .github/scripts/test_packages.py .github/scripts/test_packages.py
add_public_asset "$apk" "$name"
for item in SHA256SUMS.txt tag.txt target.txt; do add_public_asset "$dir/$item" "$item"; done
tree="$(git write-tree)"
git ls-tree -r "$tree"
commit="$(git commit-tree "$tree" "${parents[@]}" -m "Stage signed $tag from $target")"
git push origin "$commit:$ref"
