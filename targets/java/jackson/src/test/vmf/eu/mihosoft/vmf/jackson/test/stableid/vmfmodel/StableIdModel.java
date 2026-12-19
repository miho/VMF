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
package eu.mihosoft.vmf.jackson.test.stableid.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.ExternalType;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.Refers;

@ExternalType(pkgName = "java.util")
interface UUID {
}

@InterfaceOnly
interface NamedEntity {
    @Id
    String getId();
}

@Annotation(key = "vmf:wire:type", value = "plant")
interface Plant {
    @Id
    String getId();

    String getName();

    @Contains(opposite = "plant")
    Vessel[] getVessels();

    @Contains(opposite = "plant")
    Sensor[] getSensors();

    @Contains(opposite = "plant")
    Note[] getNotes();

    @Refers(opposite = "primaryFor")
    Vessel getPrimaryVessel();

    Sensor[] getWatchedSensors();

    Note getPinnedNote();
}

interface Vessel extends NamedEntity {
    String getLabel();

    @Annotation(key = "vmf:jackson:rename", value = "vol_l")
    double getVolume();

    @Refers(opposite = "primaryVessel")
    Plant getPrimaryFor();

    @Container(opposite = "vessels")
    Plant getPlant();
}

interface Sensor {
    @Id
    UUID getUid();

    String getKind();

    @Container(opposite = "sensors")
    Plant getPlant();
}

// Type without @Id: falls back to synthetic @vmf-id in snapshots and is rejected by JournalBinding.forModel.
interface Note {
    String getText();

    @Container(opposite = "notes")
    Plant getPlant();
}
