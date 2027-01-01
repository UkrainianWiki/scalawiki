#!/usr/bin/env bash
# Makes an account with a bot password, as the web server's user, and leaves the login and the
# password in a file of the container, one line each; they are not printed.
# usage: account.sh {name} {group, or empty} {email, or empty}
set -euo pipefail
cd /var/www/html
umask 077
name="$1" group="$2" email="$3"
secret() { php -r 'echo bin2hex(random_bytes(16));'; }
grants=basic,highvolume,editpage,editprotected,createeditmovepage,uploadfile,uploadeditmovefile
grants+=,sendemail,delete,protect

groups=()
if [ -n "$group" ]; then groups=(--custom-groups "$group"); fi
php maintenance/run.php createAndPromote "${groups[@]}" "$name" "$(secret)" > /dev/null
if [ -n "$email" ]; then
  php maintenance/run.php resetUserEmail --no-reset-password "$name" "$email" > /dev/null
fi
password="$(secret)"
php maintenance/run.php createBotPassword --appid container --grants "$grants" \
  "$name" "$password" > /dev/null
printf '%s\n%s\n' "$name@container" "$password" > "/var/www/data/accounts/$name"
