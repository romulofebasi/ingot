#!/bin/sh
# Apply the repository settings of ADR-0019 with the GitHub CLI. Idempotent: run it again
# after a transfer or after making the repository public. Features GitHub offers only to
# public repositories (or with Advanced Security) are reported as skipped, not failed.
#
# Usage: scripts/repo-settings.sh <owner/repo>
# Requires: gh, authenticated as a repository administrator.
set -eu
repo=${1:?usage: scripts/repo-settings.sh <owner/repo>}

ok() { printf 'ok       %s\n' "$1"; }
skip() { printf 'skipped  %s (%s)\n' "$1" "$2"; }
try() { # try <label> <gh api args...>: report instead of failing
    label=$1; shift
    if out=$(gh api "$@" 2>&1 >/dev/null); then ok "$label"; else skip "$label" "$(printf '%s' "$out" | head -1)"; fi
}

private=$(gh api "repos/$repo" -q .private)
owner_type=$(gh api "repos/$repo" -q .owner.type)
echo "repository $repo (private: $private, owner: $owner_type)"

# Merging: squash only, so main stays one commit per pull request; branches are deleted.
gh api -X PATCH "repos/$repo" --silent \
    -F allow_squash_merge=true -F allow_merge_commit=false -F allow_rebase_merge=false \
    -F delete_branch_on_merge=true -F allow_update_branch=true \
    -f squash_merge_commit_title=PR_TITLE -f squash_merge_commit_message=PR_BODY
ok "merge methods: squash only, delete branches on merge"

# Actions: the default token is read-only and never approves pull requests.
gh api -X PUT "repos/$repo/actions/permissions/workflow" --silent \
    -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false
ok "actions: read-only default token"
try "actions: approval for first-time contributors' workflows" -X PUT \
    "repos/$repo/actions/permissions/fork-pr-contributor-approval" -f approval_policy=first_time_contributors

# Bypass for administrators: maintainers merge their own pull requests once the checks pass;
# everyone else needs a code owner's approval.
if [ "$owner_type" = Organization ]; then
    bypass='[{"actor_id":5,"actor_type":"RepositoryRole","bypass_mode":"always"},{"actor_id":1,"actor_type":"OrganizationAdmin","bypass_mode":"always"}]'
else
    bypass='[{"actor_id":5,"actor_type":"RepositoryRole","bypass_mode":"always"}]'
fi

upsert_ruleset() { # upsert_ruleset <name> <json>
    id=$(gh api "repos/$repo/rulesets" -q ".[] | select(.name == \"$1\") | .id" | head -1)
    if [ -n "$id" ]; then
        printf '%s' "$2" | gh api -X PUT "repos/$repo/rulesets/$id" --input - --silent
    else
        printf '%s' "$2" | gh api -X POST "repos/$repo/rulesets" --input - --silent
    fi
}

upsert_ruleset main "$(cat <<EOF
{"name":"main","target":"branch","enforcement":"active",
 "conditions":{"ref_name":{"include":["~DEFAULT_BRANCH"],"exclude":[]}},
 "bypass_actors":$bypass,
 "rules":[
  {"type":"deletion"},
  {"type":"non_fast_forward"},
  {"type":"pull_request","parameters":{"required_approving_review_count":1,"dismiss_stale_reviews_on_push":true,
    "require_code_owner_review":true,"require_last_push_approval":true,"required_review_thread_resolution":true,
    "allowed_merge_methods":["squash"]}},
  {"type":"required_status_checks","parameters":{"strict_required_status_checks_policy":false,
    "required_status_checks":[{"context":"Gate"},{"context":"Bridges on the floor JDK"},{"context":"Gradle floor"},{"context":"Bench gate"},{"context":"DCO"}]}}
 ]}
EOF
)"
ok "ruleset main: pull request, code owner approval, Gate, Bridges on the floor JDK, Gradle floor, Bench gate, DCO, no force push or deletion"

upsert_ruleset "release tags" "$(cat <<EOF
{"name":"release tags","target":"tag","enforcement":"active",
 "conditions":{"ref_name":{"include":["refs/tags/v*"],"exclude":[]}},
 "bypass_actors":$bypass,
 "rules":[{"type":"creation"},{"type":"update"},{"type":"deletion"},{"type":"non_fast_forward"}]}
EOF
)"
ok "ruleset release tags: only maintainers create v* tags; never moved or deleted"

# The rulesets replace classic branch protection.
try "classic branch protection removed (rulesets replace it)" -X DELETE "repos/$repo/branches/main/protection"

# Security features.
try "dependabot alerts" -X PUT "repos/$repo/vulnerability-alerts"
try "dependabot security updates" -X PUT "repos/$repo/automated-security-fixes"
try "private vulnerability reporting" -X PUT "repos/$repo/private-vulnerability-reporting"
printf '%s' '{"security_and_analysis":{"secret_scanning":{"status":"enabled"},"secret_scanning_push_protection":{"status":"enabled"}}}' |
    { if out=$(gh api -X PATCH "repos/$repo" --input - 2>&1 >/dev/null); then ok "secret scanning and push protection";
      else skip "secret scanning and push protection" "$(printf '%s' "$out" | head -1)"; fi; }

# Discussions: questions and ideas, once outsiders can see the repository.
if [ "$private" = false ]; then
    gh api -X PATCH "repos/$repo" --silent -F has_discussions=true
    ok "discussions enabled (create the Q&A and Ideas categories in the web UI)"
else
    skip "discussions" "enabled when the repository is public"
fi
