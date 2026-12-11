/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.common.export;

import java.io.OutputStream;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import javax.annotation.concurrent.Immutable;
import javax.net.ssl.SSLContext;
import javax.net.ssl.X509TrustManager;

/**
 * Configuration for {@link HttpSender} implementations, provided via {@link
 * HttpSenderProvider#createSender(HttpSenderConfig)}.
 *
 * @since 1.59.0
 */
@Immutable
public interface HttpSenderConfig {

  /** The fully qualified endpoint to send to, including scheme and path. */
  URI getEndpoint();

  /** The payload content type to set as the {@code Content-Type} header. */
  String getContentType();

  /**
   * The compressor, or {@code null} if no compression is used. If present, {@link
   * Compressor#compress(OutputStream)} must be applied to {@link
   * MessageWriter#writeMessage(OutputStream)} when {@link HttpSender#send(MessageWriter, Consumer,
   * Consumer)} is called and {@link Compressor#getEncoding()} must be set as the {@code
   * Content-Encoding} header.
   */
  @Nullable
  Compressor getCompressor();

  /**
   * The max duration allowed to send a request, including resolving DNS, connecting, writing the
   * request, reading the response, and any retries via {@link #getRetryPolicy()}.
   */
  Duration getTimeout();

  /** The max duration allowed to connect to a target host. */
  Duration getConnectTimeout();

  /**
   * Additional headers that must be appended to every request. The resulting {@link Supplier} must
   * be invoked for each request.
   */
  Supplier<Map<String, List<String>>> getHeadersSupplier();

  /** The proxy options, or {@code null} if no proxy is used. */
  @Nullable
  ProxyOptions getProxyOptions();

  /** The retry policy, or {@code null} if retry is disabled. */
  @Nullable
  RetryPolicy getRetryPolicy();

  /**
   * The SSL context to use, or {@code null} if the system default is used. If non-null, {@link
   * #getTrustManager()} will also be non-null.
   */
  @Nullable
  SSLContext getSslContext();

  /**
   * The trust manager to use, or {@code null} if the system default is used. If non-null, {@link
   * #getSslContext()} will also be non-null.
   */
  @Nullable
  X509TrustManager getTrustManager();

  /**
   * The executor service used to execute any asynchronous processing, or {@code null} if the sender
   * default executor service should be used.
   */
  @Nullable
  ExecutorService getExecutorService();

  /**
   * The maximum number of bytes to read from a response body. Defaults to 4 MiB.
   *
   * <p>Warning: setting a high or unbounded limit allows a malicious or misconfigured server to
   * cause unbounded heap allocation, potentially leading to out-of-memory errors.
   *
   * @since 1.61.0
   */
  default long getMaxResponseBodySize() {
    return 4 * 1024L * 1024L;
  }

  /**
   * The TLS protocol versions to enable when connecting to an HTTPS endpoint, or {@code null} to
   * defer to the sender implementation's default.
   *
   * <p>Protocol names follow the JSSE convention: {@code "TLSv1"}, {@code "TLSv1.1"}, {@code
   * "TLSv1.2"}, {@code "TLSv1.3"}. When set, only the listed versions will be enabled.
   *
   * <p>Note: enabling legacy protocol versions (TLSv1, TLSv1.1) also requires removing them from
   * the JVM's {@code jdk.tls.disabledAlgorithms} security property.
   *
   * @since 1.66.0
   */
  @Nullable
  default List<String> getEnabledProtocols() {
    return null;
  }

  /**
   * The TLS named groups (a.k.a. TLS supported groups) to enable for key exchange when connecting
   * to an HTTPS endpoint, or {@code null} to defer to the sender implementation's default.
   *
   * <p>Names follow the JSSE convention and the IANA "TLS Supported Groups" registry, e.g. {@code
   * "x25519"}, {@code "secp256r1"}, {@code "X25519MLKEM768"}. When set, only the listed groups will
   * be offered during the TLS handshake.
   *
   * <p>This value is applied via {@code javax.net.ssl.SSLParameters#setNamedGroups(String[])},
   * which requires JDK 20+. Senders supporting this option must fail if the configured groups
   * cannot be retained, rather than falling back to default groups.
   *
   * <p>The JDK HTTP sender requires the fix for <a
   * href="https://bugs.openjdk.org/browse/JDK-8367112">JDK-8367112</a> (JDK 26+, 25.0.6+, or
   * 21.0.14+). Without this fix, {@code java.net.http.HttpClient} discards configured named groups
   * and sender construction fails. Use the OkHttp sender on affected JDKs.
   */
  @Nullable
  default List<String> getEnabledTlsNamedGroups() {
    return null;
  }
}
