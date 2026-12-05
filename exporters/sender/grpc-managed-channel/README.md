# gRPC ManagedChannel sender

The `opentelemetry-exporter-sender-grpc-managed-channel` artifact sends OTLP/gRPC requests through a
grpc-java `ManagedChannel`.

## Retries

This sender ignores the OTLP gRPC exporter builder's `setRetryPolicy` setting, including when it is
set to `null`. The `ManagedChannel` controls retry behavior.

If you omit a channel, the sender creates one using the exporter endpoint's host, port, and scheme
(TLS or plaintext).

For custom retries, configure a retry policy in the channel's service config. To disable retries,
call `disableRetry()` on the grpc-java channel builder. Pass the resulting channel to the trace,
metric, or log exporter builder using `setChannel`.

See the [gRPC retry guide](https://grpc.io/docs/guides/retry/) for configuration details.
