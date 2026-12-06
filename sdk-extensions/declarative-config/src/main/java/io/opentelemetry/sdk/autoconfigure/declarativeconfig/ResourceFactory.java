/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.EnvironmentResource.ATTRIBUTE_PROPERTY;
import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.EnvironmentResource.createEnvironmentResource;

import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.AttributeNameValueModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.IncludeExcludeModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.ResourceModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalResourceDetectionModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalResourceDetectorModel;
import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ResourceModelAccessor;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.resources.internal.SdkResourceProvider;
import io.opentelemetry.sdk.resources.internal.SdkResourceProviderBuilder;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

final class ResourceFactory implements Factory<ResourceModel, SdkResourceProvider> {

  private static final ResourceFactory INSTANCE = new ResourceFactory();

  private ResourceFactory() {}

  static ResourceFactory getInstance() {
    return INSTANCE;
  }

  @Override
  public SdkResourceProvider create(ResourceModel model, DeclarativeConfigContext context) {
    Resource defaultResource = Resource.getDefault();
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder().addConstantResource(defaultResource, "default");

    ExperimentalResourceDetectionModel detectionModel = ResourceModelAccessor.getDetection(model);
    if (detectionModel != null) {
      IncludeExcludeModel attributesIncludeExcludeModel = detectionModel.getAttributes();
      Predicate<String> detectorAttributeFilter =
          attributesIncludeExcludeModel == null
              ? ResourceFactory::matchAll
              : IncludeExcludeFactory.getInstance().create(attributesIncludeExcludeModel, context);

      List<ExperimentalResourceDetectorModel> detectorModels = detectionModel.getDetectors();
      if (detectorModels != null) {
        for (ExperimentalResourceDetectorModel detectorModel : detectorModels) {
          ResourceAndName detected =
              ResourceDetectorFactory.getInstance().create(detectorModel, context);
          Resource detectorResource = detected.getResource();
          if (attributesIncludeExcludeModel != null) {
            detectorResource =
                detectorResource.toBuilder()
                    .removeIf(attributeKey -> !detectorAttributeFilter.test(attributeKey.getKey()))
                    .build();
          }
          builder.addConstantResource(detectorResource, detected.getName());
        }
      }
    }

    String attributeList = model.getAttributesList();
    if (attributeList != null) {
      builder.addConstantResource(
          createEnvironmentResource(
              DefaultConfigProperties.createFromMap(
                  Collections.singletonMap(ATTRIBUTE_PROPERTY, attributeList))),
          "attributes_list");
    }

    List<AttributeNameValueModel> attributeNameValueModel = model.getAttributes();
    if (attributeNameValueModel != null) {
      builder.addConstantResource(
          Resource.create(
              AttributeListFactory.getInstance().create(attributeNameValueModel, context)),
          "attributes");
    }

    String targetSchemaUrl =
        model.getSchemaUrl() != null ? model.getSchemaUrl() : defaultResource.getSchemaUrl();
    if (targetSchemaUrl != null) {
      builder.setResourceCustomizer(resource ->
          targetSchemaUrl.equals(resource.getSchemaUrl())
              ? resource
              : resource.toBuilder().setSchemaUrl(targetSchemaUrl).build());
    }

    return builder.build();
  }

  private static boolean matchAll(String attributeKey) {
    return true;
  }
}
