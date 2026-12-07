# gRPC ManagedChannel sender

The `opentelemetry-exporter-sender-grpc-managed-channel` artifact sends OTLP/gRPC requests through a
grpc-java `ManagedChannel`.

## Configuration

Users are generally expected to bring their own `ManagedChannel`. Pass it to the trace, metric, or
log exporter builder using `setChannel`. The channel controls transport behavior, including retries,
TLS, load balancing, and keep-alive.

If you omit a channel, the sender creates a minimal fallback channel from the exporter endpoint's
host, port, and scheme (TLS or plaintext). The fallback channel and sender only adhere to these
exporter builder options:

- endpoint
- compression
- headers
- timeout
- executor

All other exporter builder options are ignored. This includes `setRetryPolicy`, even when it is set
to `null`.

## Retries

To customize retries, configure a retry policy in the service config of your `ManagedChannel`. To
disable retries, call `disableRetry()` on the grpc-java channel builder. See the
[gRPC retry guide](https://grpc.io/docs/guides/retry/) for configuration details.
