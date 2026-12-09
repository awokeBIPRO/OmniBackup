FROM golang:1.23-alpine AS builder
WORKDIR /src
COPY go.mod ./
COPY *.go ./
RUN CGO_ENABLED=0 GOOS=linux go build -ldflags="-s -w" -o /omnibackup-server .

FROM alpine:3.21
RUN adduser -D -u 1000 omnibackup
WORKDIR /app
COPY --from=builder /omnibackup-server /usr/local/bin/omnibackup-server
RUN mkdir -p /data && chown omnibackup:omnibackup /data
USER omnibackup
VOLUME ["/data"]
EXPOSE 8090
ENV OMNIBACKUP_ADDR=":8090"
ENV OMNIBACKUP_DATA_DIR="/data"
ENTRYPOINT ["omnibackup-server"]
