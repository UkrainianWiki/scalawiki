#!/usr/bin/env bash
# Installs the throw-away wiki of the container specs (WikiContainer), then starts its web server:
# the server reads no file before the settings are complete. The argument is the wiki's name.
set -euo pipefail
cd /var/www/html
data=/var/www/data
mkdir -p "$data/accounts"

# The installer prints no password, and none goes to the container's log.
passfile="$(mktemp)"
php -r 'echo bin2hex(random_bytes(16));' > "$passfile"
php maintenance/run.php install --dbtype=sqlite --dbpath="$data" --server=http://localhost \
  --scriptpath=/w --lang=en --passfile="$passfile" "$1" ExampleInstaller
rm "$passfile"
cat /container/settings.php >> LocalSettings.php
echo 'Alias /w /var/www/html' > /etc/apache2/conf-enabled/script-path.conf

# No interwiki prefixes: "Commons:" begins titles of this wiki.
php maintenance/run.php sql --query "DELETE FROM interwiki"

touch "$data/mails"
chown -R www-data:www-data "$data" images cache
chmod 700 "$data"
exec apache2-foreground
