#!/bin/bash
# Prepares the settings in the folder of the server and then starts the bot.
cd /home/container || exit 1
DEFAULTS=/opt/sparkarmybot/defaults
SETTINGS=configs/config

mkdir -p "$SETTINGS" || exit 1
# Always the example of this version. Own log settings are kept.
cp "$DEFAULTS/config.example.json" "$SETTINGS/config.example.json"
[ -f "$SETTINGS/logback.xml" ] || cp "$DEFAULTS/logback.xml" "$SETTINGS/logback.xml"

if [ ! -f "$SETTINGS/config.json" ]; then
    echo "$SETTINGS/config.json is missing. Copy config.example.json to config.json, fill it in and start again."
    exit 1
fi

# The one of the base image, which runs the start command.
exec /entrypoint.sh
