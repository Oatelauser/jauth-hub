FROM docker.io/library/eclipse-temurin:25-jre-noble

RUN groupadd --gid 10001 jauth \
    && useradd --uid 10001 --gid 10001 --home-dir /var/lib/jauth --no-create-home --shell /usr/sbin/nologin jauth \
    && install -d -o jauth -g jauth -m 0750 /var/lib/jauth \
    && install -d -m 0755 /run/jauth/keys

WORKDIR /opt/jauth
COPY jauth-hub.jar ./jauth-hub.jar

ENV SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080 \
    JAUTH_DATA_DIR=/var/lib/jauth

USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/jauth/jauth-hub.jar"]
