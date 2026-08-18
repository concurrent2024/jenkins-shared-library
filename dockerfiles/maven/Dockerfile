ARG IMAGE_BUILD
ARG IMAGE_RUNTIME

FROM ${IMAGE_BUILD} as builder
WORKDIR /build
COPY ./settings.xml .
COPY ./pom.xml .
RUN mvn -B -f pom.xml -s settings.xml dependency:go-offline
COPY src ./src
RUN mvn -Dmaven.test.skip=true -s settings.xml clean package


FROM ${IMAGE_RUNTIME}
ARG IMAGE_BUILD
ARG IMAGE_RUNTIME
ARG BRANCH
ARG REVISION
LABEL revision="${REVISION}" \
      branch="${BRANCH}" \
      build-image="${IMAGE_BUILD}" \
      runtime-image="${IMAGE_RUNTIME}"
ENV LANG=C.UTF-8
ENV TZ=Asia/Shanghai

COPY container_start_server.sh /app/container_start_server.sh
RUN chmod +x /app/container_start_server.sh 
COPY --from=builder /build/target/*.jar /app/app.jar
WORKDIR /app
ENTRYPOINT ["./container_start_server.sh"]