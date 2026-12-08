/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.exporter.otlp.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.common.export.ProxyOptions;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OtlpDeclarativeConfigUtilTest {

  private static DeclarativeConfigProperties proxyConfig(
      @Nullable String url, @Nullable String username, @Nullable String password) {
    DeclarativeConfigProperties proxy = mock(DeclarativeConfigProperties.class);
    when(proxy.getString("url")).thenReturn(url);
    when(proxy.getString("username")).thenReturn(username);
    when(proxy.getString("password")).thenReturn(password);
    return proxy;
  }

  @Test
  void toProxyOptions_absent_ignoresAmbientProxy() {
    ProxyOptions options = OtlpDeclarativeConfigUtil.toProxyOptions(null);

    assertThat(options.getProxySelector().select(URI.create("https://otlp.example.com")))
        .containsExactly(Proxy.NO_PROXY);
  }

  @Test
  void toProxyOptions_httpUrl() {
    ProxyOptions options =
        OtlpDeclarativeConfigUtil.toProxyOptions(
            proxyConfig("http://proxy.example.com:3128", null, null));

    assertThat(options.getProxySelector().select(URI.create("https://otlp.example.com")))
        .containsExactly(
            new Proxy(
                Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example.com", 3128)));
    assertThat(options.getUsername()).isNull();
    assertThat(options.getPassword()).isNull();
  }

  @Test
  void toProxyOptions_defaultPort() {
    ProxyOptions options =
        OtlpDeclarativeConfigUtil.toProxyOptions(
            proxyConfig("http://proxy.example.com", null, null));

    assertThat(options.getProxySelector().select(URI.create("https://otlp.example.com")))
        .containsExactly(
            new Proxy(
                Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example.com", 80)));
  }

  @Test
  void toProxyOptions_credentials() {
    ProxyOptions options =
        OtlpDeclarativeConfigUtil.toProxyOptions(
            proxyConfig("http://proxy.example.com:3128", "user", "pass:word"));

    assertThat(options.getUsername()).isEqualTo("user");
    assertThat(options.getPassword()).isEqualTo("pass:word");
  }

  @Test
  void toProxyOptions_httpsUnsupported() {
    assertThatThrownBy(() ->
            OtlpDeclarativeConfigUtil.toProxyOptions(
                proxyConfig("https://proxy.example.com:3128", null, null)))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage(
            "proxy/development.url with https scheme is not supported; use an http proxy URL");
  }

  @ParameterizedTest
  @ValueSource(strings = {"socks5://proxy.example.com:1080", "ftp://proxy.example.com"})
  void toProxyOptions_otherSchemeRejected(String url) {
    assertThatThrownBy(() -> OtlpDeclarativeConfigUtil.toProxyOptions(proxyConfig(url, null, null)))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage("proxy/development.url scheme must be http: " + URI.create(url).getScheme());
  }

  @Test
  void toProxyOptions_missingUrl() {
    assertThatThrownBy(
            () -> OtlpDeclarativeConfigUtil.toProxyOptions(proxyConfig(null, null, null)))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage("proxy/development.url is required");
  }

  @Test
  void toProxyOptions_userinfoRejected() {
    assertThatThrownBy(() ->
            OtlpDeclarativeConfigUtil.toProxyOptions(
                proxyConfig("http://user:pass@proxy.example.com:3128", null, null)))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage(
            "proxy/development.url must not include userinfo; set username and password instead");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void toProxyOptions_partialCredentialsRejected(boolean usernameOnly) {
    assertThatThrownBy(() ->
            OtlpDeclarativeConfigUtil.toProxyOptions(
                proxyConfig(
                    "http://proxy.example.com:3128",
                    usernameOnly ? "user" : null,
                    usernameOnly ? null : "pass")))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage(
            "proxy/development.username and proxy/development.password must be set together");
  }

  @Test
  void incubatorIsAbsentFromDefaultClasspath() {
    assertThatThrownBy(() -> Class.forName("io.opentelemetry.api.incubator.config.ConfigProvider"))
        .isInstanceOf(ClassNotFoundException.class);
  }

  @Test
  void configureOtlpExporterBuilder_withoutIncubator_setsNoopMeterProvider() {
    DeclarativeConfigProperties config = DeclarativeConfigProperties.empty();
    AtomicReference<ComponentLoader> componentLoaderRef = new AtomicReference<>();
    AtomicBoolean noopMeterProviderSet = new AtomicBoolean(false);
    AtomicBoolean internalTelemetryVersionSet = new AtomicBoolean(false);

    OtlpDeclarativeConfigUtil.configureOtlpExporterBuilder(
        "spans",
        config,
        componentLoaderRef::set,
        endpoint -> {},
        (k, v) -> {},
        compression -> {},
        timeout -> {},
        certs -> {},
        (key, cert) -> {},
        retry -> {},
        memoryMode -> {},
        maxReqSize -> {},
        proxy -> {},
        true,
        version -> internalTelemetryVersionSet.set(true),
        () -> noopMeterProviderSet.set(true));

    assertThat(componentLoaderRef.get()).isSameAs(config.getComponentLoader());
    assertThat(noopMeterProviderSet.get()).isTrue();
    assertThat(internalTelemetryVersionSet.get()).isFalse();
  }
}
