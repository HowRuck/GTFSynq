# Oracle GraalVM is required because G1 is not available in Mandrel or GraalVM
# Community Edition. The 25i6 (25.6.x) train is the Oracle GraalVM line that
# exposes the public bootstrap API Quarkus 4 expects; the 25.0.x Oracle images
# still lack it (see quarkusio/quarkus#58350).
# Quarkus mounts the build project at /project and resolves relative paths from
# that working directory, but the upstream image uses /app and does not create
# /project (which Quarkus also probes before mounting it).
FROM container-registry.oracle.com/graalvm/native-image:25i6

RUN mkdir -p /project
WORKDIR /project
