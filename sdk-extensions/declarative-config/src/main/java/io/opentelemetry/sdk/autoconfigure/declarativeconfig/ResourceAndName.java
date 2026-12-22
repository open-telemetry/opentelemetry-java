/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.sdk.autoconfigure.declarativeconfig;

import com.google.auto.value.AutoValue;
import io.opentelemetry.sdk.resources.Resource;

@AutoValue
abstract class ResourceAndName {

  static ResourceAndName create(Resource resource, String name) {
    return new AutoValue_ResourceAndName(resource, name);
  }

  abstract Resource getResource();

  abstract String getName();
}
