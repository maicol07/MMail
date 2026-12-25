# syntax=docker/dockerfile:1

FROM rust:1-alpine AS builder
WORKDIR /app

RUN apk add --no-cache musl-dev

# Cache dependencies separately from application sources
COPY Cargo.toml Cargo.lock ./
RUN mkdir -p src && echo 'fn main() {}' > src/main.rs \
    && cargo build --release --locked \
    && rm -rf src

COPY src ./src
RUN touch src/main.rs && cargo build --release --locked

FROM gcr.io/distroless/static-debian13:nonroot AS prod
COPY --from=builder /app/target/release/mmail-push-relay /usr/local/bin/mmail-push-relay

EXPOSE 8080
ENV PORT=8080
ENV RUST_LOG=info

# Same user as the base image, stated explicitly for the config scan (DS-0002)
USER nonroot

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
    CMD ["/usr/local/bin/mmail-push-relay", "--healthcheck"]

ENTRYPOINT ["/usr/local/bin/mmail-push-relay"]
