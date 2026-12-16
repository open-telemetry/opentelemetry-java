/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.EnvironmentResource.ATTRIBUTE_PROPERTY;
import static io.opentelemetry.sdk.autoconfigure.declarativeconfig.EnvironmentResource.createEnvironmentResource;

import io.opentelemetry.api.common.Attributes;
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
    SdkResourceProviderBuilder builder =
        SdkResourceProvider.builder().addConstantResource(Resource.getDefault(), "default");

    ExperimentalResourceDetectionModel detectionModel = ResourceModelAccessor.getDetection(model);
    if (detectionModel != null) {
      IncludeExcludeModel attributesIncludeExcludeModel = detectionModel.getAttributes();
      Predicate<String> detectorAttributeFilter =
          attributesIncludeExcludeModel == null
              ? key -> true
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
                    .removeIf(key -> !detectorAttributeFilter.test(key.getKey()))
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

    String schemaUrl = model.getSchemaUrl();
    if (schemaUrl != null) {
      Resource schemaResource = Resource.create(Attributes.empty(), schemaUrl);
      // A schema conflict clears the URL. Merging twice guarantees the configured value.
      builder
          .addConstantResource(schemaResource, "schema_url")
          .addConstantResource(schemaResource, "schema_url");
    }
    return builder.build();
  }
}
