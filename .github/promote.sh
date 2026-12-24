#!/usr/bin/env bash
# Делает пробный выпуск стабильным. Без аргумента берёт самый новый пробный.
# В описание попадает всё, что вышло после прошлой стабильной версии: её читатели промежуточных описаний не видели.
set -euo pipefail

all=$(gh api "repos/$GH_REPO/releases?per_page=100" | jq '[.[] | select(.draft | not) | . + {build: (.tag_name | capture("-(?<n>[0-9]+)$").n | tonumber)}] | sort_by(-.build)')
stable=$(jq '[.[] | select(.prerelease | not) | .build] | max // 0' <<< "$all")
tag=${1:-$(jq -r '[.[] | select(.prerelease)][0].tag_name // empty' <<< "$all")}
build=$(jq --arg t "$tag" '[.[] | select(.tag_name == $t and .prerelease) | .build][0] // 0' <<< "$all")

if [ "$build" -le "$stable" ]; then
  echo "Нечего выпускать: «$tag» не пробный выпуск новее стабильного $stable." >&2
  exit 1
fi

notes=$(mktemp)
jq -r --argjson from "$stable" --argjson to "$build" '.[] | select(.build > $from and .build <= $to) | .body // "" | gsub("\r"; "") | sub("\n+$"; "")' <<< "$all" | awk 'NF && !seen[$0]++' > "$notes"
gh release edit "$tag" --prerelease=false --latest --notes-file "$notes"
