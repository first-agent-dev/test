# Downloading GitHub sources through codeload (allowed-route pattern)

Problem: in Arena sandboxes `release-assets.githubusercontent.com` (release binaries)
and Maven Central are blocked; `github.com`, `codeload.github.com`, `api.github.com`,
`registry.npmjs.org`, `pypi.org`, `files.pythonhosted.org` are allowed.

Pattern (user-provided, simplified) — fetch ANY repo at ANY commit as a verified tree:

```bash
# Requires: $SRC (cache dir) and a fail() helper.
# Args: <name> <owner/repo> <full commit sha> <sha256 of archive> [sentinel file]
# Result: FETCHED_SOURCE = path to extracted tree.
fetch_github_source() {
  local name="$1" repository="$2" commit="$3" digest="$4" sentinel="${5:-}"
  local archive="$SRC/${name}-${commit}.tar.gz"
  local source="$SRC/${name}-${commit}"
  local temporary
  if [[ ! -s "$archive" ]]; then
    temporary="$(mktemp "$SRC/.${name}.download.XXXXXX")"
    if ! curl --fail --location --silent --show-error --retry 3 \
        --proto '=https' --tlsv1.2 \
        "https://codeload.github.com/${repository}/tar.gz/${commit}" \
        --output "$temporary"; then
      rm -f -- "$temporary"; fail "download failed: $name ($commit)"
    fi
    if ! printf '%s  %s\n' "$digest" "$temporary" | sha256sum --check --status; then
      rm -f -- "$temporary"; fail "SHA-256 mismatch downloading $name ($commit)"
    fi
    mv -- "$temporary" "$archive"
  else
    printf '%s  %s\n' "$digest" "$archive" | sha256sum --check --status \
      || fail "cached archive checksum mismatch: $archive (preserved; inspect manually)"
  fi
  if [[ ! -d "$source" ]]; then
    temporary="$(mktemp -d "$SRC/.${name}.extract.XXXXXX")"
    tar -xzf "$archive" --strip-components=1 --no-same-owner -C "$temporary"
    if [[ -n "$sentinel" && ! -e "$temporary/$sentinel" ]]; then
      rm -rf -- "$temporary"; fail "$name extracted without expected file: $sentinel"
    fi
    mv -- "$temporary" "$source"
  fi
  FETCHED_SOURCE="$source"
}
```

Use it when a build needs pinned sources (not binary release assets): commit SHA +
SHA-256 + sentinel make it reproducible. Binary artifacts that are NOT on codeload
(junit/android.jar release binaries) came in this session via allowed routes:
npm `kotlin-compiler` (official JetBrains, kotlinc-jvm) and PyPI `jdk4py` (JRE).
Commit SHAs come from `api.github.com`; never trust an unpinned HEAD.
