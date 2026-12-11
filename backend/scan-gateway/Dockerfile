# Office gateway container. Suitable for eSCL network scanners and watched folders (mount the export folders).
# USB drivers (WIA/TWAIN) cannot run in a Linux container; SANE USB needs the device passed through (--device /dev/bus/usb)
# and the scanimage/helper tools added to the image.
#
#   docker build -t dms-scan-gateway backend/scan-gateway
#   docker run -d --name dms-gateway --restart unless-stopped \
#     -e DMS_GATEWAY_KEY=dmsgw_... \
#     -v /srv/dms-gateway/gateway.properties:/config/gateway.properties:ro \
#     -v /srv/dms-gateway/spool:/spool \
#     -v /srv/scans/finance:/watch/finance \
#     dms-scan-gateway
#
# Keep spool.dir=/spool in the properties file, and put the spool on the same volume as the watched folders when
# you can (the gateway moves files atomically; across volumes it falls back to copy + fsync + delete).

FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:17-jre
RUN useradd --system --create-home --uid 10001 gateway \
    && mkdir -p /spool /config /watch && chown -R gateway /spool /watch
COPY --from=build /build/target/scan-gateway.jar /opt/scan-gateway/scan-gateway.jar
USER gateway
VOLUME ["/spool"]
ENV GATEWAY_CONFIG=/config/gateway.properties
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "/opt/scan-gateway/scan-gateway.jar"]
