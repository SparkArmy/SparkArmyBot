# Image of the bot for Pterodactyl, also usable without it.
# Build the files first: ./gradlew dockerFiles
FROM ghcr.io/ptero-eggs/yolks:java_25

# Shows the package at the repository on GitHub.
LABEL org.opencontainers.image.source="https://github.com/SparkArmy/SparkArmyBot"

# Not in /home/container: Pterodactyl puts the folder of the server over it.
# The libraries come first, as they change less often than the bot and can then be reused.
COPY build/docker/libs /opt/sparkarmybot/libs
COPY build/docker/configs/config /opt/sparkarmybot/defaults
COPY --chmod=755 deploy/docker/start.sh /opt/sparkarmybot/start.sh
COPY build/docker/SparkArmyBot.jar /opt/sparkarmybot/SparkArmyBot.jar

# Read by /entrypoint.sh of the base image. Pterodactyl replaces it with the start command of the egg.
ENV STARTUP="java -Xms128M -XX:MaxRAMPercentage=75.0 -jar /opt/sparkarmybot/SparkArmyBot.jar"

ENTRYPOINT ["/usr/bin/tini", "-g", "--", "/opt/sparkarmybot/start.sh"]
