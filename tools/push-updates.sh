#!/usr/bin/env bash
# Записать списки версий в main (зовут build.yml, promote.yml, rollback.yml).
set -e
git config user.name "tvhub-bot"; git config user.email "tvhub-bot@users.noreply.github.com"
git add updates.json updates-beta.json "${@:2}"
git commit -m "updates.json: $1" || { echo "без изменений"; exit 0; }
# пока собирали, в main мог лечь другой коммит: подтянуть его и положить свой поверх
git push origin HEAD:main || { git fetch --unshallow origin main || git fetch origin main; git rebase -X theirs origin/main && git push origin HEAD:main; }
