#!/bin/bash
# Makes the .deb that Compose/jpackage builds installable on Ubuntu 22.04 and newer:
# the "t64" library names of 24.04 get their older names as alternatives, and
# mpv (the player) becomes a dependency so apt installs it too.
set -euo pipefail
IN=$1; OUT=$2
T=$(mktemp -d)
fakeroot sh -c "dpkg-deb -R '$IN' '$T/pkg' && \
  sed -i -E 's/\\b(libasound2t64)\\b/libasound2t64 | libasound2/; s/\\b(libpng16-16t64)\\b/libpng16-16t64 | libpng16-16/; s/^(Depends: .*)$/\\1, mpv, libnotify-bin/' '$T/pkg/DEBIAN/control' && \
  sed -i -E 's/^Depends: (.*), mpv, libnotify-bin *,? *$/Depends: \\1, mpv, libnotify-bin/' '$T/pkg/DEBIAN/control' && \
  find '$T/pkg' -type f -name '*.desktop' -exec sed -i -E 's/^Name=.*/Name=Berrie TV/; s/^Comment=.*/Comment=Live TV, guide and recordings/' {} + && \\
  dpkg-deb -Zxz -b '$T/pkg' '$OUT' >/dev/null"
rm -rf "$T"
dpkg-deb -f "$OUT" Depends
