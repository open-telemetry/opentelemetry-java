/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import io.opentelemetry.sdk.resources.Resource;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@SuppressWarnings("deprecation")
class DeclarativeConfigContextIncubatingTest {

  private final ComponentLoader componentLoader =
      spy(ComponentLoader.forClassLoader(getClass().getClassLoader()));
  private final DeclarativeConfigContext context = new DeclarativeConfigContext(componentLoader);

  @Test
  void legacyComponentProviderLoaded() {
    Resource expectedResource = Resource.builder().put("source", "legacy").build();
    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider provider =
        legacyProvider("legacy-test", expectedResource);
    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThat(context.loadComponent(Resource.class, config("legacy-test")))
        .isSameAs(expectedResource);
    verify(provider).create(isA(LegacyYamlDeclarativeConfigProperties.class));
  }

  @Test
  void legacyComponentProviderConflictWhenModernProviderExists() {
    ComponentProvider modernProvider = mock(ComponentProvider.class);
    when(modernProvider.getType()).thenAnswer(unused -> Resource.class);
    when(modernProvider.getName()).thenReturn("duplicate-test");
    doReturn(Collections.singletonList(modernProvider))
        .when(componentLoader)
        .load(ComponentProvider.class);
    doReturn(Collections.singletonList(legacyProvider("duplicate-test", Resource.empty())))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThatThrownBy(() -> context.loadComponent(Resource.class, config("duplicate-test")))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("Component provider conflict. Multiple providers detected for");
  }

  @Test
  void legacyComponentProviderConflictWhenMultipleLegacyProvidersExist() {
    doReturn(
            Arrays.asList(
                legacyProvider("duplicate-legacy", Resource.empty()),
                legacyProvider("duplicate-legacy", Resource.empty())))
        .when(componentLoader)
        .load(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);

    assertThatThrownBy(() -> context.loadComponent(Resource.class, config("duplicate-legacy")))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessageContaining("Component provider conflict. Multiple providers detected for");
  }

  @Test
  void componentProviderReceivesConfigProvider() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    context.setConfigProvider(configProvider);
    ComponentProvider provider = mock(ComponentProvider.class);
    when(provider.getType()).thenAnswer(unused -> Resource.class);
    when(provider.getName()).thenReturn("extended-test");
    when(provider.create(isA(ExtendedDeclarativeConfigProperties.class)))
        .thenReturn(Resource.empty());
    doReturn(Collections.singletonList(provider))
        .when(componentLoader)
        .load(ComponentProvider.class);

    context.loadComponent(Resource.class, config("extended-test"));

    ArgumentCaptor<DeclarativeConfigProperties> captured =
        ArgumentCaptor.forClass(DeclarativeConfigProperties.class);
    verify(provider).create(captured.capture());
    assertThat(captured.getValue()).isInstanceOf(ExtendedDeclarativeConfigProperties.class);
    assertThat(((ExtendedDeclarativeConfigProperties) captured.getValue()).getConfigProvider())
        .isSameAs(configProvider);
  }

  private ConfigKeyValue config(String name) {
    return ConfigKeyValue.of(
        name, YamlDeclarativeConfigProperties.create(Collections.emptyMap(), componentLoader));
  }

  private static io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider legacyProvider(
      String name, Resource resource) {
    io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider provider =
        mock(io.opentelemetry.sdk.autoconfigure.spi.internal.ComponentProvider.class);
    when(provider.getType()).thenAnswer(unused -> Resource.class);
    when(provider.getName()).thenReturn(name);
    when(provider.create(isA(LegacyYamlDeclarativeConfigProperties.class))).thenReturn(resource);
    return provider;
  }
}
