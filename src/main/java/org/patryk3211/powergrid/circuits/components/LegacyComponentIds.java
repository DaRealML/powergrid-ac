/*
 * Copyright 2025 patryk3211
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.patryk3211.powergrid.circuits.components;

import net.minecraft.resources.ResourceLocation;
import org.patryk3211.powergrid.PowerGrid;

/**
 * Component ids that were renamed, mapped to the id now registered. Kept out of
 * {@link ComponentRegistry} because initialising that class initialises
 * {@link PowerGrid} and Create, which cannot happen outside a running game; this
 * one touches only {@link ResourceLocation} and the compile-time constant
 * {@link PowerGrid#MOD_ID}, so the mapping can be tested headless.
 */
public final class LegacyComponentIds {
    private static final ResourceLocation TRIODE = ResourceLocation.fromNamespaceAndPath(PowerGrid.MOD_ID, "triode");

    private LegacyComponentIds() {
    }

    public static ResourceLocation remap(ResourceLocation id) {
        if("powergrid:electron_tube".equals(id.toString()))
            return TRIODE;
        return id;
    }
}
