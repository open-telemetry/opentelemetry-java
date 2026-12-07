/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.opentelemetry.api.config.DeclarativeConfigProperties;
import io.opentelemetry.api.incubator.config.ConfigProvider;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.sdk.autoconfigure.spi.internal.ExtendedDeclarativeConfigProperties;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IncubatingUtilTest {

  @Test
  void extendConfigProperties() {
    ConfigProvider configProvider = mock(ConfigProvider.class);
    ComponentLoader componentLoader = ComponentLoader.forClassLoader(getClass().getClassLoader());
    Map<String, Object> props = new HashMap<>();
    props.put("str", "val");
    props.put("bool", true);
    props.put("int", 42);
    props.put("long", 123L);
    props.put("double", 3.14);
    props.put("list", Arrays.asList("a", "b"));
    props.put("nested", Collections.singletonMap("inner", "nested_val"));
    props.put("nested_list", Collections.singletonList(Collections.singletonMap("entry", "value")));

    ExtendedDeclarativeConfigProperties extended =
        (ExtendedDeclarativeConfigProperties)
            IncubatingUtil.extendConfigProperties(
                YamlDeclarativeConfigProperties.create(props, componentLoader), configProvider);

    assertThat(extended.getConfigProvider()).isSameAs(configProvider);
    assertThat(extended.getString("str")).isEqualTo("val");
    assertThat(extended.getBoolean("bool")).isTrue();
    assertThat(extended.getInt("int")).isEqualTo(42);
    assertThat(extended.getLong("long")).isEqualTo(123L);
    assertThat(extended.getDouble("double")).isEqualTo(3.14);
    assertThat(extended.isString("str")).isTrue();
    assertThat(extended.isBoolean("bool")).isTrue();
    assertThat(extended.isInt("int")).isTrue();
    assertThat(extended.isLong("long")).isTrue();
    assertThat(extended.isDouble("double")).isTrue();
    assertThat(extended.getScalarList("list", String.class)).containsExactly("a", "b");
    assertThat(extended.getStructured("nested").getString("inner")).isEqualTo("nested_val");
    assertThat(extended.getStructuredList("nested_list")).hasSize(1);
    assertThat(extended.getPropertyKeys())
        .containsExactlyInAnyOrder(
            "str", "bool", "int", "long", "double", "list", "nested", "nested_list");
    assertThat(extended.getComponentLoader()).isSameAs(componentLoader);
  }

  @Test
  void extendConfigProperties_withoutConfigProvider() {
    ExtendedDeclarativeConfigProperties extended =
        (ExtendedDeclarativeConfigProperties)
            IncubatingUtil.extendConfigProperties(DeclarativeConfigProperties.empty(), null);

    assertThat(extended.getConfigProvider().getInstrumentationConfig())
        .isEqualTo(DeclarativeConfigProperties.empty());
  }
}
