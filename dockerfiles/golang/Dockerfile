ARG IMAGE_BUILD
ARG IMAGE_RUNTIME

FROM ${IMAGE_BUILD} as builder
ENV GOPROXY=http://nexus.concurrent2024.com/repository/goproxy.cn,https://goproxy.cn,direct
ENV GOFLAGS="-buildvcs=false"
WORKDIR /build
COPY go.mod go.sum ./
RUN go mod download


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
WORKDIR /app
COPY --from=builder /build/ .
CMD ["./start"]
