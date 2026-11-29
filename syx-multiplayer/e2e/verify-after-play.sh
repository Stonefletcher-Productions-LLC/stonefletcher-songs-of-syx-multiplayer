#!/usr/bin/env bash
# Waits until no player game is running (a java game without -Dsyxmp. flags) for 2 minutes, then
# builds, installs the dev build and runs the 0.5.3 verification: citizens-panel monkey with the
# bonus-cache fix off (A, expected to desync) and on (B, expected clean), then a regression sweep.
# Aborts as soon as a player game shows up again (it never touches one).
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"; cd "$HERE/.." || exit 1
user_game() {
  powershell -NoProfile -Command "@(Get-CimInstance Win32_Process -Filter \"name='java.exe' or name='javaw.exe'\" | Where-Object { \$_.CommandLine -notmatch '-Dsyxmp\.' -and \$_.CommandLine -notmatch 'Xfer.java' }).Count" | tr -d '\r'
}
guard() { [ "$(user_game)" = "0" ] || { echo "ABORT: a player game is running ($1)"; exit 2; }; }
quiet=0
until [ $quiet -ge 120 ]; do
  if [ "$(user_game)" = "0" ]; then quiet=$((quiet + 10)); else quiet=0; fi
  sleep 10
done
echo "no player game for 2 min: starting $(date +%T)"
guard build; bash test.sh 2>&1 | grep -E 'error:|ALL TESTS|unlisted|could not install' || exit 1
for v in "A:-Dsyxmp.test.noboostfix=1" "B:"; do
  tag=${v%%:*}; fix=${v#*:}
  for seed in 77 505; do
    guard "run $tag $seed"
    out=$(EXTRA="-Dsyxmp.monkey.rate=8 -Dsyxmp.monkey.panel=citizens $fix" bash e2e/monkey-bisect.sh $seed 420 25 2>&1 | head -1 | cut -c1-200)
    echo "$tag (bonus fix $([ -n "$fix" ] && echo OFF || echo ON)) $out"
  done
done
guard rejoin
# Forced desync on a clicking joiner: it must rejoin (no "unexpected CLIENT_COMMAND" loop) and stay in sync.
JOINER_MODE=menu JOINER_EXTRA="-Dsyxmp.test.desyncat=9000" bash e2e/run-pair.sh -Dsyxmp.autospeed=5   -Dsyxmp.statecheck.minutes=0.25 -Dsyxmp.monkey=616 -Dsyxmp.monkey.rate=6 >/dev/null 2>&1
bash e2e/sleep-for.sh 480
echo "rejoin: forced=$(grep -ac 'forced desync' e2e/logs/joiner.log) rejoined=$(grep -ac 'rejoin complete' e2e/logs/joiner.log) dropped=$(grep -ac 'action dropped' e2e/logs/joiner.log) unexpected=$(grep -ac 'unexpected CLIENT_COMMAND' e2e/logs/host.log) checks_ok=$(grep -ac 'state check ok' e2e/logs/joiner.log) mismatches=$(grep -a 'STATE MISMATCH' e2e/logs/joiner.log | grep -avc 'MESSAGES$')"
bash e2e/kill-games.sh >/dev/null 2>&1
guard sweep
EXTRA="-Dsyxmp.monkey.rate=8" bash e2e/monkey-suite.sh "101 303 909" 300 25 2>&1 | cut -c1-200
bash e2e/kill-games.sh >/dev/null 2>&1
echo "done $(date +%T)"
