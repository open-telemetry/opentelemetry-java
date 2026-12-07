/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.extension.trace.jaeger.sampler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.linecorp.armeria.common.TlsKeyPair;
import com.linecorp.armeria.common.grpc.protocol.ArmeriaStatusException;
import com.linecorp.armeria.server.ServerBuilder;
import com.linecorp.armeria.server.grpc.GrpcService;
import com.linecorp.armeria.testing.junit5.server.SelfSignedCertificateExtension;
import com.linecorp.armeria.testing.junit5.server.ServerExtension;
import io.github.netmikey.logunit.api.LogCapturer;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import io.opentelemetry.exporter.internal.TlsUtil;
import io.opentelemetry.exporter.sender.okhttp.internal.OkHttpGrpcSender;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.GrpcResponse;
import io.opentelemetry.sdk.common.export.GrpcSender;
import io.opentelemetry.sdk.common.export.GrpcStatusCode;
import io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2.Sampling;
import io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2.Sampling.RateLimitingSamplingStrategy;
import io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2.Sampling.SamplingStrategyParameters;
import io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2.Sampling.SamplingStrategyType;
import io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2.SamplingManagerGrpc;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;
import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.support.ParameterDeclarations;
import org.slf4j.event.Level;
import org.slf4j.event.LoggingEvent;

@SuppressLogger(JaegerRemoteSampler.class)
class JaegerRemoteSamplerTest {

  private static final String SERVICE_NAME = "my-service";
  private static final int RATE = 999;

  private static final ConcurrentLinkedQueue<ArmeriaStatusException> grpcErrors =
      new ConcurrentLinkedQueue<>();

  private static final ConcurrentLinkedQueue<Sampling.SamplingStrategyResponse> responses =
      new ConcurrentLinkedQueue<>();

  private static final AtomicInteger requestCount = new AtomicInteger();

  private static void addGrpcError(GrpcStatusCode code, @Nullable String message) {
    grpcErrors.add(new ArmeriaStatusException(code.getValue(), message));
  }

  @RegisterExtension
  LogCapturer logs = LogCapturer.create().captureForType(JaegerRemoteSampler.class, Level.TRACE);

  @Order(1)
  @RegisterExtension
  static final SelfSignedCertificateExtension certificate = new SelfSignedCertificateExtension();

  @RegisterExtension
  @Order(2)
  static final SelfSignedCertificateExtension clientCertificate =
      new SelfSignedCertificateExtension();

  private static final AtomicInteger defaultRate = new AtomicInteger(RATE);

  @Order(3)
  @RegisterExtension
  static final ServerExtension server =
      new ServerExtension() {
        @Override
        protected void configure(ServerBuilder sb) {
          sb.service(
              GrpcService.builder()
                  .addService(
                      new SamplingManagerGrpc.SamplingManagerImplBase() {
                        @Override
                        public void getSamplingStrategy(
                            SamplingStrategyParameters request,
                            StreamObserver<
                                    io.opentelemetry.sdk.extension.trace.jaeger.proto.api_v2
                                        .Sampling.SamplingStrategyResponse>
                                responseObserver) {
                          requestCount.incrementAndGet();
                          ArmeriaStatusException grpcError = grpcErrors.poll();
                          if (grpcError != null) {
                            responseObserver.onError(grpcError);
                            return;
                          }
                          Sampling.SamplingStrategyResponse response = responses.poll();
                          // use default
                          if (response == null) {
                            response =
                                Sampling.SamplingStrategyResponse.newBuilder()
                                    .setStrategyType(SamplingStrategyType.RATE_LIMITING)
                                    .setRateLimitingSampling(
                                        RateLimitingSamplingStrategy.newBuilder()
                                            .setMaxTracesPerSecond(defaultRate.get())
                                            .build())
                                    .build();
                          }
                          responseObserver.onNext(response);
                          responseObserver.onCompleted();
                        }
                      })
                  .autoCompression(true)
                  .build());
          sb.http(0);
          sb.https(0);
          sb.tls(TlsKeyPair.of(certificate.privateKey(), certificate.certificate()));
          sb.tlsCustomizer(ssl -> {
            ssl.clientAuth(ClientAuth.OPTIONAL);
            ssl.trustManager(clientCertificate.certificate());
          });
        }
      };

