/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
package eu.mihosoft.vmf.jackson.test.wirename.vmfmodel;

import eu.mihosoft.vmf.core.*;

@InterfaceOnly
interface WireIdentified {
    @Id
    String getId();
}

@WireName("plant")
@WireName(value = "PlantXml", format = WireName.XML)
@WireName(value = "plant_yaml", format = WireName.YAML)
@WireName(value = "plant/v1", format = WireName.JOURNAL)
@WireName(value = "plant_toml", format = "toml")
interface WirePlant extends WireIdentified {
    @WireName("display_name")
    @WireName(value = "display-name", format = WireName.XML)
    @WireName(value = "plant_name_yaml", format = WireName.YAML)
    @WireName(value = "plant_name_j", format = WireName.JOURNAL)
    @WireName(value = "plant_name_toml", format = "toml")
    String getName();

    @WireName(value = "$ref", format = WireName.JSON)
    @WireName(value = "external-ref", format = WireName.XML)
    String getExternalRef();

    @Contains(opposite = "plant")
    @WireName("units")
    @WireName(value = "plant-units", format = WireName.XML)
    WireUnit[] getUnits();

    @Refers(opposite = "primaryFor")
    @WireName("primary_unit")
    @WireName(value = "primary-unit", format = WireName.XML)
    WireUnit getPrimaryUnit();

    @Contains(opposite = "plant")
    LegacyTag[] getLegacyTags();
}

@WireName("unit")
@WireName(value = "UnitXml", format = WireName.XML)
@WireName(value = "unit_yaml", format = WireName.YAML)
@WireName(value = "unit/v1", format = WireName.JOURNAL)
interface WireUnit extends WireIdentified {
    @WireName("vol_l")
    @WireName(value = "volume-liters", format = WireName.XML)
    @WireName(value = "vol_yaml", format = WireName.YAML)
    @WireName(value = "vol_journal", format = WireName.JOURNAL)
    @WireName(value = "vol_toml", format = "toml")
    @WireName(value = "vol_pb", format = "protobuf")
    double getVolumeLiters();

    @Refers(opposite = "primaryUnit")
    WirePlant getPrimaryFor();

    @Container(opposite = "units")
    WirePlant getPlant();
}

@WireName("tank")
@WireName(value = "TankXml", format = WireName.XML)
@WireName(value = "tank_yaml", format = WireName.YAML)
@WireName(value = "tank/v1", format = WireName.JOURNAL)
@WireName(value = "tank_toml", format = "toml")
interface WireTank extends WireUnit {
    @WireName("max_bar")
    @WireName(value = "max-bar", format = WireName.XML)
    double getMaxPressureBar();
}

// Soft backward compatibility: legacy @Annotation(key = "vmf:wire:type") and vmf:jackson:rename
@Annotation(key = "vmf:wire:type", value = "legacy-tag")
interface LegacyTag extends WireIdentified {
    @Annotation(key = "vmf:jackson:rename", value = "tag_label")
    String getLabel();

    @Container(opposite = "legacyTags")
    WirePlant getPlant();
}
