/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import io.opentelemetry.sdk.autoconfigure.declarativeconfig.model.internal.ExperimentalResourceDetectorModel;
import io.opentelemetry.sdk.resources.Resource;

final class ResourceDetectorFactory
    implements Factory<ExperimentalResourceDetectorModel, ResourceAndName> {
  private static final ResourceDetectorFactory INSTANCE = new ResourceDetectorFactory();

  private ResourceDetectorFactory() {}

  static ResourceDetectorFactory getInstance() {
    return INSTANCE;
  }

  @Override
  public ResourceAndName create(
      ExperimentalResourceDetectorModel model, DeclarativeConfigContext context) {
    ConfigKeyValue detectorKeyValue =
        FileConfigUtil.validateSingleKeyValue(context, model, "resource detector");
    return ResourceAndName.create(
        context.loadComponent(Resource.class, detectorKeyValue), detectorKeyValue.getKey());
  }
}
