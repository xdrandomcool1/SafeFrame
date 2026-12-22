#!/bin/sh
# Writes a hash of every CSS/JS file into index.html (?v=…): Cloudflare keeps those files for hours.
cd "$(dirname "$0")" || exit 1
for f in site.css motion.js aura.js site.js; do
  h=$(shasum -a 256 "$f" | cut -c1-10)
  sed -i.tmp "s#/$f?v=[0-9a-f]*#/$f?v=$h#" index.html && rm index.html.tmp
done
