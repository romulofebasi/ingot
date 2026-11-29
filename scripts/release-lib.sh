#!/usr/bin/env bash
#
# release-lib.sh (Febasi standard). Shared release preconditions, sourced by every
# stack's scripts/release.sh so the tag rules of febasi-standards ADR-0002
# (version tags and GitHub Releases) hold the same way for
# Node, Rust and Swift. Requires bash, `set -E` in the caller (so the restore trap
# fires inside functions) and CLIFF.

release_die() {
  echo "$1" >&2
  exit 1
}

# Rolls a failed release back to the preflight commit. The tree was fully clean at
# preflight, so a hard reset discards only what this script changed; a tag created
# before the failure is deleted, and a first CHANGELOG.md is removed.
release_rollback() {
  git reset --quiet --hard "$RELEASE_START"
  [ -z "${RELEASE_TAG:-}" ] || git tag -d "$RELEASE_TAG" >/dev/null 2>&1 || true
  [ "$RELEASE_HAD_CHANGELOG" = 1 ] || rm -f CHANGELOG.md
  echo "Release aborted; the repository is back at ${RELEASE_START:0:12}." >&2
}

# Clean tree, known default branch, allowed release branch, and HEAD equal to the
# pushed branch tip. Arms the rollback for every later failure.
release_preflight() {
  if [ -n "$(git status --porcelain)" ]; then
    release_die "Working tree is dirty. Commit or stash before releasing."
  fi
  git fetch --quiet --tags origin || release_die "Cannot fetch origin; a release must compare against it."

  local default branch
  default="$(git symbolic-ref --quiet --short refs/remotes/origin/HEAD 2>/dev/null)" ||
    release_die "origin/HEAD is not set. Run: git remote set-head origin --auto"
  default="${default#origin/}"
  branch="$(git symbolic-ref --quiet --short HEAD)" ||
    release_die "Detached HEAD. Check out $default (or a release/vMAJOR branch) first."
  case "$branch" in
    "$default" | release/v[0-9]*) ;;
    *) release_die "Release from $default or a release/vMAJOR maintenance branch only (ADR-0002)." ;;
  esac
  if [ "$(git rev-parse HEAD)" != "$(git rev-parse --verify --quiet "origin/$branch")" ]; then
    release_die "HEAD differs from origin/$branch. Release only merged, pushed commits (ADR-0002)."
  fi

  RELEASE_BRANCH="$branch"
  RELEASE_START="$(git rev-parse HEAD)"
  RELEASE_TAG=""
  RELEASE_HAD_CHANGELOG=0
  if git cat-file -e "HEAD:CHANGELOG.md" 2>/dev/null; then RELEASE_HAD_CHANGELOG=1; fi
  trap release_rollback ERR
  trap 'release_rollback; exit 130' INT TERM
}

# Succeeds when semver $1 is strictly greater than $2 (SemVer 2.0.0 precedence for
# the alpha|beta|rc.N identifiers this standard allows).
release_semver_gt() {
  local a="${1#v}" b="${2#v}" ac ap bc bp i x y
  ac="${a%%-*}"; bc="${b%%-*}"
  case "$a" in *-*) ap="${a#*-}" ;; *) ap="" ;; esac
  case "$b" in *-*) bp="${b#*-}" ;; *) bp="" ;; esac
  for i in 1 2 3; do
    x="$(echo "$ac" | cut -d. -f"$i")"; y="$(echo "$bc" | cut -d. -f"$i")"
    [ "$x" -gt "$y" ] && return 0
    [ "$x" -lt "$y" ] && return 1
  done
  [ "$ap" = "$bp" ] && return 1
  [ -z "$ap" ] && return 0    # a final outranks any pre-release of the same core
  [ -z "$bp" ] && return 1
  x="${ap%%.*}"; y="${bp%%.*}"
  [ "$x" \> "$y" ] && return 0  # alpha < beta < rc
  [ "$x" \< "$y" ] && return 1
  [ "${ap#*.}" -gt "${bp#*.}" ]
}

# Highest version tag reachable from HEAD, or empty.
release_highest_tag() {
  local tag best=""
  for tag in $(git tag --merged HEAD --list 'v[0-9]*'); do
    printf '%s\n' "${tag#v}" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$' || continue
    if [ -z "$best" ] || release_semver_gt "$tag" "$best"; then best="$tag"; fi
  done
  echo "$best"
}

# Prints the next tag. Accepts nothing (computed from commits), major|minor|patch,
# or an explicit version such as 1.2.0 or 1.2.0-rc.1 (needed to start or promote a
# pre-release, which git-cliff cannot infer).
release_next() {
  local arg="${1:-}" version next
  case "$arg" in
    "" | major | minor | patch)
      if [ -z "$arg" ]; then next="$($CLIFF --bumped-version)"; else next="$($CLIFF --bump "$arg" --bumped-version)"; fi
      # A tag without the v prefix would never trigger release.yml.
      printf '%s\n' "$next" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$' ||
        release_die "git-cliff proposed '$next', not a vX.Y.Z tag; check tag_pattern in cliff.toml."
      echo "$next"
      ;;
    *)
      version="${arg#v}"
      printf '%s\n' "$version" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$' ||
        release_die "Unknown argument '$arg'. Use major, minor, patch or a version like 1.2.0-rc.1."
      echo "v$version"
      ;;
  esac
}

# Refuses a tag that exists locally or on origin (pushed tags are immutable), a
# version not above the highest reachable tag, and a major outside release/vMAJOR.
release_check_tag() {
  local highest
  highest="$(release_highest_tag)"
  if [ -n "$highest" ] && ! release_semver_gt "$1" "$highest"; then
    release_die "$1 is not above the highest reachable tag $highest."
  fi
  case "$RELEASE_BRANCH" in
    release/v[0-9]*)
      local major="${RELEASE_BRANCH#release/v}" next="${1#v}"
      [ "${next%%.*}" = "${major%%.*}" ] || release_die "$RELEASE_BRANCH releases only major ${major%%.*}."
      ;;
  esac
  if git rev-parse --quiet --verify "refs/tags/$1" >/dev/null; then
    release_die "Tag $1 already exists; no unreleased changes to cut."
  fi
  if git ls-remote --exit-code --tags origin "refs/tags/$1" >/dev/null 2>&1; then
    release_die "Tag $1 already exists on origin; fetch it and choose another version."
  fi
}

# Regenerates CHANGELOG.md. A final release folds its pre-releases into one section.
release_changelog() {
  local next="$1" baseline="$2"
  case "$next" in
    *-*) $CLIFF "$baseline"..HEAD --tag "$next" --output CHANGELOG.md ;;
    *) $CLIFF --ignore-tags 'v[0-9]+\.[0-9]+\.[0-9]+-.*' "$baseline"..HEAD --tag "$next" --output CHANGELOG.md ;;
  esac
}

# Commits the release and creates the annotated tag, then disarms the restore trap.
# Stages tracked changes (version files, lockfiles) plus CHANGELOG.md, never
# untracked build output.
release_commit_and_tag() {
  local next="$1"
  git add -u
  git add -- CHANGELOG.md
  git commit --quiet -m "chore(release): $next"
  RELEASE_TAG="$next"
  git tag -a "$next" -m "$next"
  trap - ERR INT TERM
  echo
  echo "Tagged $next. Review, then: git push --follow-tags"
}
