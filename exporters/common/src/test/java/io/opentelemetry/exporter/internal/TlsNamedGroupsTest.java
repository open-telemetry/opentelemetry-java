/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.linecorp.armeria.testing.junit5.server.SelfSignedCertificateExtension;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@EnabledForJreRange(minVersion = 20)
class TlsNamedGroupsTest {

  @RegisterExtension
  static final SelfSignedCertificateExtension certificate = new SelfSignedCertificateExtension();

  private static final List<String> GROUPS = Collections.singletonList("secp256r1");

  @Test
  void socketFactory_rejectsDiscardedGroupsAndClosesSocket() throws Exception {
    SSLSocketFactory delegate = mock(SSLSocketFactory.class);
    SSLSocket socket = mock(SSLSocket.class);
    when(delegate.createSocket()).thenReturn(socket);
    when(socket.getSSLParameters()).thenReturn(new SSLParameters(), new SSLParameters());

    SSLSocketFactory factory = TlsUtil.namedGroupsSslSocketFactory(delegate, GROUPS);
    assertThatThrownBy(factory::createSocket)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("did not retain configured named groups");
    verify(socket).close();
  }

  @Test
  void socketFactory_rejectsEmptyGroups() throws Exception {
    assertThatThrownBy(() ->
            TlsUtil.namedGroupsSslSocketFactory(
                SSLContext.getDefault().getSocketFactory(), Collections.emptyList()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("enabledTlsNamedGroups must not be empty");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void socketFactory_enforcesNamedGroups(boolean matchingGroups) throws Exception {
    SSLContext serverContext = SSLContext.getInstance("TLS");
    serverContext.init(
        new KeyManager[] {
          TlsUtil.keyManager(
              certificate.privateKey().getEncoded(), certificate.certificate().getEncoded())
        },
        null,
        null);
    SSLContext clientContext = SSLContext.getInstance("TLS");
    clientContext.init(
        null,
        new TrustManager[] {TlsUtil.trustManager(certificate.certificate().getEncoded())},
        null);

    try (SSLServerSocket server =
        (SSLServerSocket)
            serverContext
                .getServerSocketFactory()
                .createServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      server.setSoTimeout(5000);
      SSLParameters params = server.getSSLParameters();
      params.setProtocols(new String[] {"TLSv1.3"});
      TlsUtil.applyNamedGroups(params, GROUPS);
      server.setSSLParameters(params);
      CompletableFuture<Void> serverHandshake = new CompletableFuture<>();
      Thread serverThread =
          new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) server.accept()) {
              socket.setSoTimeout(5000);
              socket.startHandshake();
              serverHandshake.complete(null);
            } catch (Exception e) {
              serverHandshake.completeExceptionally(e);
            }
          });
      serverThread.setDaemon(true);
      serverThread.start();

      SSLSocketFactory factory =
          TlsUtil.namedGroupsSslSocketFactory(
              clientContext.getSocketFactory(),
              matchingGroups ? GROUPS : Collections.singletonList("secp384r1"));
      try (SSLSocket socket =
          (SSLSocket)
              factory.createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
        socket.setSoTimeout(5000);
        socket.setEnabledProtocols(new String[] {"TLSv1.3"});
        if (matchingGroups) {
          socket.startHandshake();
          assertThat(serverHandshake.get(5, TimeUnit.SECONDS)).isNull();
        } else {
          assertThatThrownBy(socket::startHandshake).isInstanceOf(SSLException.class);
          assertThatThrownBy(() -> serverHandshake.get(5, TimeUnit.SECONDS))
              .hasRootCauseInstanceOf(SSLException.class);
        }
      }
    }
  }
}