  @BeforeEach
  public void before() {
    grpcErrors.clear();
    responses.clear();
    defaultRate.set(RATE);
    requestCount.set(0);
  }

  @Test
  void connectionWorks() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));

      // verify
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{999.00}");
    }
  }

  @Test
  void shutdown() {
    JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setServiceName(SERVICE_NAME)
            .build();

    CompletableResultCode first = sampler.shutdown();
    CompletableResultCode second = sampler.shutdown();

    assertThat(first.join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
    assertThat(second.isSuccess()).isTrue();
  }

  @Test
  void tlsConnectionWorks() throws IOException {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpsUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setTrustedCertificates(Files.readAllBytes(certificate.certificateFile().toPath()))
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));

      // verify
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{999.00}");
    }
  }

  @ParameterizedTest
  @ArgumentsSource(ClientPrivateKeyProvider.class)
  void clientTlsConnectionWorks(byte[] privateKey) throws IOException {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpsUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setTrustedCertificates(Files.readAllBytes(certificate.certificateFile().toPath()))
            .setClientTls(
                privateKey, Files.readAllBytes(clientCertificate.certificateFile().toPath()))
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));

      // verify
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{999.00}");
    }
  }

  private static class ClientPrivateKeyProvider implements ArgumentsProvider {
    @Override
    @SuppressWarnings("PrimitiveArrayPassedToVarargsMethod")
    public Stream<? extends Arguments> provideArguments(
        ParameterDeclarations parameters, ExtensionContext context) throws Exception {
      return Stream.of(
          arguments(named("PEM", Files.readAllBytes(clientCertificate.privateKeyFile().toPath()))),
          arguments(named("DER", clientCertificate.privateKey().getEncoded())));
    }
  }

  @Test
  void tlsViaSslContext() throws Exception {
    X509TrustManager trustManager = TlsUtil.trustManager(certificate.certificate().getEncoded());

    X509KeyManager keyManager =
        TlsUtil.keyManager(
            clientCertificate.privateKey().getEncoded(),
            clientCertificate.certificate().getEncoded());

    SSLContext sslContext = SSLContext.getInstance("TLS");
    sslContext.init(new KeyManager[] {keyManager}, new TrustManager[] {trustManager}, null);

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpsUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setSslContext(sslContext, trustManager)
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));

      // verify
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{999.00}");
    }
  }

  @Test
  void gzipResponse() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setHeaders(() -> Collections.singletonMap("grpc-accept-encoding", "gzip"))
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));

      // verify
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{999.00}");
    }
  }

  @Test
  void description() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setPollingInterval(1, TimeUnit.SECONDS)
            .setServiceName(SERVICE_NAME)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      assertThat(sampler.getDescription())
          .startsWith("JaegerRemoteSampler{sampler=ParentBased{root:TraceIdRatioBased{0.001000}")
          .contains("endpoint=" + server.httpUri(), "pollingIntervalMs=1000");

      // wait until the sampling strategy is retrieved before exiting test method
      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));
    }
  }

  @Test
  void initialSampler() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint("http://example.com")
            .setServiceName(SERVICE_NAME)
            .setInitialSampler(Sampler.alwaysOn())
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      assertThat(sampler.getDescription())
          .startsWith("JaegerRemoteSampler{sampler=AlwaysOnSampler");
    }
  }

  @Test
  void pollingInterval() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(1, TimeUnit.MILLISECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      // wait until the sampling strategy is retrieved before exiting test method
      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));
    }
  }

  @Test
  void pollingInterval_duration() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(Duration.ofMillis(1))
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      // wait until the sampling strategy is retrieved before exiting test method
      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));
    }
  }

  @Test
  void emptyResponse() {
    Sampling.SamplingStrategyResponse response =
        Sampling.SamplingStrategyResponse.newBuilder().build();
    responses.add(response);

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            // Make sure only polls once.
            .setPollingInterval(500, TimeUnit.SECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      // Empty response results in an unmarshaling exception which is handled by logging a warning
      await().untilAsserted(() -> logs.assertContains("Failed to unmarshal strategy response"));
    }
  }

  @Test
  void perOperationSampling() {
    Sampling.SamplingStrategyResponse response =
        Sampling.SamplingStrategyResponse.newBuilder()
            .setOperationSampling(
                Sampling.PerOperationSamplingStrategies.newBuilder()
                    .setDefaultSamplingProbability(0.55)
                    .setDefaultLowerBoundTracesPerSecond(100)
                    .setDefaultUpperBoundTracesPerSecond(200)
                    .addPerOperationStrategies(
                        Sampling.OperationSamplingStrategy.newBuilder()
                            .setOperation("foo")
                            .setProbabilisticSampling(
                                Sampling.ProbabilisticSamplingStrategy.newBuilder()
                                    .setSamplingRate(0.90)
                                    .build())
                            .build())
                    .addPerOperationStrategies(
                        Sampling.OperationSamplingStrategy.newBuilder()
                            .setOperation("bar")
                            .setProbabilisticSampling(
                                Sampling.ProbabilisticSamplingStrategy.newBuilder()
                                    .setSamplingRate(0.7)
                                    .build())
                            .build())
                    .build())
            .setRateLimitingSampling(
                RateLimitingSamplingStrategy.newBuilder().setMaxTracesPerSecond(RATE).build())
            .build();
    responses.add(response);

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            // Make sure only polls once.
            .setPollingInterval(500, TimeUnit.SECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await()
          .untilAsserted(() -> {
            assertThat(sampler.getDescription())
                .startsWith(
                    "JaegerRemoteSampler{sampler=ParentBased{root:PerOperationSampler{default=TraceIdRatioBased{0.550000}, perOperation={foo=TraceIdRatioBased{0.900000}, bar=TraceIdRatioBased{0.700000}}}");
            assertThat(sampler.getDescription()).contains("bar");
          });
    }
  }

  @Test
  void perOperationSampling_zeroRateLimiting() {
    // maxTracesPerSecond=0 is omitted on the wire, so the rate limiting message has length 0.
    Sampling.SamplingStrategyResponse response =
        Sampling.SamplingStrategyResponse.newBuilder()
            .setStrategyType(SamplingStrategyType.RATE_LIMITING)
            .setRateLimitingSampling(
                RateLimitingSamplingStrategy.newBuilder().setMaxTracesPerSecond(0).build())
            .setOperationSampling(
                Sampling.PerOperationSamplingStrategies.newBuilder()
                    .setDefaultSamplingProbability(0.55)
                    .addPerOperationStrategies(
                        Sampling.OperationSamplingStrategy.newBuilder()
                            .setOperation("foo")
                            .setProbabilisticSampling(
                                Sampling.ProbabilisticSamplingStrategy.newBuilder()
                                    .setSamplingRate(0.90)
                                    .build())
                            .build())
                    .build())
            .build();
    responses.add(response);

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            // Make sure only polls once.
            .setPollingInterval(500, TimeUnit.SECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      await()
          .untilAsserted(() ->
              assertThat(sampler.getDescription())
                  .startsWith(
                      "JaegerRemoteSampler{sampler=ParentBased{root:PerOperationSampler{default=TraceIdRatioBased{0.550000}, perOperation={foo=TraceIdRatioBased{0.900000}}}"));
    }
  }

  @Test
  void unchangedStrategy_keepsSampler() {
    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(50, TimeUnit.MILLISECONDS)
            .build()) {
      await().untilAsserted(samplerIsType(sampler, RateLimitingSampler.class));
      Sampler initial = sampler.getSampler();

      // Further polls return the same strategy, so the stateful sampler must be retained.
      int polls = requestCount.get();
      await().untilAsserted(() -> assertThat(requestCount.get()).isGreaterThan(polls + 2));
      assertThat(sampler.getSampler()).isSameAs(initial);

      // A new rate within the same strategy keeps the sampler and changes its configuration.
      defaultRate.set(5);
      await()
          .untilAsserted(
              () -> assertThat(sampler.getDescription()).contains("RateLimitingSampler{5.00}"));
      assertThat(sampler.getSampler()).isSameAs(initial);
    }
  }

  @Test
  void invalidStrategy_keepsRateLimiterForNextUpdate() throws Exception {
    GrpcSender sender = mock(GrpcSender.class);
    when(sender.shutdown()).thenReturn(CompletableResultCode.ofSuccess());
    CompletableFuture<Consumer<GrpcResponse>> responseCallback = new CompletableFuture<>();
    doAnswer(
            invocation -> {
              responseCallback.complete(invocation.getArgument(1));
              return null;
            })
        .when(sender)
        .send(any(), any(), any());
    Sampling.SamplingStrategyResponse.Builder rateStrategy =
        Sampling.SamplingStrategyResponse.newBuilder()
            .setStrategyType(SamplingStrategyType.RATE_LIMITING);

    try (JaegerRemoteSampler sampler =
        new JaegerRemoteSampler(
            sender, server.httpUri(), SERVICE_NAME, 60_000, Sampler.alwaysOff())) {
      Consumer<GrpcResponse> onResponse = responseCallback.get(5, TimeUnit.SECONDS);
      onResponse.accept(
          grpcResponse(
              rateStrategy
                  .setRateLimitingSampling(
                      RateLimitingSamplingStrategy.newBuilder().setMaxTracesPerSecond(RATE))
                  .build()));
      Sampler initial = sampler.getSampler();
      GrpcResponse invalidResponse =
          grpcResponse(
              Sampling.SamplingStrategyResponse.newBuilder()
                  .setStrategyType(SamplingStrategyType.PROBABILISTIC)
                  .setProbabilisticSampling(
                      Sampling.ProbabilisticSamplingStrategy.newBuilder().setSamplingRate(2.0))
                  .build());

      assertThatThrownBy(() -> onResponse.accept(invalidResponse))
          .isInstanceOf(IllegalArgumentException.class);
      assertThat(sampler.getSampler()).isSameAs(initial);

      onResponse.accept(
          grpcResponse(
              rateStrategy
                  .setRateLimitingSampling(
                      RateLimitingSamplingStrategy.newBuilder().setMaxTracesPerSecond(5))
                  .build()));
      assertThat(sampler.getSampler()).isSameAs(initial);
      assertThat(sampler.getDescription()).contains("RateLimitingSampler{5.00}");
    }
  }

  private static GrpcResponse grpcResponse(Sampling.SamplingStrategyResponse strategy) {
    GrpcResponse response = mock(GrpcResponse.class);
    when(response.getStatusCode()).thenReturn(GrpcStatusCode.OK);
    when(response.getResponseMessage()).thenReturn(strategy.toByteArray());
    return response;
  }

  @Test
  void internal_error_server_response() {
    addGrpcError(GrpcStatusCode.INTERNAL, "internal error");

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(50, TimeUnit.MILLISECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      assertThat(sampler.getDescription())
          .startsWith("JaegerRemoteSampler{sampler=ParentBased{root:TraceIdRatioBased{0.001000}");

      await()
          .untilAsserted(() -> {
            LoggingEvent log =
                logs.assertContains(" Server responded with gRPC status code INTERNAL");
            assertThat(log.getLevel()).isEqualTo(Level.WARN);
          });
    }
  }

  @Test
  void unavailable_error_server_response() {
    addGrpcError(GrpcStatusCode.UNAVAILABLE, "クマ🐻 resource exhausted");

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(50, TimeUnit.MILLISECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      assertThat(sampler.getDescription())
          .startsWith("JaegerRemoteSampler{sampler=ParentBased{root:TraceIdRatioBased{0.001000}");

      await()
          .untilAsserted(() -> {
            LoggingEvent log = logs.assertContains("Server is UNAVAILABLE");
            assertThat(log.getLevel()).isEqualTo(Level.ERROR);
          });
    }
  }

  @Test
  void unimplemented_error_server_response() {
    addGrpcError(GrpcStatusCode.UNIMPLEMENTED, null);

    try (JaegerRemoteSampler sampler =
        JaegerRemoteSampler.builder()
            .setEndpoint(server.httpUri().toString())
            .setServiceName(SERVICE_NAME)
            .setPollingInterval(50, TimeUnit.MILLISECONDS)
            .build()) {
      assertThat(sampler).extracting("grpcSender").isInstanceOf(OkHttpGrpcSender.class);

      assertThat(sampler.getDescription())
          .startsWith("JaegerRemoteSampler{sampler=ParentBased{root:TraceIdRatioBased{0.001000}");

      await()
          .untilAsserted(() -> {
            LoggingEvent log = logs.assertContains("Server responded with UNIMPLEMENTED.");
            assertThat(log.getLevel()).isEqualTo(Level.ERROR);
          });
    }
  }

  @Test
  void builder_ValidConfig() {
    assertThatCode(() -> JaegerRemoteSampler.builder().setEndpoint("http://localhost:4317"))
        .doesNotThrowAnyException();
    assertThatCode(() -> JaegerRemoteSampler.builder().setEndpoint("http://localhost"))
        .doesNotThrowAnyException();
    assertThatCode(() -> JaegerRemoteSampler.builder().setEndpoint("https://localhost"))
        .doesNotThrowAnyException();
    assertThatCode(() -> JaegerRemoteSampler.builder().setEndpoint("http://foo:bar@localhost"))
        .doesNotThrowAnyException();

    assertThatCode(() ->
            JaegerRemoteSampler.builder()
                .setTrustedCertificates(Files.readAllBytes(certificate.certificateFile().toPath())))
        .doesNotThrowAnyException();

    assertThatCode(() ->
            JaegerRemoteSampler.builder()
                .setClientTls(
                    Files.readAllBytes(clientCertificate.privateKeyFile().toPath()),
                    Files.readAllBytes(clientCertificate.certificateFile().toPath())))
        .doesNotThrowAnyException();
  }

  @Test
  void invalidArguments() {
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setServiceName(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("serviceName");

    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setEndpoint(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("endpoint");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setEndpoint("😺://localhost"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Invalid endpoint, must be a URL: 😺://localhost");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setEndpoint("localhost"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Invalid endpoint, must start with http:// or https://: localhost");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setEndpoint("gopher://localhost"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("Invalid endpoint, must start with http:// or https://: gopher://localhost");

    assertThatThrownBy(
            () -> JaegerRemoteSampler.builder().setPollingInterval(-1, TimeUnit.MILLISECONDS))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("polling interval must be positive");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setPollingInterval(1, null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("unit");
    assertThatThrownBy(
            () -> JaegerRemoteSampler.builder().setPollingInterval(Duration.ofMillis(-1)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("polling interval must be positive");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setPollingInterval(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("interval");

    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setTrustedCertificates(null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("trustedCertificatesPem");

    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setClientTls(null, new byte[] {}))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("privateKeyPem");
    assertThatThrownBy(() -> JaegerRemoteSampler.builder().setClientTls(new byte[] {}, null))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("certificatePem");
  }

  static ThrowingRunnable samplerIsType(
      JaegerRemoteSampler sampler, Class<? extends Sampler> expected) {
    return () -> {
      assertThat(sampler.getSampler().getClass().getName())
          .isEqualTo("io.opentelemetry.sdk.trace.samplers.ParentBasedSampler");

      assertThat(sampler.getSampler()).extracting("root").isInstanceOf(expected);
    };
  }
}
