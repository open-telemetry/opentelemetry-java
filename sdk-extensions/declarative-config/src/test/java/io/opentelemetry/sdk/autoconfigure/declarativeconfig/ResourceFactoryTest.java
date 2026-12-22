/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.testing.assertj.OpenTelemetryAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.config.DeclarativeConfigException;
import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.internal.testing.slf4j.SuppressLogger;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.AttributeNameValueModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.IncludeExcludeModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ResourceModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalResourceDetectionModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalResourceDetectorModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ResourceModelAccessor;
import io.opentelemetry.sdk.autoconfigure.spi.declarativeconfig.ComponentProvider;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.ResourceBuilder;
import io.opentelemetry.sdk.resources.internal.Entity;
import io.opentelemetry.sdk.resources.internal.EntityUtil;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ResourceFactoryTest {

  private final DeclarativeConfigContext context =
      new DeclarativeConfigContext(ComponentLoader.forClassLoader(getClass().getClassLoader()));

  @ParameterizedTest
  @MethodSource("createArgs")
  void create(ResourceModel model, Resource expectedResource) {
    assertThat(ResourceFactory.getInstance().create(model, context).getResource())
        .isEqualTo(expectedResource);
  }

  @Test
  void create_preservesNamedContributions() {
    ResourceModel model =
        ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setDetectors(
                        Arrays.asList(
                            new ExperimentalResourceDetectorModel()
                                .setAdditionalProperty("order_first", null),
                            new ExperimentalResourceDetectorModel()
                                .setAdditionalProperty("shape_color", null))))
            .setAttributesList("list.key=list.val")
            .setAttributes(
                Collections.singletonList(
                    new AttributeNameValueModel().setName("service.name").setValue("my-service")));

    SdkResourceProvider provider = ResourceFactory.getInstance().create(model, context);

    assertThat(provider.toString())
        .contains(
            "ConstantResourceDetector{name=default",
            "ConstantResourceDetector{name=order_first",
            "ConstantResourceDetector{name=shape_color",
            "ConstantResourceDetector{name=attributes_list",
            "ConstantResourceDetector{name=attributes");
    assertThat(provider.getResource())
        .isEqualTo(
            Resource.getDefault().toBuilder()
                .put("order", "first")
                .put("color", "red")
                .put("shape", "square")
                .put("list.key", "list.val")
                .put("service.name", "my-service")
                .build());
  }

  @Test
  void create_schemaUrlOverride() {
    ResourceModel model =
        ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setDetectors(
                        Collections.singletonList(
                            new ExperimentalResourceDetectorModel()
                                .setAdditionalProperty("order_first", null))))
            .setAttributes(
                Collections.singletonList(
                    new AttributeNameValueModel().setName("service.name").setValue("my-service")))
            .setSchemaUrl("http://foo");

    SdkResourceProvider provider = ResourceFactory.getInstance().create(model, context);

    assertThat(provider.toString())
        .contains(
            "ConstantResourceDetector{name=default",
            "ConstantResourceDetector{name=order_first",
            "ConstantResourceDetector{name=attributes",
            "ConstantResourceDetector{name=schema_url");
    assertThat(provider.getResource())
        .isEqualTo(
            Resource.getDefault().toBuilder()
                .put("order", "first")
                .put("service.name", "my-service")
                .setSchemaUrl("http://foo")
                .build());
  }

  private static Stream<Arguments> createArgs() {
    return Stream.of(
        Arguments.argumentSet(
            "with attributes",
            new ResourceModel()
                .setAttributes(
                    Arrays.asList(
                        new AttributeNameValueModel()
                            .setName("service.name")
                            .setValue("my-service"),
                        new AttributeNameValueModel().setName("key").setValue("val"),
                        new AttributeNameValueModel().setName("shape").setValue("circle"))),
            Resource.getDefault().toBuilder()
                .put("shape", "circle")
                .put("service.name", "my-service")
                .put("key", "val")
                .build()),
        Arguments.argumentSet(
            "with schema url",
            new ResourceModel().setSchemaUrl("http://foo"),
            Resource.getDefault().toBuilder().setSchemaUrl("http://foo").build()),
        Arguments.argumentSet(
            "with attributes list",
            new ResourceModel().setAttributesList("key1=val1,key2=val2"),
            Resource.getDefault().toBuilder().put("key1", "val1").put("key2", "val2").build()));
  }

  @ParameterizedTest
  @MethodSource("createWithDetectorsArgs")
  void createWithDetectors(
      @Nullable List<String> included, @Nullable List<String> excluded, Resource expectedResource) {
    ResourceModel resourceModel =
        ResourceModelAccessor.setDetection(
            new ResourceModel(),
            new ExperimentalResourceDetectionModel()
                .setDetectors(
                    Arrays.asList(
                        new ExperimentalResourceDetectorModel()
                            .setAdditionalProperty("order_first", null),
                        new ExperimentalResourceDetectorModel()
                            .setAdditionalProperty("order_second", null),
                        new ExperimentalResourceDetectorModel()
                            .setAdditionalProperty("shape_color", null)))
                .setAttributes(
                    new IncludeExcludeModel().setIncluded(included).setExcluded(excluded)));
    Resource resource = ResourceFactory.getInstance().create(resourceModel, context).getResource();
    assertThat(resource).isEqualTo(expectedResource);
  }

  private static Stream<Arguments> createWithDetectorsArgs() {
    return Stream.of(
        Arguments.argumentSet(
            "no filters",
            null,
            null,
            Resource.getDefault().toBuilder()
                .put("color", "red")
                .put("shape", "square")
                .put("order", "second")
                .build()),
        Arguments.argumentSet(
            "include color",
            Collections.singletonList("color"),
            null,
            Resource.getDefault().toBuilder().put("color", "red").build()),
        Arguments.argumentSet(
            "include color shape",
            Arrays.asList("color", "shape"),
            null,
            Resource.getDefault().toBuilder().put("color", "red").put("shape", "square").build()),
        Arguments.argumentSet(
            "exclude color",
            null,
            Collections.singletonList("color"),
            Resource.getDefault().toBuilder()
                .put("shape", "square")
                .put("order", "second")
                .build()),
        Arguments.argumentSet(
            "exclude color shape",
            null,
            Arrays.asList("color", "shape"),
            Resource.getDefault().toBuilder().put("order", "second").build()),
        Arguments.argumentSet(
            "include and exclude same",
            Collections.singletonList("color"),
            Collections.singletonList("color"),
            Resource.getDefault().toBuilder().build()),
        Arguments.argumentSet(
            "include color shape exclude color",
            Arrays.asList("color", "shape"),
            Collections.singletonList("color"),
            Resource.getDefault().toBuilder().put("shape", "square").build()),
        Arguments.argumentSet(
            "include c* glob",
            Collections.singletonList("c*"),
            null,
            Resource.getDefault().toBuilder().put("color", "red").build()),
        Arguments.argumentSet(
            "include c?lor glob",
            Collections.singletonList("c?lor"),
            null,
            Resource.getDefault().toBuilder().put("color", "red").build()),
        Arguments.argumentSet(
            "exclude c* glob",
            null,
            Collections.singletonList("c*"),
            Resource.getDefault().toBuilder()
                .put("shape", "square")
                .put("order", "second")
                .build()),
        Arguments.argumentSet(
            "exclude c?lor glob",
            null,
            Collections.singletonList("c?lor"),
            Resource.getDefault().toBuilder()
                .put("shape", "square")
                .put("order", "second")
                .build()),
        Arguments.argumentSet(
            "include *o* exclude order",
            Collections.singletonList("*o*"),
            Collections.singletonList("order"),
            Resource.getDefault().toBuilder().put("color", "red").build()),
        Arguments.argumentSet(
            "exclude order",
            null,
            Collections.singletonList("order"),
            Resource.getDefault().toBuilder().put("color", "red").put("shape", "square").build()));
  }

  @ParameterizedTest
  @MethodSource("entityFilteringCases")
  @SuppressLogger(ResourceBuilder.class)
  void entityFiltering(
      @Nullable List<String> included,
      @Nullable List<String> excluded,
      Attributes expectedId,
      Attributes expectedDescription) {
    Entity host =
        Entity.builder(
                "host",
                Attributes.builder().put("host.id", "H1").put("host.region", "west").build())
            .setDescription(
                Attributes.builder().put("host.name", "machine").put("host.type", "vm").build())
            .build();
    ResourceModel model = entityDetectorModel();
    ResourceModelAccessor.getDetection(model)
        .setAttributes(new IncludeExcludeModel().setIncluded(included).setExcluded(excluded));
    Resource resource =
        ResourceFactory.getInstance()
            .create(
                model,
                entityDetectorContext(EntityUtil.createResource(Collections.singletonList(host))))
            .getResource();

    if (!expectedId.equals(host.getId())) {
      assertThat(EntityUtil.getEntities(resource))
          .containsExactlyElementsOf(EntityUtil.getEntities(Resource.getDefault()));
    } else {
      assertThat(EntityUtil.getEntities(resource))
          .containsAll(EntityUtil.getEntities(Resource.getDefault()))
          .filteredOn(entity -> entity.getType().equals("host"))
          .singleElement()
          .satisfies(filtered -> {
            assertThat(filtered.getId()).isEqualTo(expectedId);
            assertThat(filtered.getDescription()).isEqualTo(expectedDescription);
          });
    }
    assertThat(resource.getAttributes())
        .isEqualTo(
            Resource.getDefault().getAttributes().toBuilder()
                .putAll(expectedId)
                .putAll(expectedDescription)
                .build());
  }

  @Test
  @SuppressLogger(ResourceBuilder.class)
  void entityFiltering_filtersBeforeMerging() {
    Entity hostA =
        Entity.builder("host", Attributes.of(AttributeKey.stringKey("host.id"), "A"))
            .setDescription(Attributes.of(AttributeKey.stringKey("host.old"), "old-val"))
            .build();
    Entity hostB =
        Entity.builder("host", Attributes.of(AttributeKey.stringKey("host.id"), "B"))
            .setDescription(Attributes.of(AttributeKey.stringKey("host.new"), "new-val"))
            .build();
    ResourceModel model =
        ResourceModelAccessor.setDetection(
            new ResourceModel(),
            new ExperimentalResourceDetectionModel()
                .setDetectors(
                    Arrays.asList(
                        new ExperimentalResourceDetectorModel()
                            .setAdditionalProperty("hostA", null),
                        new ExperimentalResourceDetectorModel()
                            .setAdditionalProperty("hostB", null)))
                .setAttributes(
                    new IncludeExcludeModel().setExcluded(Collections.singletonList("host.id"))));
    Map<String, Resource> detectors = new HashMap<>();
    detectors.put("hostA", EntityUtil.createResource(Collections.singletonList(hostA)));
    detectors.put("hostB", EntityUtil.createResource(Collections.singletonList(hostB)));

    SdkResourceProvider provider =
        ResourceFactory.getInstance().create(model, entityDetectorContext(detectors));
    Resource resource = provider.getResource();

    assertThat(provider.toString())
        .contains(
            "ConstantResourceDetector{name=default",
            "ConstantResourceDetector{name=hostA",
            "ConstantResourceDetector{name=hostB");
    assertThat(EntityUtil.getEntities(resource))
        .containsExactlyElementsOf(EntityUtil.getEntities(Resource.getDefault()));
    assertThat(resource.getAttribute(AttributeKey.stringKey("host.id"))).isNull();
    assertThat(resource.getAttribute(AttributeKey.stringKey("host.old"))).isEqualTo("old-val");
    assertThat(resource.getAttribute(AttributeKey.stringKey("host.new"))).isEqualTo("new-val");
  }

  static Stream<Arguments> entityFilteringCases() {
    return Stream.of(
        Arguments.argumentSet(
            "exclude description",
            null,
            Collections.singletonList("host.name"),
            Attributes.builder().put("host.id", "H1").put("host.region", "west").build(),
            Attributes.of(AttributeKey.stringKey("host.type"), "vm")),
        Arguments.argumentSet(
            "exclude one identifying attribute key",
            null,
            Collections.singletonList("host.id"),
            Attributes.of(AttributeKey.stringKey("host.region"), "west"),
            Attributes.builder().put("host.name", "machine").put("host.type", "vm").build()));
  }

  @ParameterizedTest
  @MethodSource("explicitEntityOverrideCases")
  @SuppressLogger(ResourceBuilder.class)
  void explicitAttributesOverrideEntities(boolean useAttributeList) {
    Entity service =
        Entity.builder("service", Attributes.of(AttributeKey.stringKey("service.name"), "detected"))
            .setDescription(Attributes.of(AttributeKey.stringKey("service.version"), "1.0"))
            .build();
    ResourceModel model = entityDetectorModel();
    if (useAttributeList) {
      model.setAttributesList("service.name=configured");
    } else {
      model.setAttributes(
          Collections.singletonList(
              new AttributeNameValueModel().setName("service.name").setValue("configured")));
    }
    Resource resource =
        ResourceFactory.getInstance()
            .create(
                model,
                entityDetectorContext(
                    EntityUtil.createResource(Collections.singletonList(service))))
            .getResource();
    assertThat(EntityUtil.getEntities(resource))
        .containsExactlyElementsOf(EntityUtil.getEntities(Resource.getDefault()));
    assertThat(resource)
        .isEqualTo(
            Resource.getDefault().toBuilder()
                .put("service.name", "configured")
                .put("service.version", "1.0")
                .build());
  }

  static Stream<Arguments> explicitEntityOverrideCases() {
    return Stream.of(
        Arguments.argumentSet("explicit attribute list", true),
        Arguments.argumentSet("explicit attributes", false));
  }

  private static ResourceModel entityDetectorModel() {
    return ResourceModelAccessor.setDetection(
        new ResourceModel(),
        new ExperimentalResourceDetectionModel()
            .setDetectors(
                Collections.singletonList(
                    new ExperimentalResourceDetectorModel()
                        .setAdditionalProperty("entity", null))));
  }

  private static DeclarativeConfigContext entityDetectorContext(Resource resource) {
    return entityDetectorContext(Collections.singletonMap("entity", resource));
  }

  private static DeclarativeConfigContext entityDetectorContext(Map<String, Resource> resources) {
    List<ComponentProvider> providers = new ArrayList<>(resources.size());
    for (Map.Entry<String, Resource> entry : resources.entrySet()) {
      ComponentProvider provider = mock(ComponentProvider.class);
      when(provider.getType()).thenAnswer(unused -> Resource.class);
      when(provider.getName()).thenReturn(entry.getKey());
      when(provider.create(any())).thenReturn(entry.getValue());
      providers.add(provider);
    }
    ComponentLoader loader = mock(ComponentLoader.class);
    when(loader.load(ComponentProvider.class)).thenReturn(providers);
    return new DeclarativeConfigContext(loader);
  }

  @ParameterizedTest
  @MethodSource("createInvalidDetectorsArgs")
  void createWithDetectors_Invalid(ResourceModel model, String expectedMessage) {
    assertThatThrownBy(() -> ResourceFactory.getInstance().create(model, context))
        .isInstanceOf(DeclarativeConfigException.class)
        .hasMessage(expectedMessage);
  }

  private static Stream<Arguments> createInvalidDetectorsArgs() {
    return Stream.of(
        Arguments.argumentSet(
            "unknown detector",
            ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setDetectors(
                        Collections.singletonList(
                            new ExperimentalResourceDetectorModel()
                                .setAdditionalProperty("foo", null)))),
            "No component provider detected for io.opentelemetry.sdk.resources.Resource with name \"foo\"."),
        Arguments.argumentSet(
            "detector multiple entries",
            ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setDetectors(
                        Collections.singletonList(
                            new ExperimentalResourceDetectorModel()
                                .setAdditionalProperty("foo", null)
                                .setAdditionalProperty("bar", null)))),
            "resource detector must have exactly one entry but has 2: [foo,bar]"),
        Arguments.argumentSet(
            "detector no entries",
            ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setDetectors(
                        Collections.singletonList(new ExperimentalResourceDetectorModel()))),
            "resource detector must have exactly one entry but has 0"),
        Arguments.argumentSet(
            "included empty list",
            ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setAttributes(
                        new IncludeExcludeModel()
                            .setIncluded(Collections.emptyList())
                            .setExcluded(null))),
            "included must not be empty"),
        Arguments.argumentSet(
            "excluded empty list",
            ResourceModelAccessor.setDetection(
                new ResourceModel(),
                new ExperimentalResourceDetectionModel()
                    .setAttributes(
                        new IncludeExcludeModel()
                            .setIncluded(null)
                            .setExcluded(Collections.emptyList()))),
            "excluded must not be empty"));
  }
}
